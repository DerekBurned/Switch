package com.example.messenger.data.device

import android.text.TextUtils
import android.util.Log
import android.util.SparseArray
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.ConversationCrypto
import com.example.messenger.data.crypto.DeviceCert
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.FakeWrapper
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.IdentityKeyring
import com.example.messenger.data.crypto.KeyringSealer
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.crypto.RotateResult
import com.example.messenger.data.crypto.SealedKeyring
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.unb64
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.google.firebase.firestore.WriteBatch
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.HttpsCallableReference
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private const val UID = "uid1"
private const val THIS_ID = "this-device"
private const val OTHER_ID = "other-device"
private const val TARGET_ID = "target-device"

class LinkedDevicesTest {

    @TempDir
    lateinit var dir: File

    private lateinit var keyStore: IdentityKeyStore
    private lateinit var one: IdentityKey
    private lateinit var oldRing: IdentityKeyring
    private lateinit var next: IdentityKey
    private lateinit var rotated: IdentityKeyring

    private val thisKey = deviceKey()
    private val otherKey = deviceKey()
    private val targetKey = deviceKey()

    private val firestore = mockk<FirebaseFirestore>()
    private val functions = mockk<FirebaseFunctions>()
    private val registry = mockk<PeerKeyRegistry>()
    private val identity = mockk<DeviceIdentity>()
    private val bootstrap = mockk<E2eeBootstrap>()
    private val batch = mockk<WriteBatch>()
    private val usersCol = mockk<CollectionReference>()
    private val userRef = mockk<DocumentReference>()
    private val rows = mockk<CollectionReference>()
    private val keyRef = mockk<DocumentReference>()
    private val callable = mockk<HttpsCallableReference>()

    private val refs = mutableMapOf<String, DocumentReference>()
    private val wrapRefs = mutableMapOf<String, DocumentReference>()
    private val wrapDocs = mutableMapOf<String, List<DocumentSnapshot>>()
    private val rowReads = mutableMapOf<String, DocumentSnapshot>()
    private val absent = mockk<DocumentSnapshot> { every { exists() } returns false }

    private val batchSets = mutableListOf<Pair<DocumentReference, Map<String, Any>>>()
    private val batchUpdates = mutableListOf<Pair<DocumentReference, Map<String, Any>>>()
    private val batchDeletes = mutableListOf<DocumentReference>()
    private val transaction = mockk<Transaction>()
    private val transactionDeletes = mutableListOf<DocumentReference>()

    private fun deviceKey() = ConversationCrypto.generateKeyPair().let { (priv, pub) -> DeviceKey(priv, pub) }

    private fun identityKey(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        mockkConstructor(SparseArray::class)
        every { anyConstructed<SparseArray<Any>>().get(any()) } returns null
        every { anyConstructed<SparseArray<Any>>().put(any(), any()) } just runs
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }

        keyStore = IdentityKeyStore(dir, FakeWrapper())
        one = keyStore.create(UID)
        oldRing = keyStore.ring(UID)!!

        every { identity.deviceId } returns THIS_ID
        every { identity.keyFor(UID) } returns thisKey
        every { firestore.collection("users") } returns usersCol
        every { usersCol.document(UID) } returns userRef
        every { userRef.collection("devices") } returns rows
        every { userRef.get(Source.SERVER) } returns Tasks.forResult(userDoc(null))
        every { rows.document(any()) } answers { refFor(firstArg()) }
        every { firestore.batch() } returns batch
        every { batch.set(any<DocumentReference>(), any<Any>()) } answers {
            @Suppress("UNCHECKED_CAST")
            batchSets += firstArg<DocumentReference>() to (secondArg<Any>() as Map<String, Any>)
            batch
        }
        every { batch.update(any<DocumentReference>(), any<Map<String, Any>>()) } answers {
            batchUpdates += firstArg<DocumentReference>() to secondArg<Map<String, Any>>()
            batch
        }
        every { batch.delete(any()) } answers {
            batchDeletes += firstArg<DocumentReference>()
            batch
        }
        every { batch.commit() } returns Tasks.forResult(null)
        every { transaction.get(any<DocumentReference>()) } answers { rowReads[firstArg<DocumentReference>().id] ?: absent }
        every { transaction.delete(any()) } answers {
            transactionDeletes += firstArg<DocumentReference>()
            transaction
        }
        every { firestore.runTransaction(any<Transaction.Function<Boolean>>()) } answers {
            Tasks.forResult(firstArg<Transaction.Function<Boolean>>().apply(transaction))
        }
        every { registry.keyDocument(UID, any()) } returns keyRef
        every { registry.keyFields(any()) } answers { mapOf("pub" to b64(firstArg<IdentityKey>().publicKey), "epoch" to firstArg<IdentityKey>().epoch) }
        every { keyRef.get(Source.SERVER) } returns Tasks.forResult(absent)
        every { functions.getHttpsCallable("signOutEverywhere") } returns callable
        every { callable.call() } returns Tasks.forResult(mockk<HttpsCallableResult>())
        rowsOnServer()
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(SparseArray::class)
        unmockkStatic(TextUtils::class)
        unmockkStatic(Log::class)
    }

    private fun linkedDevices() = LinkedDevices(
        firestore = firestore,
        functions = functions,
        identityKeyStore = keyStore,
        peerKeyRegistry = registry,
        deviceIdentity = identity,
        bootstrap = bootstrap,
    )

    private fun refFor(id: String): DocumentReference = refs.getOrPut(id) {
        val wraps = mockk<CollectionReference> {
            every { document(any()) } answers { wrapRef(id, firstArg<String>().toInt()) }
            every { get(Source.SERVER) } answers {
                Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns wrapDocs[id].orEmpty() })
            }
        }
        mockk {
            every { this@mockk.id } returns id
            every { collection("wraps") } returns wraps
            every { get(Source.SERVER) } answers { Tasks.forResult(rowReads[id] ?: absent) }
            every { delete() } returns Tasks.forResult(null)
        }
    }

    private fun wrapRef(id: String, epoch: Int): DocumentReference =
        wrapRefs.getOrPut("$id/$epoch") { mockk() }

    private fun userDoc(token: String?): DocumentSnapshot = mockk {
        every { getString("fcmToken") } returns token
    }

    private fun row(
        id: String,
        status: String? = DeviceRow.ACTIVE,
        pub: String? = null,
        cert: String? = null,
        certEpoch: Long? = null,
        createdAt: Long? = null,
        fcmToken: String? = null,
    ): DocumentSnapshot = mockk {
        every { this@mockk.id } returns id
        every { exists() } returns true
        every { reference } returns refFor(id)
        every { getString(DeviceRow.STATUS) } returns status
        every { getString(DeviceRow.DEVICE_PUB) } returns pub
        every { getString(DeviceRow.CERT) } returns cert
        every { getLong(DeviceRow.CERT_EPOCH) } returns certEpoch
        every { getLong(DeviceRow.CREATED_AT) } returns createdAt
        every { getLong(DeviceRow.LAST_SEEN_AT) } returns 99L
        every { getString(DeviceRow.NAME) } returns "name-$id"
        every { getString(DeviceRow.PLATFORM) } returns "android"
        every { getString(DeviceRow.APP_VERSION) } returns "0.2.2.0"
        every { getString(DeviceRow.FCM_TOKEN) } returns fcmToken
    }

    private fun certifiedRow(id: String, key: DeviceKey, signer: IdentityKey = one, createdAt: Long? = 1L, fcmToken: String? = null) = row(
        id = id,
        pub = b64(key.publicKey),
        cert = b64(DeviceCert.sign(UID, id, key.publicKey, signer)),
        certEpoch = signer.epoch.toLong(),
        createdAt = createdAt,
        fcmToken = fcmToken,
    )

    private fun rowsOnServer(vararg docs: DocumentSnapshot) {
        every { rows.get(Source.SERVER) } returns Tasks.forResult(mockk<QuerySnapshot> { every { documents } returns docs.toList() })
    }

    private fun revokeFixture(targetToken: String? = null) {
        rowsOnServer(
            certifiedRow(THIS_ID, thisKey, createdAt = 1L),
            certifiedRow(OTHER_ID, otherKey, createdAt = 2L),
            certifiedRow(TARGET_ID, targetKey, createdAt = 3L, fcmToken = targetToken),
        )
    }

    private fun rotates() {
        coEvery { bootstrap.rotateEpoch(any()) } coAnswers {
            next = identityKey(2)
            rotated = oldRing.with(next)
            firstArg<suspend (IdentityKeyring, IdentityKeyring) -> Unit>().invoke(oldRing, rotated)
            RotateResult.Rotated
        }
    }

    private fun updatesFor(id: String): List<Map<String, Any>> = batchUpdates.filter { it.first === refFor(id) }.map { it.second }

    private fun sealedFrom(fields: Map<String, Any>) = SealedKeyring(
        epoch = fields["epoch"] as Int,
        version = fields["v"] as Int,
        ephemeralPub = unb64(fields["eph"] as String),
        nonce = unb64(fields["nonce"] as String),
        ciphertext = unb64(fields["ct"] as String),
        authEpoch = fields["authEpoch"] as Int?,
    )

    private fun denied() = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

    private fun keyDoc(pub: String?): DocumentSnapshot = mockk {
        every { exists() } returns (pub != null)
        every { getString("pub") } returns pub
    }

    @Test
    fun `a device with a valid cert for the newest key is certified`() = runTest {
        rowsOnServer(certifiedRow(OTHER_ID, otherKey))

        val device = linkedDevices().list(UID)!!.single()

        assertThat(device.certified).isTrue()
        assertThat(device.status).isEqualTo(DeviceStatus.Active)
        assertThat(device.name).isEqualTo("name-$OTHER_ID")
        assertThat(device.platform).isEqualTo("android")
        assertThat(device.appVersion).isEqualTo("0.2.2.0")
        assertThat(device.lastSeenAt).isEqualTo(99L)
    }

    @Test
    fun `a cert for an older epoch is not certified`() = runTest {
        keyStore.addEpoch(UID, 2)
        rowsOnServer(certifiedRow(OTHER_ID, otherKey, signer = one))

        assertThat(linkedDevices().list(UID)!!.single().certified).isFalse()
    }

    @Test
    fun `a cert for the newest epoch is certified after a rotation`() = runTest {
        val two = keyStore.addEpoch(UID, 2)
        rowsOnServer(certifiedRow(OTHER_ID, otherKey, signer = two))

        assertThat(linkedDevices().list(UID)!!.single().certified).isTrue()
    }

    @Test
    fun `a forged cert is not certified`() = runTest {
        val stranger = identityKey(1)
        rowsOnServer(
            row(
                OTHER_ID,
                pub = b64(otherKey.publicKey),
                cert = b64(DeviceCert.sign(UID, OTHER_ID, otherKey.publicKey, stranger)),
                certEpoch = 1L,
            ),
        )

        assertThat(linkedDevices().list(UID)!!.single().certified).isFalse()
    }

    @Test
    fun `a cert made for another device key is not certified`() = runTest {
        rowsOnServer(
            row(
                OTHER_ID,
                pub = b64(otherKey.publicKey),
                cert = b64(DeviceCert.sign(UID, OTHER_ID, targetKey.publicKey, one)),
                certEpoch = 1L,
            ),
        )

        assertThat(linkedDevices().list(UID)!!.single().certified).isFalse()
    }

    @Test
    fun `a pending row is never certified`() = runTest {
        rowsOnServer(
            row(
                OTHER_ID,
                status = DeviceRow.PENDING,
                pub = b64(otherKey.publicKey),
                cert = b64(DeviceCert.sign(UID, OTHER_ID, otherKey.publicKey, one)),
                certEpoch = 1L,
            ),
        )

        val device = linkedDevices().list(UID)!!.single()

        assertThat(device.status).isEqualTo(DeviceStatus.Pending)
        assertThat(device.certified).isFalse()
    }

    @Test
    fun `a legacy row without a status is unknown and not certified`() = runTest {
        rowsOnServer(row(OTHER_ID, status = null))

        val device = linkedDevices().list(UID)!!.single()

        assertThat(device.status).isEqualTo(DeviceStatus.Unknown)
        assertThat(device.certified).isFalse()
    }

    @Test
    fun `a revoked row keeps its status and is not certified`() = runTest {
        rowsOnServer(row(OTHER_ID, status = DeviceRow.REVOKED))

        val device = linkedDevices().list(UID)!!.single()

        assertThat(device.status).isEqualTo(DeviceStatus.Revoked)
        assertThat(device.certified).isFalse()
    }

    @Test
    fun `malformed base64 or a missing key is not certified and does not crash`() = runTest {
        rowsOnServer(
            row("bad-cert", pub = b64(otherKey.publicKey), cert = "!!!not base64!!!", certEpoch = 1L, createdAt = 1L),
            row("bad-pub", pub = "%%%", cert = b64(ByteArray(32)), certEpoch = 1L, createdAt = 2L),
            row("no-pub", pub = null, cert = b64(ByteArray(32)), certEpoch = 1L, createdAt = 3L),
            row("no-cert", pub = b64(otherKey.publicKey), cert = null, certEpoch = 1L, createdAt = 4L),
            row("no-epoch", pub = b64(otherKey.publicKey), cert = b64(ByteArray(32)), certEpoch = null, createdAt = 5L),
        )

        val devices = linkedDevices().list(UID)!!

        assertThat(devices).hasSize(5)
        assertThat(devices.any { it.certified }).isFalse()
    }

    @Test
    fun `without a local keyring nothing is certified`() = runTest {
        keyStore.delete(UID)
        rowsOnServer(certifiedRow(OTHER_ID, otherKey))

        assertThat(linkedDevices().list(UID)!!.single().certified).isFalse()
    }

    @Test
    fun `this device comes first and the rest by creation time with unknown times last`() = runTest {
        rowsOnServer(
            certifiedRow("a", otherKey, createdAt = 30L),
            certifiedRow("b", otherKey, createdAt = null),
            certifiedRow(THIS_ID, thisKey, createdAt = 50L),
            certifiedRow("c", otherKey, createdAt = 10L),
        )

        val devices = linkedDevices().list(UID)!!

        assertThat(devices.map { it.id }).containsExactly(THIS_ID, "c", "a", "b")
        assertThat(devices.map { it.thisDevice }).containsExactly(true, false, false, false)
    }

    @Test
    fun `a failed read gives null`() = runTest {
        every { rows.get(Source.SERVER) } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().list(UID)).isNull()
    }

    @Test
    fun `removing a device rotates the key, seals it for the others and revokes the target in one batch`() = runTest {
        revokeFixture(targetToken = "token")
        val targetWrap = mockk<DocumentSnapshot> { every { reference } returns wrapRef(TARGET_ID, 1) }
        wrapDocs[TARGET_ID] = listOf(targetWrap)
        rotates()

        val result = linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)

        assertThat(result).isEqualTo(RevokeResult.Revoked)
        verify(exactly = 1) { batch.commit() }

        val keySet = batchSets.single { it.first === keyRef }.second
        assertThat(keySet["pub"]).isEqualTo(b64(next.publicKey))

        val wrap = batchSets.single { it.first === wrapRef(OTHER_ID, 2) }.second
        val opened = KeyringSealer.openRotation(UID, OTHER_ID, otherKey, one, sealedFrom(wrap))
        assertThat(opened).isNotNull()
        assertThat(opened!!.ring.newest.epoch).isEqualTo(2)
        assertThat(b64(opened.ring.newest.publicKey)).isEqualTo(b64(next.publicKey))
        assertThat(opened.retireRecoveryCode).isTrue()
        assertThat(batchSets.none { it.first === wrapRef(TARGET_ID, 2) }).isTrue()

        val selfWrap = batchSets.single { it.first === wrapRef(THIS_ID, 2) }.second
        val selfOpened = KeyringSealer.openRotation(UID, THIS_ID, thisKey, oldRing.newest, sealedFrom(selfWrap))
        assertThat(selfOpened).isNotNull()
        assertThat(selfOpened!!.ring.newest.epoch).isEqualTo(2)
        assertThat(b64(selfOpened.ring.newest.publicKey)).isEqualTo(b64(next.publicKey))
        assertThat(selfOpened.ring.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(selfOpened.retireRecoveryCode).isFalse()

        val otherUpdate = updatesFor(OTHER_ID).single()
        assertThat(otherUpdate[DeviceRow.CERT_EPOCH]).isEqualTo(2)
        assertThat(DeviceCert.isValid(UID, OTHER_ID, otherKey.publicKey, unb64(otherUpdate[DeviceRow.CERT] as String), next)).isTrue()

        val thisUpdate = updatesFor(THIS_ID).single()
        assertThat(thisUpdate[DeviceRow.CERT_EPOCH]).isEqualTo(2)
        assertThat(DeviceCert.isValid(UID, THIS_ID, thisKey.publicKey, unb64(thisUpdate[DeviceRow.CERT] as String), next)).isTrue()

        val targetUpdate = updatesFor(TARGET_ID).single()
        assertThat(targetUpdate[DeviceRow.STATUS]).isEqualTo(DeviceRow.REVOKED)
        assertThat(targetUpdate[DeviceRow.REVOKE_EPOCH]).isEqualTo(1)
        assertThat(targetUpdate[DeviceRow.REVOKED_AT] is Long).isTrue()
        assertThat(DeviceCert.isValidRevokeProof(UID, TARGET_ID, unb64(targetUpdate[DeviceRow.REVOKE_PROOF] as String), one)).isTrue()
        assertThat(targetUpdate[DeviceRow.CERT]).isEqualTo(FieldValue.delete())
        assertThat(targetUpdate[DeviceRow.CERT_EPOCH]).isEqualTo(FieldValue.delete())
        assertThat(targetUpdate[DeviceRow.FCM_TOKEN]).isEqualTo(FieldValue.delete())

        assertThat(batchDeletes).containsExactly(wrapRef(TARGET_ID, 1))
    }

    @Test
    fun `the legacy token on the user document is cleared when it is the removed device's token`() = runTest {
        revokeFixture(targetToken = "token")
        every { userRef.get(Source.SERVER) } returns Tasks.forResult(userDoc("token"))
        rotates()

        linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)

        val userUpdate = batchUpdates.single { it.first === userRef }.second
        assertThat(userUpdate["fcmToken"]).isEqualTo(FieldValue.delete())
    }

    @Test
    fun `the legacy token on the user document is kept when it belongs to another device`() = runTest {
        revokeFixture(targetToken = "token")
        every { userRef.get(Source.SERVER) } returns Tasks.forResult(userDoc("someone else"))
        rotates()

        linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)

        assertThat(batchUpdates.none { it.first === userRef }).isTrue()
    }

    @Test
    fun `the legacy token is kept when there is none on the user document or on the target`() = runTest {
        revokeFixture(targetToken = null)
        rotates()

        linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)

        assertThat(batchUpdates.none { it.first === userRef }).isTrue()
    }

    @Test
    fun `a device row that stays unusable after certifying fails without rotating`() = runTest {
        coEvery { identity.certify(any(), any()) } just runs
        rowsOnServer(
            row(THIS_ID, status = DeviceRow.PENDING, pub = b64(thisKey.publicKey)),
            certifiedRow(OTHER_ID, otherKey),
            certifiedRow(TARGET_ID, targetKey),
        )

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        rowsOnServer(
            certifiedRow(THIS_ID, otherKey),
            certifiedRow(OTHER_ID, otherKey),
            certifiedRow(TARGET_ID, targetKey),
        )

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        rowsOnServer(certifiedRow(OTHER_ID, otherKey), certifiedRow(TARGET_ID, targetKey))

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        coVerify(exactly = 3) { identity.certify(UID, match { it.isOldNewest() }) }
        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    private fun IdentityKey.isOldNewest(): Boolean =
        epoch == oldRing.newest.epoch && publicKey.contentEquals(oldRing.newest.publicKey)

    @Test
    fun `a certify that makes this device row usable lets the removal go on`() = runTest {
        rotates()
        rowsOnServer(
            row(THIS_ID, status = DeviceRow.PENDING, pub = b64(thisKey.publicKey)),
            certifiedRow(OTHER_ID, otherKey),
            certifiedRow(TARGET_ID, targetKey),
        )
        coEvery { identity.certify(UID, match { it.isOldNewest() }) } coAnswers {
            revokeFixture()
        }

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Revoked)

        coVerify(exactly = 1) { identity.certify(UID, match { it.isOldNewest() }) }
        assertThat(batchSets.any { it.first === wrapRef(THIS_ID, 2) }).isTrue()
    }

    @Test
    fun `a certify that fails stops the removal before the key rotates`() = runTest {
        coEvery { identity.certify(any(), any()) } throws IOException("offline")
        rowsOnServer(
            row(THIS_ID, status = DeviceRow.PENDING, pub = b64(thisKey.publicKey)),
            certifiedRow(OTHER_ID, otherKey),
            certifiedRow(TARGET_ID, targetKey),
        )

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    @Test
    fun `this device row going away during the rotation fails before anything is written`() = runTest {
        revokeFixture()
        rotates()
        var reads = 0
        every { rows.get(Source.SERVER) } answers {
            reads++
            Tasks.forResult(
                mockk<QuerySnapshot> {
                    every { documents } returns if (reads > 1) {
                        listOf(certifiedRow(OTHER_ID, otherKey), certifiedRow(TARGET_ID, targetKey))
                    } else {
                        listOf(certifiedRow(THIS_ID, thisKey), certifiedRow(OTHER_ID, otherKey), certifiedRow(TARGET_ID, targetKey))
                    }
                },
            )
        }

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.Failed)

        verify(exactly = 0) { batch.commit() }
        verify(exactly = 0) { callable.call() }
    }

    @Test
    fun `removing this device is refused before the key rotates`() = runTest {
        revokeFixture()

        assertThat(linkedDevices().revoke(UID, THIS_ID, setOf(OTHER_ID, TARGET_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    @Test
    fun `a missing or already removed device is not found before the key rotates`() = runTest {
        revokeFixture()
        assertThat(linkedDevices().revoke(UID, "nobody", setOf(OTHER_ID, TARGET_ID), stolen = false)).isEqualTo(RevokeResult.NotFound)

        rowsOnServer(certifiedRow(OTHER_ID, otherKey), row(TARGET_ID, status = DeviceRow.REVOKED))
        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.NotFound)

        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    @Test
    fun `a changed list of receiving devices is reported before the key rotates`() = runTest {
        revokeFixture()

        assertThat(linkedDevices().revoke(UID, TARGET_ID, emptySet(), stolen = false)).isEqualTo(RevokeResult.RecipientsChanged)
        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID, "extra"), stolen = false)).isEqualTo(RevokeResult.RecipientsChanged)

        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    @Test
    fun `an uncertified device is not a receiving device`() = runTest {
        rowsOnServer(
            certifiedRow(THIS_ID, thisKey),
            row(OTHER_ID, status = null, pub = b64(otherKey.publicKey)),
            certifiedRow(TARGET_ID, targetKey),
        )
        rotates()

        assertThat(linkedDevices().revoke(UID, TARGET_ID, emptySet(), stolen = false)).isEqualTo(RevokeResult.Revoked)
        assertThat(batchSets.none { it.first === wrapRef(OTHER_ID, 2) }).isTrue()
    }

    @Test
    fun `a read error before the rotation fails without rotating`() = runTest {
        every { rows.get(Source.SERVER) } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)

        coVerify(exactly = 0) { bootstrap.rotateEpoch(any()) }
    }

    @Test
    fun `a keyring that is not current is reported and nothing is written`() = runTest {
        revokeFixture()
        coEvery { bootstrap.rotateEpoch(any()) } returns RotateResult.NotCurrent

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.NotCurrent)

        verify(exactly = 0) { batch.commit() }
        verify(exactly = 0) { callable.call() }
    }

    @Test
    fun `a receiving set that changed during the rotation is reported`() = runTest {
        revokeFixture()
        rotates()
        var reads = 0
        every { rows.get(Source.SERVER) } answers {
            reads++
            val extra = if (reads > 1) certifiedRow("late", targetKey) else certifiedRow("early", targetKey, createdAt = 9L)
            Tasks.forResult(
                mockk<QuerySnapshot> {
                    every { documents } returns listOf(
                        certifiedRow(THIS_ID, thisKey),
                        certifiedRow(OTHER_ID, otherKey),
                        certifiedRow(TARGET_ID, targetKey),
                    ) + if (reads > 1) listOf(extra) else emptyList()
                },
            )
        }

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.RecipientsChanged)
        verify(exactly = 0) { batch.commit() }
    }

    @Test
    fun `a target that vanished during the rotation is not found`() = runTest {
        revokeFixture()
        rotates()
        var reads = 0
        every { rows.get(Source.SERVER) } answers {
            reads++
            Tasks.forResult(
                mockk<QuerySnapshot> {
                    every { documents } returns if (reads > 1) {
                        listOf(certifiedRow(THIS_ID, thisKey), certifiedRow(OTHER_ID, otherKey))
                    } else {
                        listOf(certifiedRow(THIS_ID, thisKey), certifiedRow(OTHER_ID, otherKey), certifiedRow(TARGET_ID, targetKey))
                    }
                },
            )
        }

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.NotFound)
        verify(exactly = 0) { batch.commit() }
    }

    @Test
    fun `a new key epoch that is already published is reported and nothing is written`() = runTest {
        revokeFixture()
        rotates()
        every { keyRef.get(Source.SERVER) } returns Tasks.forResult(keyDoc("someone else's key"))

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.KeyTaken)

        verify(exactly = 0) { batch.commit() }
        verify(exactly = 0) { callable.call() }
    }

    @Test
    fun `a refused commit while another key holds the new epoch is reported as taken`() = runTest {
        revokeFixture()
        rotates()
        val taken = Tasks.forResult(keyDoc("someone else's key"))
        every { keyRef.get(Source.SERVER) } returnsMany listOf(Tasks.forResult(absent), taken)
        every { batch.commit() } returns Tasks.forException(denied())

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.KeyTaken)
    }

    @Test
    fun `a refused commit without a foreign key at the new epoch is a failure`() = runTest {
        revokeFixture()
        rotates()
        every { batch.commit() } returns Tasks.forException(denied())

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Failed)
    }

    @Test
    fun `any other commit failure is a failure and the other sessions are left alone`() = runTest {
        revokeFixture()
        rotates()
        every { batch.commit() } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.Failed)

        verify(exactly = 0) { callable.call() }
    }

    @Test
    fun `a stolen device signs every session out after the rotation`() = runTest {
        revokeFixture()
        rotates()

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.Revoked)

        verify(exactly = 1) { callable.call() }
    }

    @Test
    fun `a failed sign out after the rotation is reported on its own`() = runTest {
        revokeFixture()
        rotates()
        every { callable.call() } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)).isEqualTo(RevokeResult.RevokedSignOutFailed)
        verify(exactly = 1) { batch.commit() }
    }

    @Test
    fun `signing out everywhere reports success`() = runTest {
        assertThat(linkedDevices().signOutEverywhere()).isTrue()

        verify(exactly = 1) { callable.call() }
    }

    @Test
    fun `signing out everywhere reports a failure`() = runTest {
        every { callable.call() } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().signOutEverywhere()).isFalse()
    }

    @Test
    fun `a device that is not stolen never triggers the sign out`() = runTest {
        revokeFixture()
        rotates()

        assertThat(linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = false)).isEqualTo(RevokeResult.Revoked)

        verify(exactly = 0) { callable.call() }
    }

    @Test
    fun `a stolen device revoke that is cancelled after the batch was sent still signs every session out`() = runTest {
        revokeFixture()
        rotates()
        val commit = TaskCompletionSource<Void>()
        every { batch.commit() } returns commit.task
        var result: RevokeResult? = null
        val job = launch {
            result = linkedDevices().revoke(UID, TARGET_ID, setOf(OTHER_ID), stolen = true)
        }
        try {
            runCurrent()
            verify(exactly = 1) { batch.commit() }
            verify(exactly = 0) { callable.call() }

            job.cancel()
            runCurrent()
        } finally {
            commit.trySetResult(null)
        }
        runCurrent()

        verify(exactly = 1) { callable.call() }
        assertThat(job.isCompleted).isTrue()
        assertThat(result == null || result == RevokeResult.Revoked).isTrue()
    }

    @Test
    fun `only a pending row of another device can be removed`() = runTest {
        rowReads["p"] = row("p", status = DeviceRow.PENDING)
        rowReads["a"] = certifiedRow("a", otherKey)
        rowReads["l"] = row("l", status = null)
        rowReads["r"] = row("r", status = DeviceRow.REVOKED)
        rowReads[THIS_ID] = row(THIS_ID, status = DeviceRow.PENDING)
        val devices = linkedDevices()

        assertThat(devices.removePending(UID, "a")).isFalse()
        assertThat(devices.removePending(UID, "l")).isFalse()
        assertThat(devices.removePending(UID, "r")).isFalse()
        assertThat(devices.removePending(UID, THIS_ID)).isFalse()
        assertThat(devices.removePending(UID, "missing")).isFalse()
        assertThat(transactionDeletes).isEmpty()

        assertThat(devices.removePending(UID, "p")).isTrue()
        assertThat(transactionDeletes).containsExactly(refFor("p"))
    }

    @Test
    fun `a failed transaction for a pending row is reported as not removed`() = runTest {
        rowReads["p"] = row("p", status = DeviceRow.PENDING)
        every { firestore.runTransaction(any<Transaction.Function<Boolean>>()) } returns Tasks.forException(IOException("offline"))

        assertThat(linkedDevices().removePending(UID, "p")).isFalse()
    }
}
