package com.example.messenger.data.device

import android.util.Log
import com.example.messenger.data.remote.firebase.FirebaseMessagingManager
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceRegistry @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val localDevice: LocalDevice,
    private val messagingManager: FirebaseMessagingManager,
) {

    suspend fun register(uid: String, token: String): Result<Unit> {
        val fromServer = attempt { deviceRef(uid).get(Source.SERVER).await() }.getOrNull()
        val existing = fromServer ?: attempt { deviceRef(uid).get(Source.CACHE).await() }.getOrNull()
        if (existing?.getString(DeviceRow.STATUS) == DeviceRow.REVOKED) {
            return Result.failure(IllegalStateException("this device was removed from the account"))
        }
        val row = attempt { writeRow(uid, token, known = existing?.exists() == true) }
        row.onFailure { Log.w(TAG, "could not write this device's row", it) }
        if (fromServer == null) return row
        val legacy = attempt { userRef(uid).update(LEGACY_TOKEN_FIELD, token).await() }
        return if (row.isSuccess || legacy.isSuccess) Result.success(Unit) else row
    }

    suspend fun signOut(uid: String): Result<Unit> {
        val row = attempt<Unit> {
            deviceRef(uid).update(
                mapOf(
                    "fcmToken" to FieldValue.delete(),
                    "signedOutAt" to System.currentTimeMillis(),
                ),
            ).await()
        }
        messagingManager.getFcmToken().getOrNull()?.let { dropLegacyToken(uid, it) }
        return row
    }

    private suspend fun writeRow(uid: String, token: String, known: Boolean) {
        val ref = deviceRef(uid)
        val now = System.currentTimeMillis()
        val fields = mutableMapOf<String, Any>(
            "name" to localDevice.name,
            "platform" to LocalDevice.PLATFORM,
            "appVersion" to localDevice.appVersion,
            "lastSeenAt" to now,
            "fcmToken" to token,
            "signedOutAt" to FieldValue.delete(),
        )
        if (!known) fields["createdAt"] = now
        ref.set(fields, SetOptions.merge()).await()
    }

    private suspend fun dropLegacyToken(uid: String, token: String) {
        attempt {
            val user = userRef(uid)
            if (user.get().await().getString(LEGACY_TOKEN_FIELD) == token) {
                user.update(LEGACY_TOKEN_FIELD, FieldValue.delete()).await()
            }
        }.onFailure { Log.w(TAG, "could not clear the legacy push token", it) }
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun userRef(uid: String) = firestore.collection("users").document(uid)

    private fun deviceRef(uid: String) = userRef(uid).collection("devices").document(localDevice.id)

    private companion object {
        const val TAG = "DeviceRegistry"
        const val LEGACY_TOKEN_FIELD = "fcmToken"
    }
}
