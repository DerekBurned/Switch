package com.example.messenger.data.device

import android.util.Log
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import com.example.messenger.data.crypto.ConversationCrypto
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.DeviceKeyStore
import com.example.messenger.data.crypto.FakeWrapper
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlags
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private const val UID = "uid1"

class DeviceIdentityTest {

    @TempDir
    lateinit var dir: File

    private lateinit var localDevice: LocalDevice
    private lateinit var keys: DeviceKeyStore
    private val rowRef = mockk<DocumentReference>()
    private val firestore = mockk<FirebaseFirestore>()
    private val flags = mockk<FeatureFlags> { every { isEnabled(FeatureFlag.LINKED_DEVICES) } returns true }
    private val written = mutableListOf<Map<String, Any>>()
    private val epochKey = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, 2) }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        localDevice = LocalDevice(dir, name = "Google Pixel 8", appVersion = "0.2.2.0")
        keys = DeviceKeyStore(dir, FakeWrapper())
        val rows = mockk<CollectionReference> { every { document(any()) } returns rowRef }
        every { firestore.collection("users") } returns mockk {
            every { document(UID) } returns mockk { every { collection("devices") } returns rows }
        }
        every { rowRef.update(capture(written)) } returns Tasks.forResult(null)
        row()
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun identity() = DeviceIdentity(firestore, localDevice, keys, flags)

    private fun row(
        exists: Boolean = true,
        status: String? = null,
        devicePub: String? = null,
        cert: String? = null,
        certEpoch: Long? = null,
    ) {
        val snapshot = mockk<DocumentSnapshot> {
            every { exists() } returns exists
            every { getString(DeviceRow.STATUS) } returns status
            every { getString(DeviceRow.DEVICE_PUB) } returns devicePub
            every { getString(DeviceRow.CERT) } returns cert
            every { getLong(DeviceRow.CERT_EPOCH) } returns certEpoch
        }
        every { rowRef.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    }

    private fun expectedCert(devicePub: ByteArray) = b64(DeviceCert.sign(UID, localDevice.id, devicePub, epochKey))

    @Test
    fun `a device key is made once and kept`() {
        val first = identity().keyFor(UID)

        assertThat(identity().keyFor(UID).publicKey.toList()).isEqualTo(first.publicKey.toList())
        assertThat(DeviceKeyStore(dir, FakeWrapper()).current(UID)!!.publicKey.toList()).isEqualTo(first.publicKey.toList())
    }

    @Test
    fun `an unreadable device key starts a new device id with a new key`() {
        val before = localDevice.id
        File(dir, "device_key_v1_$UID.bin").writeBytes(FakeWrapper().wrap(byteArrayOf(9, 9)))

        val key = identity().keyFor(UID)

        assertThat(localDevice.id).isNotEqualTo(before)
        assertThat(DeviceKeyStore(dir, FakeWrapper()).current(UID)!!.publicKey.toList()).isEqualTo(key.publicKey.toList())
    }

    @Test
    fun `a ready device certifies its row with its key and the epoch`() = runTest {
        identity().certify(UID, epochKey)

        val key = keys.current(UID)!!
        assertThat(written).containsExactly(
            mapOf(
                DeviceRow.DEVICE_PUB to b64(key.publicKey),
                DeviceRow.STATUS to DeviceRow.ACTIVE,
                DeviceRow.CERT to expectedCert(key.publicKey),
                DeviceRow.CERT_EPOCH to 2,
            ),
        )
    }

    @Test
    fun `nothing is certified while linked devices are switched off`() = runTest {
        every { flags.isEnabled(FeatureFlag.LINKED_DEVICES) } returns false

        identity().certify(UID, epochKey)

        verify(exactly = 0) { rowRef.get(any<Source>()) }
        assertThat(written).isEmpty()
    }

    @Test
    fun `a device without a row yet is not certified`() = runTest {
        row(exists = false)

        identity().certify(UID, epochKey)

        assertThat(written).isEmpty()
    }

    @Test
    fun `a revoked device is not certified again`() = runTest {
        row(status = DeviceRow.REVOKED)

        identity().certify(UID, epochKey)

        assertThat(written).isEmpty()
    }

    @Test
    fun `a row that holds another device key is left alone`() = runTest {
        row(devicePub = b64(ConversationCrypto.generateKeyPair().second))

        identity().certify(UID, epochKey)

        assertThat(written).isEmpty()
    }

    @Test
    fun `a row already certified for this epoch is not written again`() = runTest {
        val key = identity().keyFor(UID)
        row(status = DeviceRow.ACTIVE, devicePub = b64(key.publicKey), cert = expectedCert(key.publicKey), certEpoch = 2)

        identity().certify(UID, epochKey)

        assertThat(written).isEmpty()
    }

    @Test
    fun `rotation wraps are read from this device's row, oldest first, without link wraps`() = runTest {
        val docs = listOf(
            wrapDoc(epoch = 3, authEpoch = 2),
            wrapDoc(epoch = 1, authEpoch = null),
            wrapDoc(epoch = 2, authEpoch = 1),
            mockk<DocumentSnapshot> { every { getLong("epoch") } returns null },
        )
        val wraps = mockk<CollectionReference> {
            every { get(Source.SERVER) } returns Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns docs })
        }
        every { rowRef.collection(DeviceRow.WRAPS) } returns wraps

        val read = identity().rotationWraps(UID)

        assertThat(read.map { it.epoch }).containsExactly(2, 3)
        assertThat(read.map { it.authEpoch }).containsExactly(1, 2)
    }

    private fun wrapDoc(epoch: Long, authEpoch: Long?): DocumentSnapshot = mockk {
        every { getLong("epoch") } returns epoch
        every { getLong("v") } returns 1L
        every { getString("eph") } returns b64(ByteArray(32))
        every { getString("nonce") } returns b64(ByteArray(12))
        every { getString("ct") } returns b64(ByteArray(40))
        every { getLong("authEpoch") } returns authEpoch
    }

    private fun revocationRow(status: String?, proof: String?, epoch: Long?) {
        val snapshot = mockk<DocumentSnapshot> {
            every { getString(DeviceRow.STATUS) } returns status
            every { getString(DeviceRow.REVOKE_PROOF) } returns proof
            every { getLong(DeviceRow.REVOKE_EPOCH) } returns epoch
        }
        every { rowRef.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    }

    @Test
    fun `a revoked row yields its proof and epoch`() = runTest {
        val proof = DeviceCert.revokeProof(UID, localDevice.id, epochKey)
        revocationRow(DeviceRow.REVOKED, b64(proof), 2L)

        val revocation = identity().revocation(UID)

        assertThat(revocation!!.epoch).isEqualTo(2)
        assertThat(revocation.proof!!.toList()).isEqualTo(proof.toList())
    }

    @Test
    fun `a row that is active, pending or has no status has no revocation`() = runTest {
        val proof = b64(DeviceCert.revokeProof(UID, localDevice.id, epochKey))
        listOf(DeviceRow.ACTIVE, DeviceRow.PENDING, null).forEach { status ->
            revocationRow(status, proof, 2L)

            assertThat(identity().revocation(UID)).isNull()
        }
    }

    @Test
    fun `a revoked row with a malformed proof or epoch still yields a revocation without the bad part`() = runTest {
        val proof = b64(DeviceCert.revokeProof(UID, localDevice.id, epochKey))
        revocationRow(DeviceRow.REVOKED, null, 2L)
        identity().revocation(UID)!!.let {
            assertThat(it.proof).isNull()
            assertThat(it.epoch).isEqualTo(2)
        }
        revocationRow(DeviceRow.REVOKED, "***", 2L)
        assertThat(identity().revocation(UID)!!.proof).isNull()
        revocationRow(DeviceRow.REVOKED, proof, null)
        identity().revocation(UID)!!.let {
            assertThat(it.proof).isNotNull()
            assertThat(it.epoch).isNull()
        }
        revocationRow(DeviceRow.REVOKED, proof, 0L)
        assertThat(identity().revocation(UID)!!.epoch).isNull()
    }

    @Test
    fun `no revocation is read while linked devices are switched off`() = runTest {
        every { flags.isEnabled(FeatureFlag.LINKED_DEVICES) } returns false
        revocationRow(DeviceRow.REVOKED, b64(ByteArray(32)), 2L)

        assertThat(identity().revocation(UID)).isNull()
        verify(exactly = 0) { rowRef.get(any<Source>()) }
    }

    @Test
    fun `a row that cannot be read has no revocation`() = runTest {
        every { rowRef.get(Source.SERVER) } returns Tasks.forException(IOException("offline"))

        assertThat(identity().revocation(UID)).isNull()
    }

    @Test
    fun `rotating the id and deleting the key start this device over`() {
        val before = localDevice.id
        identity().keyFor(UID)

        identity().rotateId()
        identity().deleteKey(UID)

        assertThat(localDevice.id).isNotEqualTo(before)
        assertThat(keys.current(UID)).isNull()
    }

    @Test
    fun `a row certified for an older epoch or still pending is certified again`() = runTest {
        val key = identity().keyFor(UID)
        row(status = DeviceRow.ACTIVE, devicePub = b64(key.publicKey), cert = expectedCert(key.publicKey), certEpoch = 1)
        identity().certify(UID, epochKey)
        row(status = DeviceRow.PENDING, devicePub = b64(key.publicKey), cert = expectedCert(key.publicKey), certEpoch = 2)
        identity().certify(UID, epochKey)
        row(status = DeviceRow.ACTIVE, devicePub = b64(key.publicKey), cert = "stale", certEpoch = 2)
        identity().certify(UID, epochKey)

        assertThat(written.size).isEqualTo(3)
    }
}
