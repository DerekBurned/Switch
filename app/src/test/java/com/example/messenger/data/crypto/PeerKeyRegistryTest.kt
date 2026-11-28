package com.example.messenger.data.crypto

import android.text.TextUtils
import android.util.SparseArray
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.model.PeerKey
import com.example.messenger.data.local.obx.ObxPeerKey
import com.example.messenger.testutil.ObjectBoxExtension
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import io.objectbox.Box
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

private const val UID = "uid1"

@OptIn(ExperimentalCoroutinesApi::class)
class PeerKeyRegistryTest {

    @JvmField
    @RegisterExtension
    val obx = ObjectBoxExtension()

    private val keys = mockk<CollectionReference>()
    private val keyDoc = mockk<DocumentReference>()
    private val transaction = mockk<Transaction>()
    private val firestore = mockk<FirebaseFirestore>()
    private val written = slot<Any>()
    private val newestKeyQuery = mockk<Query>()
    private val newestKeyListener = slot<EventListener<QuerySnapshot>>()
    private val newestKeyRegistration = mockk<ListenerRegistration>(relaxed = true)

    @BeforeEach
    fun setUp() {
        mockkConstructor(SparseArray::class)
        every { anyConstructed<SparseArray<Any>>().get(any()) } returns null
        every { anyConstructed<SparseArray<Any>>().put(any(), any()) } just runs
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
        every { firestore.collection("users") } returns mockk {
            every { document(UID) } returns mockk { every { collection("keys") } returns keys }
        }
        every { keys.document(any()) } returns keyDoc
        every { keys.orderBy("epoch", Query.Direction.DESCENDING) } returns newestKeyQuery
        every { newestKeyQuery.limit(1) } returns newestKeyQuery
        every { newestKeyQuery.addSnapshotListener(capture(newestKeyListener)) } returns newestKeyRegistration
        every { newestKeyQuery.addSnapshotListener(MetadataChanges.INCLUDE, capture(newestKeyListener)) } returns newestKeyRegistration
        every { transaction.set(keyDoc, capture(written)) } returns transaction
        every { firestore.runTransaction(any<Transaction.Function<PublishResult>>()) } answers {
            Tasks.forResult(firstArg<Transaction.Function<PublishResult>>().apply(transaction))
        }
        published(emptyMap())
        existingDoc(null)
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(SparseArray::class)
        unmockkStatic(TextUtils::class)
    }

    private fun registry() = PeerKeyRegistry(firestore, mockk<Box<ObxPeerKey>>(relaxed = true))

    private fun newKey(epoch: Int = 1): IdentityKey =
        ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private fun published(keysByEpoch: Map<Int, String>) {
        val docs = keysByEpoch.map { (epoch, pub) ->
            mockk<DocumentSnapshot> {
                every { getLong("epoch") } returns epoch.toLong()
                every { getString("pub") } returns pub
            }
        }
        every { keys.get(Source.SERVER) } returns Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns docs })
    }

    private fun existingDoc(pub: String?) {
        every { transaction.get(keyDoc) } returns mockk {
            every { exists() } returns (pub != null)
            every { getString("pub") } returns pub
        }
    }

    private fun transactionFails(code: FirebaseFirestoreException.Code) {
        every { firestore.runTransaction(any<Transaction.Function<PublishResult>>()) } returns
            Tasks.forException(FirebaseFirestoreException("transaction failed", code))
    }

    private fun newestKeySnapshot(epoch: Long?, pub: String?, fromCache: Boolean = false): QuerySnapshot {
        val doc = mockk<DocumentSnapshot> {
            every { getLong("epoch") } returns epoch
            every { getString("pub") } returns pub
        }
        return mockk {
            every { documents } returns listOf(doc)
            every { metadata } returns mockk<SnapshotMetadata> { every { isFromCache } returns fromCache }
        }
    }

    @Test
    fun `the newest key is reported even when it comes from the local cache`() = runTest {
        val first = async { registry().observeNewestKey(UID).first() }
        runCurrent()
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 2, pub = "pub-2", fromCache = true), null)

        assertThat(first.await()).isEqualTo(2 to "pub-2")
    }

    @Test
    fun `a key document without an epoch or a public key is skipped`() = runTest {
        val first = async { registry().observeNewestKey(UID).first() }
        runCurrent()
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = null, pub = "pub-1"), null)
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 1, pub = null), null)
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 2, pub = "pub-2"), null)

        assertThat(first.await()).isEqualTo(2 to "pub-2")
    }

    @Test
    fun `a listener error ends the newest key flow with that error`() = runTest {
        val collected = async { runCatching { registry().observeNewestKey(UID).collect {} } }
        runCurrent()

        newestKeyListener.captured.onEvent(null, FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED))
        runCurrent()

        assertThat(collected.isCompleted).isTrue()
        assertThat(collected.await().exceptionOrNull()).isNotNull().isInstanceOf(FirebaseFirestoreException::class)
    }

    @Test
    fun `the listener is removed once the newest key is no longer collected`() = runTest {
        val first = async { registry().observeNewestKey(UID).first() }
        runCurrent()
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 2, pub = "pub-2"), null)

        first.await()
        runCurrent()

        verify { newestKeyRegistration.remove() }
    }

    @Test
    fun `the first key of an account goes ahead`() {
        assertThat(PeerKeyRegistry.precheckPublish(emptyMap(), epoch = 1, pub = "a", allowNewEpoch = false)).isNull()
    }

    @Test
    fun `a key already published under its epoch is not written again`() {
        val result = PeerKeyRegistry.precheckPublish(mapOf(1 to "a"), epoch = 1, pub = "a", allowNewEpoch = false)

        assertThat(result).isEqualTo(PublishResult.AlreadyPublished)
    }

    @Test
    fun `a different key under a published epoch is a conflict`() {
        val result = PeerKeyRegistry.precheckPublish(mapOf(1 to "a"), epoch = 1, pub = "b", allowNewEpoch = true)

        assertThat(result).isEqualTo(PublishResult.Conflict)
    }

    @Test
    fun `a new epoch on an account that has keys is refused without a reset`() {
        val result = PeerKeyRegistry.precheckPublish(mapOf(1 to "a"), epoch = 2, pub = "b", allowNewEpoch = false)

        assertThat(result).isEqualTo(PublishResult.Conflict)
    }

    @Test
    fun `a reset may publish a new epoch above the others`() {
        assertThat(PeerKeyRegistry.precheckPublish(mapOf(1 to "a"), epoch = 2, pub = "b", allowNewEpoch = true)).isNull()
    }

    @Test
    fun `a key nobody published yet is written with its epoch and format version`() = runTest {
        val key = newKey(epoch = 1)

        val result = registry().publishIfNeeded(UID, key)

        assertThat(result).isEqualTo(PublishResult.Published)
        val fields = written.captured as Map<*, *>
        assertThat(fields["pub"]).isEqualTo(b64(key.publicKey))
        assertThat(fields["epoch"]).isEqualTo(1)
        assertThat(fields["v"]).isEqualTo(2)
    }

    @Test
    fun `a new epoch is not sent to the server without a reset`() = runTest {
        published(mapOf(1 to b64(newKey().publicKey)))

        val result = registry().publishIfNeeded(UID, newKey(epoch = 2))

        assertThat(result).isEqualTo(PublishResult.Conflict)
        verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<PublishResult>>()) }
    }

    @Test
    fun `the same key written by another device meanwhile counts as published`() = runTest {
        val key = newKey()
        existingDoc(b64(key.publicKey))

        val result = registry().publishIfNeeded(UID, key)

        assertThat(result).isEqualTo(PublishResult.AlreadyPublished)
        verify(exactly = 0) { transaction.set(any(), any()) }
    }

    @Test
    fun `a different key written by another device meanwhile is a conflict`() = runTest {
        existingDoc(b64(newKey().publicKey))

        val result = registry().publishIfNeeded(UID, newKey())

        assertThat(result).isEqualTo(PublishResult.Conflict)
        verify(exactly = 0) { transaction.set(any(), any()) }
    }

    @Test
    fun `a write the rules refuse is a conflict`() = runTest {
        transactionFails(FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val result = registry().publishIfNeeded(UID, newKey())

        assertThat(result).isEqualTo(PublishResult.Conflict)
    }

    @Test
    fun `a server that cannot be reached is an error, not a conflict`() = runTest {
        transactionFails(FirebaseFirestoreException.Code.UNAVAILABLE)

        assertFailure { registry().publishIfNeeded(UID, newKey()) }
            .isInstanceOf(FirebaseFirestoreException::class)
    }

    private var clock = 0L

    private fun storedRegistry() = PeerKeyRegistry(firestore, obx.box<ObxPeerKey>()).also {
        it.now = { clock }
        it.ioDispatcher = Dispatchers.Unconfined
    }

    private fun firestoreCacheNewest(epoch: Int, pub: String) {
        val doc = mockk<DocumentSnapshot> {
            every { getLong("epoch") } returns epoch.toLong()
            every { getString("pub") } returns pub
        }
        every { newestKeyQuery.get(Source.CACHE) } returns
            Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns listOf(doc) })
    }

    private fun firestoreCacheUnavailable() {
        every { newestKeyQuery.get(Source.CACHE) } returns Tasks.forException(RuntimeException("no cache"))
    }

    private fun epochDocument(pub: String) {
        every { keyDoc.get() } returns Tasks.forResult(mockk<DocumentSnapshot> { every { getString("pub") } returns pub })
    }

    private fun serverNewest(epoch: Int, pub: String) {
        val doc = mockk<DocumentSnapshot> {
            every { getLong("epoch") } returns epoch.toLong()
            every { getString("pub") } returns pub
        }
        every { newestKeyQuery.get(Source.SERVER) } returns
            Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns listOf(doc) })
    }

    private fun serverUnreachable() {
        every { newestKeyQuery.get(Source.SERVER) } returns Tasks.forException(RuntimeException("offline"))
    }

    @Test
    fun `a cached key younger than five minutes is used without a server read`() = runTest {
        val registry = storedRegistry()
        val first = b64(newKey().publicKey)
        serverNewest(epoch = 1, pub = first)
        registry.ensurePeerKey(UID)

        clock = 4 * 60 * 1000L
        serverNewest(epoch = 2, pub = b64(newKey().publicKey))
        val peer = registry.ensurePeerKey(UID)

        assertThat(peer!!.epoch).isEqualTo(1)
        assertThat(b64(peer.publicKey)).isEqualTo(first)
        verify(exactly = 1) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `a cached key older than five minutes is refreshed from the server`() = runTest {
        val registry = storedRegistry()
        serverNewest(epoch = 1, pub = b64(newKey().publicKey))
        registry.ensurePeerKey(UID)

        clock = 6 * 60 * 1000L
        val rotated = b64(newKey(epoch = 2).publicKey)
        serverNewest(epoch = 2, pub = rotated)
        val peer = registry.ensurePeerKey(UID)

        assertThat(peer!!.epoch).isEqualTo(2)
        assertThat(b64(peer.publicKey)).isEqualTo(rotated)
        verify(exactly = 2) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `a failed refresh falls back to the cached key`() = runTest {
        val registry = storedRegistry()
        val first = b64(newKey().publicKey)
        serverNewest(epoch = 1, pub = first)
        registry.ensurePeerKey(UID)

        clock = 10 * 60 * 1000L
        serverUnreachable()
        val peer = registry.ensurePeerKey(UID)

        assertThat(peer!!.epoch).isEqualTo(1)
        assertThat(b64(peer.publicKey)).isEqualTo(first)
    }

    @Test
    fun `a failed refresh keeps the key stale so the next send tries again`() = runTest {
        val registry = storedRegistry()
        serverNewest(epoch = 1, pub = b64(newKey().publicKey))
        registry.ensurePeerKey(UID)

        clock = 10 * 60 * 1000L
        serverUnreachable()
        registry.ensurePeerKey(UID)
        registry.ensurePeerKey(UID)

        verify(exactly = 3) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `a newer epoch seen live replaces the cached key`() = runTest {
        val registry = storedRegistry()
        serverNewest(epoch = 1, pub = b64(newKey().publicKey))
        registry.ensurePeerKey(UID)
        val rotated = b64(newKey(epoch = 2).publicKey)

        val updated = async { registry.observeLatest(UID).first() }
        runCurrent()
        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 2, pub = rotated), null)

        assertThat(updated.await().epoch).isEqualTo(2)
        val latest = registry.latestPeerKey(UID)!!
        assertThat(latest.epoch).isEqualTo(2)
        assertThat(b64(latest.publicKey)).isEqualTo(rotated)
    }

    @Test
    fun `a cache only emission is ignored by the live key observer`() = runTest {
        val registry = storedRegistry()
        val received = mutableListOf<PeerKey>()
        backgroundScope.launch { registry.observeLatest(UID).collect { received += it } }
        runCurrent()

        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 3, pub = b64(newKey(epoch = 3).publicKey), fromCache = true), null)
        runCurrent()

        assertThat(registry.latestPeerKey(UID)).isNull()
        assertThat(received.size).isEqualTo(0)
    }

    @Test
    fun `a server confirmation of an unchanged key is stored again after the local data was wiped`() = runTest {
        val registry = storedRegistry()
        val received = mutableListOf<PeerKey>()
        backgroundScope.launch { registry.observeLatest(UID).collect { received += it } }
        runCurrent()

        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 1, pub = b64(newKey().publicKey)), null)
        runCurrent()

        assertThat(registry.latestPeerKey(UID)).isNotNull()
        assertThat(received.size).isEqualTo(1)
    }

    @Test
    fun `listening for the key registers with metadata changes included`() = runTest {
        val registry = storedRegistry()
        backgroundScope.launch { registry.observeLatest(UID).collect {} }
        runCurrent()

        verify(exactly = 1) { newestKeyQuery.addSnapshotListener(MetadataChanges.INCLUDE, any<EventListener<QuerySnapshot>>()) }
    }

    @Test
    fun `cancelling the live key collection removes the listener`() = runTest {
        val registry = storedRegistry()
        val job = backgroundScope.launch { registry.observeLatest(UID).collect {} }
        runCurrent()

        job.cancel()
        runCurrent()

        verify { newestKeyRegistration.remove() }
    }

    @Test
    fun `a live key identical to a verified one keeps it verified`() = runTest {
        val registry = storedRegistry()
        val same = b64(newKey().publicKey)
        serverNewest(epoch = 1, pub = same)
        registry.ensurePeerKey(UID)
        registry.setVerified(UID, true)
        backgroundScope.launch { registry.observeLatest(UID).collect {} }
        runCurrent()

        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 1, pub = same), null)
        runCurrent()

        assertThat(registry.latestPeerKey(UID)!!.verified).isTrue()
    }

    @Test
    fun `a live key that changed under the same epoch drops the verification`() = runTest {
        val registry = storedRegistry()
        serverNewest(epoch = 1, pub = b64(newKey().publicKey))
        registry.ensurePeerKey(UID)
        registry.setVerified(UID, true)
        val received = mutableListOf<PeerKey>()
        backgroundScope.launch { registry.observeLatest(UID).collect { received += it } }
        runCurrent()

        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 1, pub = b64(newKey().publicKey)), null)
        runCurrent()

        assertThat(received.size).isEqualTo(1)
        assertThat(received[0].verified).isEqualTo(false)
        assertThat(registry.latestPeerKey(UID)!!.verified).isEqualTo(false)
    }

    @Test
    fun `fetching one epoch does not make a stale newest key fresh`() = runTest {
        val registry = storedRegistry()
        val first = b64(newKey().publicKey)
        serverNewest(epoch = 1, pub = first)
        registry.ensurePeerKey(UID)

        clock = 10 * 60 * 1000L
        epochDocument(first)
        registry.refreshPeerKey(UID, 1)
        registry.ensurePeerKey(UID)

        verify(exactly = 2) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `a key fetched by epoch is stored stale`() = runTest {
        val registry = storedRegistry()
        clock = 10 * 60 * 1000L
        epochDocument(b64(newKey(epoch = 2).publicKey))
        registry.peerKeyForEpoch(UID, 2)
        serverNewest(epoch = 2, pub = b64(newKey(epoch = 2).publicKey))

        registry.ensurePeerKey(UID)

        verify(exactly = 1) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `a seen time in the future is not treated as fresh`() = runTest {
        val registry = storedRegistry()
        clock = 10 * 60 * 1000L
        serverNewest(epoch = 1, pub = b64(newKey().publicKey))
        registry.ensurePeerKey(UID)

        clock = 1 * 60 * 1000L
        registry.ensurePeerKey(UID)

        verify(exactly = 2) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `an unreachable server with no stored key falls back to the firestore cache and stores it stale`() = runTest {
        val registry = storedRegistry()
        clock = 10 * 60 * 1000L
        val cachedPub = b64(newKey().publicKey)
        serverUnreachable()
        firestoreCacheNewest(epoch = 1, pub = cachedPub)

        val peer = registry.ensurePeerKey(UID)

        assertThat(b64(peer!!.publicKey)).isEqualTo(cachedPub)
        assertThat(registry.latestPeerKey(UID)).isNotNull()
        serverNewest(epoch = 1, pub = cachedPub)
        registry.ensurePeerKey(UID)
        verify(exactly = 2) { newestKeyQuery.get(Source.SERVER) }
    }

    @Test
    fun `an unreachable server and no firestore cache give no key`() = runTest {
        val registry = storedRegistry()
        serverUnreachable()
        firestoreCacheUnavailable()

        assertThat(registry.ensurePeerKey(UID)).isNull()
    }

    @Test
    fun `a live key identical to the cached one is not reported again`() = runTest {
        val registry = storedRegistry()
        val same = b64(newKey().publicKey)
        serverNewest(epoch = 1, pub = same)
        registry.ensurePeerKey(UID)
        val received = mutableListOf<PeerKey>()
        backgroundScope.launch { registry.observeLatest(UID).collect { received += it } }
        runCurrent()

        newestKeyListener.captured.onEvent(newestKeySnapshot(epoch = 1, pub = same), null)
        runCurrent()

        assertThat(received.size).isEqualTo(0)
    }

    @Test
    fun `a live key listener error ends the flow with that error`() = runTest {
        val collected = async { runCatching { storedRegistry().observeLatest(UID).collect {} } }
        runCurrent()

        newestKeyListener.captured.onEvent(null, FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED))
        runCurrent()

        assertThat(collected.await().exceptionOrNull()).isNotNull().isInstanceOf(FirebaseFirestoreException::class)
    }
}
