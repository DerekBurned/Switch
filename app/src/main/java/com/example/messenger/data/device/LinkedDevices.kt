package com.example.messenger.data.device

import android.util.Log
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.IdentityKeyring
import com.example.messenger.data.crypto.KeyringSealer
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.crypto.RotateResult
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.unb64
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

enum class DeviceStatus {
    Pending,
    Active,
    Revoked,
    Unknown,
}

enum class RevokeResult {
    Revoked,
    RevokedSignOutFailed,
    NotCurrent,
    NotFound,
    RecipientsChanged,
    KeyTaken,
    Failed,
}

data class LinkedDevice(
    val id: String,
    val name: String?,
    val platform: String?,
    val appVersion: String?,
    val createdAt: Long?,
    val lastSeenAt: Long?,
    val status: DeviceStatus,
    val thisDevice: Boolean,
    val certified: Boolean,
)

@Singleton
class LinkedDevices @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val functions: FirebaseFunctions,
    private val identityKeyStore: IdentityKeyStore,
    private val peerKeyRegistry: PeerKeyRegistry,
    private val deviceIdentity: DeviceIdentity,
    private val bootstrap: E2eeBootstrap,
) {

    private class NotFoundException : Exception()
    private class RecipientsChangedException : Exception()
    private class KeyTakenException : Exception()

    suspend fun list(uid: String): List<LinkedDevice>? = try {
        val ring = identityKeyStore.ring(uid)
        rowsOnServer(uid)
            .map { toDevice(uid, it, ring) }
            .sortedWith(compareByDescending<LinkedDevice> { it.thisDevice }.thenBy { it.createdAt ?: Long.MAX_VALUE })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not read the linked devices", e)
        null
    }

    suspend fun revoke(uid: String, deviceId: String, recipients: Set<String>, stolen: Boolean): RevokeResult {
        val refused = try {
            preflight(uid, deviceId, recipients)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not check the linked devices before removing one", e)
            return RevokeResult.Failed
        }
        if (refused != null) return refused
        return withContext(NonCancellable) { rotateAndSignOut(uid, deviceId, recipients, stolen) }
    }

    private suspend fun rotateAndSignOut(uid: String, deviceId: String, recipients: Set<String>, stolen: Boolean): RevokeResult {
        val result = try {
            when (bootstrap.rotateEpoch { current, rotated -> commitRevocation(uid, deviceId, recipients, current, rotated) }) {
                RotateResult.Rotated -> null
                RotateResult.NotCurrent -> RevokeResult.NotCurrent
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotFoundException) {
            RevokeResult.NotFound
        } catch (e: RecipientsChangedException) {
            RevokeResult.RecipientsChanged
        } catch (e: KeyTakenException) {
            RevokeResult.KeyTaken
        } catch (e: Exception) {
            Log.w(TAG, "could not remove the device", e)
            RevokeResult.Failed
        }
        if (result != null) return result
        if (!stolen) return RevokeResult.Revoked
        return if (signOutEverywhere()) RevokeResult.Revoked else RevokeResult.RevokedSignOutFailed
    }

    suspend fun signOutEverywhere(): Boolean = try {
        functions.getHttpsCallable(SIGN_OUT_EVERYWHERE).call().await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "the other sessions could not be signed out", e)
        false
    }

    suspend fun removePending(uid: String, deviceId: String): Boolean = try {
        val ref = DeviceRow.collection(firestore, uid).document(deviceId)
        firestore.runTransaction { transaction ->
            val row = transaction.get(ref)
            if (row.exists() && deviceId != deviceIdentity.deviceId && statusOf(row) == DeviceStatus.Pending) {
                transaction.delete(ref)
                true
            } else {
                false
            }
        }.await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not remove the pending device", e)
        false
    }

    private suspend fun preflight(uid: String, deviceId: String, recipients: Set<String>): RevokeResult? {
        val rows = try {
            rowsOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not read the linked devices before removing one", e)
            return RevokeResult.Failed
        }
        val target = rows.firstOrNull { it.id == deviceId }
        val refused = when {
            target == null || statusOf(target) == DeviceStatus.Revoked -> RevokeResult.NotFound
            deviceId == deviceIdentity.deviceId -> RevokeResult.Failed
            receivingIds(uid, rows, identityKeyStore.ring(uid), deviceId) != recipients -> RevokeResult.RecipientsChanged
            else -> null
        }
        if (refused != null) return refused
        if (thisRowUsable(uid, rows)) return null
        val ring = identityKeyStore.ring(uid) ?: return RevokeResult.Failed
        val reread = try {
            deviceIdentity.certify(uid, ring.newest)
            rowsOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not register this device before removing one", e)
            return RevokeResult.Failed
        }
        return if (thisRowUsable(uid, reread)) null else RevokeResult.Failed
    }

    private fun thisRowUsable(uid: String, rows: List<DocumentSnapshot>): Boolean {
        val row = rows.firstOrNull { it.id == deviceIdentity.deviceId } ?: return false
        if (statusOf(row) != DeviceStatus.Active) return false
        return row.getString(DeviceRow.DEVICE_PUB) == b64(deviceIdentity.keyFor(uid).publicKey)
    }

    private suspend fun commitRevocation(
        uid: String,
        deviceId: String,
        recipients: Set<String>,
        current: IdentityKeyring,
        rotated: IdentityKeyring,
    ) {
        val next = rotated.newest
        val rows = rowsOnServer(uid)
        val target = rows.firstOrNull { it.id == deviceId }
        if (target == null || statusOf(target) == DeviceStatus.Revoked) throw NotFoundException()
        if (deviceId == deviceIdentity.deviceId) throw IllegalStateException("a device cannot remove itself")
        val receiverIds = receivingIds(uid, rows, current, deviceId)
        if (receiverIds != recipients) throw RecipientsChangedException()
        val receivers = rows.filter { it.id in receiverIds }

        val userRef = firestore.collection(USERS).document(uid)
        val legacyToken = userRef.get(Source.SERVER).await().getString(DeviceRow.FCM_TOKEN)
        val targetRef = DeviceRow.collection(firestore, uid).document(deviceId)
        val targetWraps = targetRef.collection(DeviceRow.WRAPS).get(Source.SERVER).await().documents
        val nextKeyRef = peerKeyRegistry.keyDocument(uid, next.epoch)
        if (nextKeyRef.get(Source.SERVER).await().exists()) throw KeyTakenException()

        val thisRow = rows.firstOrNull { it.id == deviceIdentity.deviceId }
        if (thisRow == null || !thisRowUsable(uid, rows)) throw IllegalStateException("this device is not registered as an active device")

        val now = System.currentTimeMillis()
        val batch = firestore.batch()
        batch.set(nextKeyRef, peerKeyRegistry.keyFields(next))
        batch.update(
            targetRef,
            mapOf(
                DeviceRow.STATUS to DeviceRow.REVOKED,
                DeviceRow.REVOKE_PROOF to b64(DeviceCert.revokeProof(uid, deviceId, current.newest)),
                DeviceRow.REVOKE_EPOCH to current.newest.epoch,
                DeviceRow.REVOKED_AT to now,
                DeviceRow.CERT to FieldValue.delete(),
                DeviceRow.CERT_EPOCH to FieldValue.delete(),
                DeviceRow.FCM_TOKEN to FieldValue.delete(),
            ),
        )
        targetWraps.forEach { batch.delete(it.reference) }
        if (legacyToken != null && legacyToken == target.getString(DeviceRow.FCM_TOKEN)) {
            batch.update(userRef, mapOf(DeviceRow.FCM_TOKEN to FieldValue.delete()))
        }
        receivers.forEach { row ->
            val devicePub = unb64(requireNotNull(row.getString(DeviceRow.DEVICE_PUB)))
            val sealed = KeyringSealer.sealForRotation(
                uid = uid,
                deviceId = row.id,
                devicePub = devicePub,
                authKey = current.newest,
                ring = rotated,
                retireRecoveryCode = true,
            )
            batch.set(row.reference.collection(DeviceRow.WRAPS).document(next.epoch.toString()), KeyringWraps.fields(sealed))
            batch.update(row.reference, certFields(uid, row.id, devicePub, next))
        }
        val thisPub = deviceIdentity.keyFor(uid).publicKey
        val selfSealed = KeyringSealer.sealForRotation(
            uid = uid,
            deviceId = thisRow.id,
            devicePub = thisPub,
            authKey = current.newest,
            ring = rotated,
            retireRecoveryCode = false,
        )
        batch.set(thisRow.reference.collection(DeviceRow.WRAPS).document(next.epoch.toString()), KeyringWraps.fields(selfSealed))
        batch.update(thisRow.reference, certFields(uid, thisRow.id, thisPub, next))

        try {
            batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && keyTakenByAnother(uid, next)) throw KeyTakenException()
            throw e
        }
    }

    private fun certFields(uid: String, deviceId: String, devicePub: ByteArray, key: IdentityKey): Map<String, Any> = mapOf(
        DeviceRow.CERT to b64(DeviceCert.sign(uid, deviceId, devicePub, key)),
        DeviceRow.CERT_EPOCH to key.epoch,
    )

    private suspend fun keyTakenByAnother(uid: String, next: IdentityKey): Boolean = try {
        val existing = peerKeyRegistry.keyDocument(uid, next.epoch).get(Source.SERVER).await()
        existing.exists() && existing.getString(KEY_PUB) != b64(next.publicKey)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not check who holds the new key epoch", e)
        false
    }

    private suspend fun rowsOnServer(uid: String): List<DocumentSnapshot> =
        DeviceRow.collection(firestore, uid).get(Source.SERVER).await().documents

    private fun receivingIds(uid: String, rows: List<DocumentSnapshot>, ring: IdentityKeyring?, targetId: String): Set<String> =
        rows
            .filter { it.id != targetId && it.id != deviceIdentity.deviceId && isCertified(uid, it, ring) }
            .map { it.id }
            .toSet()

    private fun toDevice(uid: String, row: DocumentSnapshot, ring: IdentityKeyring?) = LinkedDevice(
        id = row.id,
        name = row.getString(DeviceRow.NAME),
        platform = row.getString(DeviceRow.PLATFORM),
        appVersion = row.getString(DeviceRow.APP_VERSION),
        createdAt = row.getLong(DeviceRow.CREATED_AT),
        lastSeenAt = row.getLong(DeviceRow.LAST_SEEN_AT),
        status = statusOf(row),
        thisDevice = row.id == deviceIdentity.deviceId,
        certified = isCertified(uid, row, ring),
    )

    private fun statusOf(row: DocumentSnapshot): DeviceStatus = when (row.getString(DeviceRow.STATUS)) {
        DeviceRow.PENDING -> DeviceStatus.Pending
        DeviceRow.ACTIVE -> DeviceStatus.Active
        DeviceRow.REVOKED -> DeviceStatus.Revoked
        else -> DeviceStatus.Unknown
    }

    private fun isCertified(uid: String, row: DocumentSnapshot, ring: IdentityKeyring?): Boolean {
        val newest = ring?.newest ?: return false
        if (statusOf(row) != DeviceStatus.Active) return false
        if (row.getLong(DeviceRow.CERT_EPOCH)?.toInt() != newest.epoch) return false
        val devicePub = row.getString(DeviceRow.DEVICE_PUB) ?: return false
        val cert = row.getString(DeviceRow.CERT) ?: return false
        return runCatching { DeviceCert.isValid(uid, row.id, unb64(devicePub), unb64(cert), newest) }.getOrDefault(false)
    }

    private companion object {
        const val TAG = "LinkedDevices"
        const val USERS = "users"
        const val KEY_PUB = "pub"
        const val SIGN_OUT_EVERYWHERE = "signOutEverywhere"
    }
}
