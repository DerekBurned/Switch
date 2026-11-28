package com.example.messenger.data.device

import android.util.Log
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.KeyringSealer
import com.example.messenger.data.crypto.LinkQr
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.crypto.LinkResult
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.crypto.SealedKeyring
import com.example.messenger.data.crypto.b64
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

class LinkCandidate(val request: LinkRequest, val deviceName: String)

sealed interface LinkInspection {
    data object NotALinkCode : LinkInspection
    data object OtherAccount : LinkInspection
    data object ThisDevice : LinkInspection
    data object Mismatch : LinkInspection
    data object Removed : LinkInspection
    data object LimitReached : LinkInspection
    data object NetworkError : LinkInspection
    class Ready(val candidate: LinkCandidate) : LinkInspection
}

enum class ApproveResult {
    Linked,
    NotCurrent,
    Failed,
}

@Singleton
class DeviceLinker @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val localDevice: LocalDevice,
    private val deviceIdentity: DeviceIdentity,
    private val identityKeyStore: IdentityKeyStore,
    private val peerKeyRegistry: PeerKeyRegistry,
    private val bootstrap: E2eeBootstrap,
) {

    suspend fun beginLink(uid: String): LinkRequest {
        val key = deviceIdentity.keyFor(uid)
        val devicePub = b64(key.publicKey)
        val existing = deviceIdentity.row(uid).get(Source.SERVER).await()
        val row = existing.takeIf { it.exists() && canLinkAs(it, devicePub) }
        if (existing.exists() && row == null) localDevice.rotate()
        val now = System.currentTimeMillis()
        val fields = mutableMapOf<String, Any>(
            DeviceRow.NAME to localDevice.name,
            DeviceRow.PLATFORM to LocalDevice.PLATFORM,
            DeviceRow.APP_VERSION to localDevice.appVersion,
            DeviceRow.LAST_SEEN_AT to now,
            DeviceRow.DEVICE_PUB to devicePub,
        )
        if (row == null) fields[DeviceRow.CREATED_AT] = now
        if (row?.getString(DeviceRow.STATUS) == null) fields[DeviceRow.STATUS] = DeviceRow.PENDING
        deviceIdentity.row(uid).set(fields, SetOptions.merge()).await()
        return LinkRequest(uid, localDevice.id, key.publicKey, LinkQr.newSecret())
    }

    suspend fun awaitLink(request: LinkRequest): LinkResult {
        val key = deviceIdentity.keyFor(request.uid)
        val (ref, opened) = wraps(request.uid, request.deviceId)
            .mapNotNull { (ref, sealed) ->
                KeyringSealer.openLink(request.uid, request.deviceId, key, request.linkSecret, sealed)?.let { ref to it }
            }
            .first()
        val result = bootstrap.acceptLinkedRing(opened)
        if (result == LinkResult.Linked) {
            try {
                ref.delete().await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not remove a used keyring wrap", e)
            }
        }
        return result
    }

    suspend fun inspect(uid: String, text: String): LinkInspection {
        val request = LinkQr.parse(text) ?: return LinkInspection.NotALinkCode
        if (request.uid != uid) return LinkInspection.OtherAccount
        if (request.deviceId == localDevice.id) return LinkInspection.ThisDevice
        return try {
            val rows = DeviceRow.collection(firestore, uid)
            val row = rows.document(request.deviceId).get(Source.SERVER).await()
            when {
                !row.exists() || row.getString(DeviceRow.DEVICE_PUB) != b64(request.devicePub) -> LinkInspection.Mismatch
                row.getString(DeviceRow.STATUS) == DeviceRow.REVOKED -> LinkInspection.Removed
                activeDevicesOtherThan(uid, request.deviceId) >= MAX_DEVICES -> LinkInspection.LimitReached
                else -> LinkInspection.Ready(LinkCandidate(request, row.getString(DeviceRow.NAME) ?: DEFAULT_NAME))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not check the scanned device", e)
            LinkInspection.NetworkError
        }
    }

    suspend fun approve(uid: String, candidate: LinkCandidate): ApproveResult {
        val request = candidate.request
        return try {
            val ring = identityKeyStore.ring(uid) ?: return ApproveResult.NotCurrent
            val newest = ring.newest
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            if (published.keys.maxOrNull() != newest.epoch || published[newest.epoch] != b64(newest.publicKey)) {
                return ApproveResult.NotCurrent
            }
            val sealed = KeyringSealer.sealForLink(uid, request.deviceId, request.devicePub, request.linkSecret, ring)
            val cert = DeviceCert.sign(uid, request.deviceId, request.devicePub, newest)
            val row = DeviceRow.collection(firestore, uid).document(request.deviceId)
            firestore.batch()
                .set(row.collection(DeviceRow.WRAPS).document(sealed.epoch.toString()), KeyringWraps.fields(sealed))
                .update(
                    row,
                    mapOf(
                        DeviceRow.DEVICE_PUB to b64(request.devicePub),
                        DeviceRow.STATUS to DeviceRow.ACTIVE,
                        DeviceRow.CERT to b64(cert),
                        DeviceRow.CERT_EPOCH to newest.epoch,
                    ),
                )
                .commit()
                .await()
            ApproveResult.Linked
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not send the keyring to the new device", e)
            ApproveResult.Failed
        }
    }

    private fun canLinkAs(row: DocumentSnapshot, devicePub: String): Boolean {
        val rowPub = row.getString(DeviceRow.DEVICE_PUB)
        return row.getString(DeviceRow.STATUS) != DeviceRow.REVOKED && (rowPub == null || rowPub == devicePub)
    }

    private suspend fun activeDevicesOtherThan(uid: String, deviceId: String): Int =
        DeviceRow.collection(firestore, uid)
            .whereEqualTo(DeviceRow.STATUS, DeviceRow.ACTIVE)
            .get(Source.SERVER)
            .await()
            .documents
            .count { it.id != deviceId }

    private fun wraps(uid: String, deviceId: String): Flow<Pair<DocumentReference, SealedKeyring>> = callbackFlow {
        val registration = DeviceRow.collection(firestore, uid).document(deviceId).collection(DeviceRow.WRAPS)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                snapshot?.documents.orEmpty().forEach { doc ->
                    KeyringWraps.fromDoc(doc)?.let { trySend(doc.reference to it) }
                }
            }
        awaitClose { registration.remove() }
    }

    companion object {
        const val MAX_DEVICES = 5
        private const val TAG = "DeviceLinker"
        private const val DEFAULT_NAME = "Unknown device"
    }
}
