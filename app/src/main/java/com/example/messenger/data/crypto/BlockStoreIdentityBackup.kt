package com.example.messenger.data.crypto

import android.util.Log
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.StoreBytesData
import kotlinx.coroutines.tasks.await

interface IdentityBackup {
    suspend fun load(uid: String): IdentityKeyring?
    suspend fun save(uid: String, ring: IdentityKeyring)
    suspend fun delete(uid: String)
}

class BlockStoreIdentityBackup(
    private val client: BlockstoreClient,
) : IdentityBackup {

    override suspend fun load(uid: String): IdentityKeyring? = runCatching {
        val request = RetrieveBytesRequest.Builder().setKeys(listOf(key(uid))).build()
        val bytes = client.retrieveBytes(request).await().blockstoreDataMap[key(uid)]?.bytes
        bytes?.let { IdentityKeyringCodec.decode(it) }
    }.onFailure { Log.w(TAG, "retrieve failed", it) }.getOrNull()

    override suspend fun save(uid: String, ring: IdentityKeyring) {
        runCatching {
            val toCloud = runCatching { client.isEndToEndEncryptionAvailable().await() }.getOrDefault(false)
            val request = StoreBytesData.Builder()
                .setKey(key(uid))
                .setBytes(IdentityKeyringCodec.encode(ring.newestOnly(MAX_KEYS)))
                .setShouldBackupToCloud(toCloud)
                .build()
            client.storeBytes(request).await()
            Log.d(TAG, "identity saved (cloud=$toCloud)")
        }.onFailure { Log.w(TAG, "store failed", it) }
    }

    override suspend fun delete(uid: String) {
        runCatching {
            val request = DeleteBytesRequest.Builder().setKeys(listOf(key(uid))).build()
            client.deleteBytes(request).await()
        }.onFailure { Log.w(TAG, "delete failed", it) }
    }

    private fun key(uid: String) = "e2ee_identity_v1_$uid"

    companion object {
        const val MAX_KEYS = 50
        private const val TAG = "BlockStoreBackup"
    }
}
