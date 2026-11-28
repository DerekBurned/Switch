package com.example.messenger.data.device

import android.util.Log
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.ConversationCrypto
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.DeviceKeyStore
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.FakeWrapper
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.IdentityKeyring
import com.example.messenger.data.crypto.KeyringSealer
import com.example.messenger.data.crypto.LinkQr
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.crypto.LinkResult
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.crypto.SealedKeyring
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.unb64
import com.example.messenger.domain.featureflag.FeatureFlags
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.WriteBatch
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private const val UID = "uid1"
private const val OTHER_DEVICE = "223e4567-e89b-42d3-a456-426614174000"

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceLinkerTest {

    @TempDir
    lateinit var dir: File

    private lateinit var localDevice: LocalDevice
    private lateinit var keyStore: IdentityKeyStore
    private val rows = mockk<CollectionReference>()
    private val refs = mutableMapOf<String, DocumentReference>()
    private val rowWrites = mutableMapOf<String, MutableList<Map<String, Any>>>()
    private val wrapListeners = mutableMapOf<String, EventListener<QuerySnapshot>>()
    private val firestore = mockk<FirebaseFirestore>()
    private val registry = mockk<PeerKeyRegistry>()
    private val bootstrap = mockk<E2eeBootstrap>()
    private val batch = mockk<WriteBatch>()
    private val batchWrap = slot<Any>()
    private val batchRow = slot<Map<String, Any>>()
    private val batchWrapRef = slot<DocumentReference>()
    private val newDevice = ConversationCrypto.generateKeyPair().let { (priv, pub) -> DeviceKey(priv, pub) }
    private val one = key(1)
    private val two = key(2)

    private fun key(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        localDevice = LocalDevice(dir, name = "Google Pixel 8", appVersion = "0.2.2.0")
        keyStore = IdentityKeyStore(dir, FakeWrapper())
        every { firestore.collection("users") } returns mockk {
            every { document(UID) } returns mockk { every { collection("devices") } returns rows }
        }
        every { rows.document(any()) } answers { refFor(firstArg()) }
        every { firestore.batch() } returns batch
        every { batch.set(capture(batchWrapRef), capture(batchWrap)) } returns batch
        every { batch.update(any<DocumentReference>(), capture(batchRow)) } returns batch
        every { batch.commit() } returns Tasks.forResult(null)
        activeDevices()
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun linker() = DeviceLinker(
        firestore = firestore,
        localDevice = localDevice,
        deviceIdentity = DeviceIdentity(firestore, localDevice, DeviceKeyStore(dir, FakeWrapper()), mockk<FeatureFlags>(relaxed = true)),
        identityKeyStore = keyStore,
        peerKeyRegistry = registry,
        bootstrap = bootstrap,
    )

    private fun refFor(id: String): DocumentReference = refs.getOrPut(id) {
        val wraps = mockk<CollectionReference> {
            every { addSnapshotListener(any<EventListener<QuerySnapshot>>()) } answers {
                wrapListeners[id] = firstArg()
                mockk<ListenerRegistration>(relaxed = true)
            }
            every { document(any()) } answers { mockk { every { path } returns "wraps/${firstArg<String>()}" } }
        }
        mockk {
            every { this@mockk.id } returns id
            every { set(any(), any<SetOptions>()) } answers {
                @Suppress("UNCHECKED_CAST")
                rowWrites.getOrPut(id) { mutableListOf() } += firstArg<Any>() as Map<String, Any>
                Tasks.forResult(null)
            }
            every { collection(DeviceRow.WRAPS) } returns wraps
            every { get(Source.SERVER) } returns Tasks.forResult(snapshot(exists = false))
        }
    }

    private fun snapshot(
        exists: Boolean = true,
        status: String? = null,
        devicePub: String? = null,
        name: String? = "Google Pixel 9",
    ): DocumentSnapshot = mockk {
        every { exists() } returns exists
        every { getString(DeviceRow.STATUS) } returns status
        every { getString(DeviceRow.DEVICE_PUB) } returns devicePub
        every { getString(DeviceRow.NAME) } returns name
    }

    private fun rowOf(id: String, snapshot: DocumentSnapshot) {
        val ref = refFor(id)
        every { ref.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    }

    private fun activeDevices(vararg ids: String) {
        val docs = ids.map { id -> mockk<DocumentSnapshot> { every { this@mockk.id } returns id } }
        val query = mockk<Query> {
            every { get(Source.SERVER) } returns Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns docs })
        }
        every { rows.whereEqualTo(DeviceRow.STATUS, DeviceRow.ACTIVE) } returns query
    }

    private fun publishedAs(vararg keys: IdentityKey) {
        coEvery { registry.publishedKeysOnServer(UID) } returns keys.associate { it.epoch to b64(it.publicKey) }
    }

    private fun request(uid: String = UID, deviceId: String = OTHER_DEVICE, secret: ByteArray = LinkQr.newSecret()) =
        LinkRequest(uid, deviceId, newDevice.publicKey, secret)

    private fun pendingRowFor(request: LinkRequest) =
        rowOf(request.deviceId, snapshot(status = DeviceRow.PENDING, devicePub = b64(request.devicePub)))

    private fun wrapDoc(sealed: SealedKeyring, ref: DocumentReference): DocumentSnapshot = mockk {
        every { getLong("epoch") } returns sealed.epoch.toLong()
        every { getLong("v") } returns sealed.version.toLong()
        every { getString("eph") } returns b64(sealed.ephemeralPub)
        every { getString("nonce") } returns b64(sealed.nonce)
        every { getString("ct") } returns b64(sealed.ciphertext)
        every { getLong("authEpoch") } returns sealed.authEpoch?.toLong()
        every { reference } returns ref
    }

    private fun deliver(deviceId: String, vararg docs: DocumentSnapshot) {
        wrapListeners.getValue(deviceId).onEvent(mockk<QuerySnapshot> { every { documents } returns docs.toList() }, null)
    }

    @Test
    fun `a new device writes a pending row with its key and gets a request for the QR`() = runTest {
        val request = linker().beginLink(UID)

        val fields = rowWrites.getValue(localDevice.id).single()
        val devicePub = DeviceKeyStore(dir, FakeWrapper()).current(UID)!!.publicKey
        assertThat(fields[DeviceRow.STATUS]).isEqualTo(DeviceRow.PENDING)
        assertThat(fields[DeviceRow.DEVICE_PUB]).isEqualTo(b64(devicePub))
        assertThat(fields[DeviceRow.NAME]).isEqualTo("Google Pixel 8")
        assertThat(fields.containsKey(DeviceRow.CREATED_AT)).isTrue()
        assertThat(request.uid).isEqualTo(UID)
        assertThat(request.deviceId).isEqualTo(localDevice.id)
        assertThat(request.devicePub.toList()).isEqualTo(devicePub.toList())
        assertThat(request.linkSecret.size).isEqualTo(32)
    }

    @Test
    fun `every link attempt gets a fresh secret`() = runTest {
        val first = linker().beginLink(UID)
        val second = linker().beginLink(UID)

        assertThat(first.linkSecret.contentEquals(second.linkSecret)).isFalse()
    }

    @Test
    fun `a device that already has a pending row keeps its id, status and creation time`() = runTest {
        val devicePub = b64(DeviceKeyStore(dir, FakeWrapper()).create(UID).publicKey)
        val id = localDevice.id
        rowOf(id, snapshot(status = DeviceRow.PENDING, devicePub = devicePub))

        linker().beginLink(UID)

        val fields = rowWrites.getValue(id).single()
        assertThat(localDevice.id).isEqualTo(id)
        assertThat(fields.containsKey(DeviceRow.CREATED_AT)).isFalse()
        assertThat(fields.containsKey(DeviceRow.STATUS)).isFalse()
    }

    @Test
    fun `an active device linking again keeps its active status`() = runTest {
        val devicePub = b64(DeviceKeyStore(dir, FakeWrapper()).create(UID).publicKey)
        rowOf(localDevice.id, snapshot(status = DeviceRow.ACTIVE, devicePub = devicePub))

        linker().beginLink(UID)

        assertThat(rowWrites.getValue(localDevice.id).single().containsKey(DeviceRow.STATUS)).isFalse()
    }

    @Test
    fun `a row from before device keys gets this key and becomes pending`() = runTest {
        val id = localDevice.id
        rowOf(id, snapshot(status = null, devicePub = null))

        linker().beginLink(UID)

        val fields = rowWrites.getValue(id).single()
        assertThat(localDevice.id).isEqualTo(id)
        assertThat(fields[DeviceRow.STATUS]).isEqualTo(DeviceRow.PENDING)
        assertThat(fields.containsKey(DeviceRow.DEVICE_PUB)).isTrue()
        assertThat(fields.containsKey(DeviceRow.CREATED_AT)).isFalse()
    }

    @Test
    fun `a row holding another device key is left behind for a new device id`() = runTest {
        val oldId = localDevice.id
        rowOf(oldId, snapshot(status = DeviceRow.PENDING, devicePub = b64(newDevice.publicKey)))

        val request = linker().beginLink(UID)

        assertThat(request.deviceId).isNotEqualTo(oldId)
        assertThat(rowWrites.containsKey(oldId)).isFalse()
        assertThat(rowWrites.getValue(request.deviceId).single()[DeviceRow.STATUS]).isEqualTo(DeviceRow.PENDING)
        assertThat(rowWrites.getValue(request.deviceId).single().containsKey(DeviceRow.CREATED_AT)).isTrue()
    }

    @Test
    fun `a revoked row is left behind for a new device id`() = runTest {
        val oldId = localDevice.id
        rowOf(oldId, snapshot(status = DeviceRow.REVOKED))

        val request = linker().beginLink(UID)

        assertThat(request.deviceId).isNotEqualTo(oldId)
        assertThat(rowWrites.containsKey(oldId)).isFalse()
    }

    @Test
    fun `a wrap sealed for this QR is installed and then removed`() = runTest {
        val linker = linker()
        val request = linker.beginLink(UID)
        val deviceKey = DeviceKeyStore(dir, FakeWrapper()).current(UID)!!
        coEvery { bootstrap.acceptLinkedRing(any()) } returns LinkResult.Linked
        val wrapRef = mockk<DocumentReference> { every { delete() } returns Tasks.forResult(null) }

        val result = async { linker.awaitLink(request) }
        runCurrent()
        val sealed = KeyringSealer.sealForLink(UID, request.deviceId, deviceKey.publicKey, request.linkSecret, IdentityKeyring(listOf(one, two)))
        deliver(request.deviceId, wrapDoc(sealed, wrapRef))

        assertThat(result.await()).isEqualTo(LinkResult.Linked)
        coVerify { bootstrap.acceptLinkedRing(match { it.ring.keys.map { key -> key.epoch } == listOf(1, 2) }) }
        verify { wrapRef.delete() }
    }

    @Test
    fun `a wrap made for another QR is ignored until the right one arrives`() = runTest {
        val linker = linker()
        val request = linker.beginLink(UID)
        val deviceKey = DeviceKeyStore(dir, FakeWrapper()).current(UID)!!
        coEvery { bootstrap.acceptLinkedRing(any()) } returns LinkResult.Linked
        val ring = IdentityKeyring(listOf(one, two))
        val stale = KeyringSealer.sealForLink(UID, request.deviceId, deviceKey.publicKey, LinkQr.newSecret(), ring)
        val right = KeyringSealer.sealForLink(UID, request.deviceId, deviceKey.publicKey, request.linkSecret, ring)
        val staleRef = mockk<DocumentReference>()
        val rightRef = mockk<DocumentReference> { every { delete() } returns Tasks.forResult(null) }

        val result = async { linker.awaitLink(request) }
        runCurrent()
        deliver(request.deviceId, wrapDoc(stale, staleRef))
        runCurrent()
        coVerify(exactly = 0) { bootstrap.acceptLinkedRing(any()) }
        deliver(request.deviceId, wrapDoc(stale, staleRef), wrapDoc(right, rightRef))

        assertThat(result.await()).isEqualTo(LinkResult.Linked)
        coVerify(exactly = 1) { bootstrap.acceptLinkedRing(any()) }
        verify { rightRef.delete() }
    }

    @Test
    fun `a keyring the device refuses is reported and its wrap kept`() = runTest {
        val linker = linker()
        val request = linker.beginLink(UID)
        val deviceKey = DeviceKeyStore(dir, FakeWrapper()).current(UID)!!
        coEvery { bootstrap.acceptLinkedRing(any()) } returns LinkResult.Outdated
        val wrapRef = mockk<DocumentReference>()

        val result = async { linker.awaitLink(request) }
        runCurrent()
        deliver(request.deviceId, wrapDoc(KeyringSealer.sealForLink(UID, request.deviceId, deviceKey.publicKey, request.linkSecret, IdentityKeyring.of(one)), wrapRef))

        assertThat(result.await()).isEqualTo(LinkResult.Outdated)
        verify(exactly = 0) { wrapRef.delete() }
    }

    @Test
    fun `text that is not a link code is reported`() = runTest {
        assertThat(linker().inspect(UID, "https://example.com")).isEqualTo(LinkInspection.NotALinkCode)
    }

    @Test
    fun `a code for another account is refused`() = runTest {
        assertThat(linker().inspect(UID, LinkQr.encode(request(uid = "uid2")))).isEqualTo(LinkInspection.OtherAccount)
    }

    @Test
    fun `this device's own code is refused`() = runTest {
        assertThat(linker().inspect(UID, LinkQr.encode(request(deviceId = localDevice.id)))).isEqualTo(LinkInspection.ThisDevice)
    }

    @Test
    fun `a code whose device row is missing or holds another key does not match`() = runTest {
        val request = request()
        assertThat(linker().inspect(UID, LinkQr.encode(request))).isEqualTo(LinkInspection.Mismatch)

        rowOf(request.deviceId, snapshot(status = DeviceRow.PENDING, devicePub = b64(ConversationCrypto.generateKeyPair().second)))
        assertThat(linker().inspect(UID, LinkQr.encode(request))).isEqualTo(LinkInspection.Mismatch)
    }

    @Test
    fun `a removed device cannot be linked again`() = runTest {
        val request = request()
        rowOf(request.deviceId, snapshot(status = DeviceRow.REVOKED, devicePub = b64(request.devicePub)))

        assertThat(linker().inspect(UID, LinkQr.encode(request))).isEqualTo(LinkInspection.Removed)
    }

    @Test
    fun `a sixth device is refused but the scanned device itself does not count`() = runTest {
        val request = request()
        pendingRowFor(request)

        activeDevices("a", "b", "c", "d", "e")
        assertThat(linker().inspect(UID, LinkQr.encode(request))).isEqualTo(LinkInspection.LimitReached)

        activeDevices("a", "b", "c", "d", OTHER_DEVICE)
        assertThat(linker().inspect(UID, LinkQr.encode(request))).isInstanceOf(LinkInspection.Ready::class)
    }

    @Test
    fun `a matching code is ready to approve with the device's name`() = runTest {
        val request = request()
        pendingRowFor(request)

        val inspection = linker().inspect(UID, LinkQr.encode(request)) as LinkInspection.Ready

        assertThat(inspection.candidate.deviceName).isEqualTo("Google Pixel 9")
        assertThat(inspection.candidate.request.deviceId).isEqualTo(OTHER_DEVICE)
        assertThat(inspection.candidate.request.linkSecret.toList()).isEqualTo(request.linkSecret.toList())
    }

    @Test
    fun `a device row without a name is shown as unknown`() = runTest {
        val request = request()
        rowOf(request.deviceId, snapshot(status = DeviceRow.PENDING, devicePub = b64(request.devicePub), name = null))

        val inspection = linker().inspect(UID, LinkQr.encode(request)) as LinkInspection.Ready

        assertThat(inspection.candidate.deviceName).isEqualTo("Unknown device")
    }

    @Test
    fun `a server that cannot be reached while checking is reported`() = runTest {
        val request = request()
        val ref = refFor(request.deviceId)
        every { ref.get(Source.SERVER) } returns Tasks.forException(IOException("offline"))

        assertThat(linker().inspect(UID, LinkQr.encode(request))).isEqualTo(LinkInspection.NetworkError)
    }

    @Test
    fun `approving seals the keyring to the scanned key and certifies the row in one batch`() = runTest {
        keyStore.install(UID, IdentityKeyring(listOf(one, two)), emptyMap())
        publishedAs(one, two)
        val request = request()

        val result = linker().approve(UID, LinkCandidate(request, "Google Pixel 9"))

        assertThat(result).isEqualTo(ApproveResult.Linked)
        assertThat(batchWrapRef.captured.path).isEqualTo("wraps/2")
        @Suppress("UNCHECKED_CAST")
        val wrap = batchWrap.captured as Map<String, Any>
        assertThat(wrap["epoch"]).isEqualTo(2)
        assertThat(wrap["v"]).isEqualTo(KeyringSealer.VERSION)
        val sealed = SealedKeyring(
            2,
            wrap["v"] as Int,
            unb64(wrap["eph"] as String),
            unb64(wrap["nonce"] as String),
            unb64(wrap["ct"] as String),
        )
        val opened = KeyringSealer.openLink(UID, OTHER_DEVICE, newDevice, request.linkSecret, sealed)!!
        assertThat(opened.ring.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(batchRow.captured).isEqualTo(
            mapOf(
                DeviceRow.DEVICE_PUB to b64(newDevice.publicKey),
                DeviceRow.STATUS to DeviceRow.ACTIVE,
                DeviceRow.CERT to b64(DeviceCert.sign(UID, OTHER_DEVICE, newDevice.publicKey, two)),
                DeviceRow.CERT_EPOCH to 2,
            ),
        )
        verify { batch.commit() }
    }

    @Test
    fun `a device that is not on the account's newest key cannot approve`() = runTest {
        keyStore.install(UID, IdentityKeyring(listOf(one, two)), emptyMap())

        publishedAs(one, two, key(3))
        assertThat(linker().approve(UID, LinkCandidate(request(), "Pixel"))).isEqualTo(ApproveResult.NotCurrent)

        publishedAs(one, key(2))
        assertThat(linker().approve(UID, LinkCandidate(request(), "Pixel"))).isEqualTo(ApproveResult.NotCurrent)

        verify(exactly = 0) { firestore.batch() }
    }

    @Test
    fun `a device without keys cannot approve`() = runTest {
        publishedAs(one)

        assertThat(linker().approve(UID, LinkCandidate(request(), "Pixel"))).isEqualTo(ApproveResult.NotCurrent)
    }

    @Test
    fun `a batch that fails is reported`() = runTest {
        keyStore.install(UID, IdentityKeyring.of(one), emptyMap())
        publishedAs(one)
        every { batch.commit() } returns Tasks.forException(IOException("offline"))

        assertThat(linker().approve(UID, LinkCandidate(request(), "Pixel"))).isEqualTo(ApproveResult.Failed)
    }

    @Test
    fun `a scanned key that cannot be used is reported as a failure`() = runTest {
        keyStore.install(UID, IdentityKeyring.of(one), emptyMap())
        publishedAs(one)
        val badKey = LinkRequest(UID, OTHER_DEVICE, ByteArray(32), LinkQr.newSecret())

        assertThat(linker().approve(UID, LinkCandidate(badKey, "Pixel"))).isEqualTo(ApproveResult.Failed)
        verify(exactly = 0) { batch.commit() }
    }
}
