package com.example.messenger.data.remote.firebase

import android.util.Log
import com.example.messenger.data.device.DeviceRegistry
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FcmTokenSyncer @Inject constructor(
    private val auth: FirebaseAuth,
    private val messagingManager: FirebaseMessagingManager,
    private val deviceRegistry: DeviceRegistry,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastSyncedUid: String? = null

    fun start() {
        auth.addAuthStateListener { firebaseAuth ->
            val uid = firebaseAuth.currentUser?.uid
            if (uid == null) {
                lastSyncedUid = null
                return@addAuthStateListener
            }
            if (uid == lastSyncedUid) return@addAuthStateListener
            syncFor(uid)
        }
    }

    fun resync(uid: String) {
        syncFor(uid)
    }

    private fun syncFor(uid: String) {
        scope.launch {
            messagingManager.getFcmToken()
                .onSuccess { token ->
                    val result = deviceRegistry.register(uid, token)
                    if (result.isSuccess) {
                        lastSyncedUid = uid
                        Log.d(TAG, "FCM token synced")
                    } else {
                        Log.w(TAG, "Failed to write FCM token", result.exceptionOrNull())
                    }
                }
                .onFailure { e ->
                    Log.w(TAG, "Failed to fetch FCM token", e)
                }
        }
    }

    private companion object {
        const val TAG = "FcmTokenSyncer"
    }
}
