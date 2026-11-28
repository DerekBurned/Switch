package com.example.messenger.data.device

import android.util.Log
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.DeviceKeyStore
import com.example.messenger.data.crypto.SealedKeyring
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.unb64
import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlags
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

class Revocation(val proof: ByteArray?, val epoch: Int?)

@Singleton
class DeviceIdentity @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val localDevice: LocalDevice,
    private val deviceKeys: DeviceKeyStore,
    private val featureFlags: FeatureFlags,
) {

    @Synchronized
    fun keyFor(uid: String): DeviceKey {
        val existing = runCatching { deviceKeys.current(uid) }.getOrElse {
            Log.w(TAG, "device key unreadable, starting over with a new device id", it)
            deviceKeys.delete(uid)
            localDevice.rotate()
            null
        }
        return existing ?: deviceKeys.create(uid)
    }

    fun row(uid: String): DocumentReference = DeviceRow.collection(firestore, uid).document(localDevice.id)

    val deviceId: String get() = localDevice.id

    val linkingEnabled: Boolean get() = featureFlags.isEnabled(FeatureFlag.LINKED_DEVICES)

    fun rotateId() {
        localDevice.rotate()
    }

    fun deleteKey(uid: String) {
        deviceKeys.delete(uid)
    }

    suspend fun revocation(uid: String): Revocation? {
        if (!linkingEnabled) return null
        return try {
            val snapshot = row(uid).get(Source.SERVER).await()
            if (snapshot.getString(DeviceRow.STATUS) != DeviceRow.REVOKED) return null
            val proof = snapshot.getString(DeviceRow.REVOKE_PROOF)?.let { runCatching { unb64(it) }.getOrNull() }
            val epoch = snapshot.getLong(DeviceRow.REVOKE_EPOCH)?.toInt()?.takeIf { it >= 1 }
            Revocation(proof, epoch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reading this device's revocation failed", e)
            null
        }
    }

    suspend fun rotationWraps(uid: String): List<SealedKeyring> =
        row(uid).collection(DeviceRow.WRAPS).get(Source.SERVER).await().documents
            .mapNotNull { KeyringWraps.fromDoc(it) }
            .filter { it.authEpoch != null }
            .sortedBy { it.epoch }

    suspend fun certify(uid: String, epochKey: IdentityKey) {
        if (!linkingEnabled) return
        val key = keyFor(uid)
        val ref = row(uid)
        val snapshot = ref.get(Source.SERVER).await()
        if (!snapshot.exists() || snapshot.getString(DeviceRow.STATUS) == DeviceRow.REVOKED) return
        val devicePub = b64(key.publicKey)
        val rowPub = snapshot.getString(DeviceRow.DEVICE_PUB)
        if (rowPub != null && rowPub != devicePub) return
        val cert = b64(DeviceCert.sign(uid, localDevice.id, key.publicKey, epochKey))
        val upToDate = snapshot.getString(DeviceRow.STATUS) == DeviceRow.ACTIVE &&
            snapshot.getString(DeviceRow.CERT) == cert &&
            snapshot.getLong(DeviceRow.CERT_EPOCH)?.toInt() == epochKey.epoch
        if (upToDate) return
        ref.update(
            mapOf(
                DeviceRow.DEVICE_PUB to devicePub,
                DeviceRow.STATUS to DeviceRow.ACTIVE,
                DeviceRow.CERT to cert,
                DeviceRow.CERT_EPOCH to epochKey.epoch,
            ),
        ).await()
    }

    private companion object {
        const val TAG = "DeviceIdentity"
    }
}
