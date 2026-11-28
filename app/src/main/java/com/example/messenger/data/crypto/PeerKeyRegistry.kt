package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.model.PeerKey
import com.example.messenger.data.local.obx.ObxPeerKey
import com.example.messenger.data.local.obx.ObxPeerKey_
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import io.objectbox.Box
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

enum class PublishResult {
    Published,
    AlreadyPublished,
    Conflict,
}

@Singleton
class PeerKeyRegistry @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val peerKeyBox: Box<ObxPeerKey>,
) {

    internal var now: () -> Long = System::currentTimeMillis

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    suspend fun publishIfNeeded(
        myUid: String,
        identity: IdentityKey,
        allowNewEpoch: Boolean = false,
    ): PublishResult {
        val localPub = b64(identity.publicKey)
        precheckPublish(publishedKeysOnServer(myUid), identity.epoch, localPub, allowNewEpoch)?.let { return it }
        val ref = keyDocument(myUid, identity.epoch)
        return try {
            firestore.runTransaction { transaction ->
                val existing = transaction.get(ref)
                when {
                    !existing.exists() -> {
                        transaction.set(ref, keyFields(identity))
                        PublishResult.Published
                    }
                    existing.getString("pub") == localPub -> PublishResult.AlreadyPublished
                    else -> PublishResult.Conflict
                }
            }.await()
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) PublishResult.Conflict else throw e
        }
    }

    fun observeNewestKey(uid: String): Flow<Pair<Int, String>> = callbackFlow {
        val registration = keysCollection(uid)
            .orderBy("epoch", Query.Direction.DESCENDING)
            .limit(1)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val doc = snapshot?.documents?.firstOrNull() ?: return@addSnapshotListener
                val epoch = doc.getLong("epoch")?.toInt() ?: return@addSnapshotListener
                val pub = doc.getString("pub") ?: return@addSnapshotListener
                trySend(epoch to pub)
            }
        awaitClose { registration.remove() }
    }

    suspend fun publishedKeysOnServer(uid: String): Map<Int, String> =
        keysCollection(uid).get(Source.SERVER).await().documents.mapNotNull { doc ->
            val epoch = doc.getLong("epoch")?.toInt() ?: return@mapNotNull null
            val pub = doc.getString("pub") ?: return@mapNotNull null
            epoch to pub
        }.toMap()

    /**
     * Force-fetches the peer's published key for [epoch] from Firestore, bypassing the local cache,
     * and upserts it. Used to recover when a locally cached peer key has gone stale (e.g. the peer
     * regenerated their identity and republished under the same epoch number).
     */
    suspend fun refreshPeerKey(uid: String, epoch: Int): PeerKey? {
        val doc = runCatching { keysCollection(uid).document(epoch.toString()).get().await() }
            .getOrNull() ?: return cachedPeerKey(uid, epoch)
        val pub = doc.getString("pub") ?: return cachedPeerKey(uid, epoch)
        return store(uid, epoch, pub, confirmedNewest = false).toPeerKey()
    }

    fun observeLatest(uid: String): Flow<PeerKey> = callbackFlow<Pair<Int, String>> {
        val registration = keysCollection(uid)
            .orderBy("epoch", Query.Direction.DESCENDING)
            .limit(1)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                if (snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener
                val doc = snapshot.documents.firstOrNull() ?: return@addSnapshotListener
                val epoch = doc.getLong("epoch")?.toInt() ?: return@addSnapshotListener
                val pub = doc.getString("pub") ?: return@addSnapshotListener
                trySend(epoch to pub)
            }
        awaitClose { registration.remove() }
    }.mapNotNull { (epoch, pub) ->
        val changed = localRow(uid, epoch)?.publicKey != pub
        val row = store(uid, epoch, pub, confirmedNewest = true)
        if (changed) row.toPeerKey() else null
    }.flowOn(ioDispatcher)

    suspend fun ensurePeerKey(uid: String): PeerKey? {
        val cached = latestLocal(uid)
        if (cached != null && now() - cached.seenAt in 0 until REFRESH_MS) {
            return cached.toPeerKey()
        }
        val snapshot = runCatching {
            newestKeyQuery(uid).get(Source.SERVER).await()
        }.getOrNull()
        if (snapshot == null) return cached?.toPeerKey() ?: cachedNewestFromFirestore(uid)
        val doc = snapshot.documents.firstOrNull() ?: return cached?.toPeerKey()
        val pub = doc.getString("pub") ?: return cached?.toPeerKey()
        val epoch = doc.getLong("epoch")?.toInt() ?: return cached?.toPeerKey()
        return store(uid, epoch, pub, confirmedNewest = true).toPeerKey()
    }

    private suspend fun cachedNewestFromFirestore(uid: String): PeerKey? {
        val doc = runCatching { newestKeyQuery(uid).get(Source.CACHE).await() }
            .getOrNull()?.documents?.firstOrNull() ?: return null
        val pub = doc.getString("pub") ?: return null
        val epoch = doc.getLong("epoch")?.toInt() ?: return null
        return store(uid, epoch, pub, confirmedNewest = false).toPeerKey()
    }

    private fun newestKeyQuery(uid: String) =
        keysCollection(uid).orderBy("epoch", Query.Direction.DESCENDING).limit(1)

    suspend fun peerKeyForEpoch(uid: String, epoch: Int): PeerKey? {
        localRow(uid, epoch)?.let { return it.toPeerKey() }
        val doc = runCatching { keysCollection(uid).document(epoch.toString()).get().await() }
            .getOrNull() ?: return null
        val pub = doc.getString("pub") ?: return null
        return store(uid, epoch, pub, confirmedNewest = false).toPeerKey()
    }

    fun cachedPeerKey(uid: String, epoch: Int): PeerKey? = localRow(uid, epoch)?.toPeerKey()

    fun latestPeerKey(uid: String): PeerKey? = latestLocal(uid)?.toPeerKey()

    fun setVerified(uid: String, verified: Boolean) {
        val row = latestLocal(uid) ?: return
        row.verified = verified
        peerKeyBox.put(row)
    }

    private fun store(uid: String, epoch: Int, pub: String, confirmedNewest: Boolean): ObxPeerKey {
        val existing = localRow(uid, epoch)
        // A changed public key under the same epoch means the key was regenerated: any prior
        // manual verification no longer applies to this new key.
        val stillVerified = existing?.verified == true && existing.publicKey == pub
        val row = ObxPeerKey(
            boxId = existing?.boxId ?: 0,
            uidEpoch = "$uid:$epoch",
            uid = uid,
            epoch = epoch,
            publicKey = pub,
            verified = stillVerified,
            seenAt = if (confirmedNewest) now() else existing?.seenAt ?: 0L,
        )
        peerKeyBox.put(row)
        return row
    }

    private fun localRow(uid: String, epoch: Int): ObxPeerKey? =
        peerKeyBox.query(ObxPeerKey_.uidEpoch.equal("$uid:$epoch")).build().use { it.findFirst() }

    private fun latestLocal(uid: String): ObxPeerKey? =
        peerKeyBox.query(ObxPeerKey_.uid.equal(uid)).orderDesc(ObxPeerKey_.epoch).build()
            .use { it.findFirst() }

    fun keyDocument(uid: String, epoch: Int): DocumentReference = keysCollection(uid).document(epoch.toString())

    fun keyFields(identity: IdentityKey): Map<String, Any> = mapOf(
        "pub" to b64(identity.publicKey),
        "epoch" to identity.epoch,
        "algo" to "X25519",
        "v" to KEY_FORMAT_VERSION,
        "updatedAt" to System.currentTimeMillis(),
    )

    private fun keysCollection(uid: String) =
        firestore.collection("users").document(uid).collection("keys")

    private fun ObxPeerKey.toPeerKey() = PeerKey(uid, unb64(publicKey), epoch, verified)

    companion object {
        private const val REFRESH_MS = 5 * 60 * 1000L
        private const val KEY_FORMAT_VERSION = 2

        fun precheckPublish(
            published: Map<Int, String>,
            epoch: Int,
            pub: String,
            allowNewEpoch: Boolean,
        ): PublishResult? {
            published[epoch]?.let { return if (it == pub) PublishResult.AlreadyPublished else PublishResult.Conflict }
            return if (published.isNotEmpty() && !allowNewEpoch) PublishResult.Conflict else null
        }
    }
}
