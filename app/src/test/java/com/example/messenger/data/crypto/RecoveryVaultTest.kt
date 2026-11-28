package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.android.gms.tasks.Tasks
import com.google.crypto.tink.subtle.Hkdf
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.SecureRandom

private const val UID = "uid1"

class RecoveryVaultTest {

    private val doc = mockk<DocumentReference>()
    private val transaction = mockk<Transaction>()
    private val firestore = mockk<FirebaseFirestore>()
    private val written = slot<Any>()
    private val code = RecoveryCode.generate()

    private fun key(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private val oldRing = IdentityKeyring.of(key(1))
    private val newRing = IdentityKeyring(listOf(oldRing.newest, key(2)))

    @BeforeEach
    fun setUp() {
        every { firestore.collection("users") } returns mockk {
            every { document(UID) } returns mockk {
                every { collection("recovery") } returns mockk { every { document("identity") } returns doc }
            }
        }
        every { transaction.set(doc, capture(written)) } returns transaction
        every { firestore.runTransaction(any<Transaction.Function<RewrapResult>>()) } answers {
            Tasks.forResult(firstArg<Transaction.Function<RewrapResult>>().apply(transaction))
        }
    }

    private fun vault() = RecoveryVault(firestore)

    private fun snapshot(version: Int?, wraps: List<Map<String, Any>>?): DocumentSnapshot {
        val snapshot = mockk<DocumentSnapshot>()
        every { snapshot.exists() } returns (version != null)
        every { snapshot.getLong("version") } returns version?.toLong()
        every { snapshot.get("wraps") } returns wraps
        return snapshot
    }

    private fun wrapFields(wrap: SealedWrap) = mapOf(
        "kind" to "code",
        "kdf" to "hkdf-sha256",
        "salt" to b64(wrap.salt),
        "nonce" to b64(wrap.nonce),
        "ct" to b64(wrap.ciphertext),
    )

    private fun vaultHolding(ring: IdentityKeyring, sealedWith: RecoveryCode) =
        snapshot(RecoveryCipher.VERSION, listOf(wrapFields(RecoveryCipher.seal(UID, sealedWith, ring))))

    private fun firstFormatVault(identity: IdentityKey, sealedWith: RecoveryCode): DocumentSnapshot {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wrapKey = Hkdf.computeHkdf("HMACSHA256", sealedWith.bytes, salt, "msgr-recovery-v1|$UID".toByteArray(), 32)
        val blob = ConversationCrypto.encrypt(wrapKey, IdentityKeyCodec.encode(identity), "$UID|v1".toByteArray())
        return snapshot(1, listOf(wrapFields(SealedWrap(salt, blob.nonce, blob.ciphertext))))
    }

    private fun serverHas(snapshot: DocumentSnapshot) {
        every { transaction.get(doc) } returns snapshot
        every { doc.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    }

    @Suppress("UNCHECKED_CAST")
    private fun writtenRing(): IdentityKeyring {
        val fields = written.captured as Map<String, Any>
        val wraps = fields["wraps"] as List<Map<String, Any>>
        return RecoveryCipher.open(UID, code, SealedWrap(unb64(wraps[0]["salt"] as String), unb64(wraps[0]["nonce"] as String), unb64(wraps[0]["ct"] as String)))
    }

    @Test
    fun `a stored vault seals the whole keyring under its newest epoch`() = runTest {
        every { doc.set(capture(written)) } returns Tasks.forResult(null)

        vault().store(UID, code, newRing)

        assertThat(writtenRing().keys.map { it.epoch }).containsExactly(1, 2)
        assertThat((written.captured as Map<*, *>)["epoch"]).isEqualTo(2)
    }

    @Test
    fun `a vault made with this code is re-wrapped with the new keyring`() = runTest {
        serverHas(vaultHolding(oldRing, code))

        val result = vault().rewrapAsync(UID, code, newRing).await()

        assertThat(result).isEqualTo(RewrapResult.Rewrapped)
        assertThat(writtenRing().keys.map { it.epoch }).containsExactly(1, 2)
        assertThat((written.captured as Map<*, *>)["version"]).isEqualTo(RecoveryCipher.VERSION)
    }

    @Test
    fun `a vault from before the keyring made with this code is re-wrapped`() = runTest {
        serverHas(firstFormatVault(oldRing.newest, code))

        val result = vault().rewrapAsync(UID, code, newRing).await()

        assertThat(result).isEqualTo(RewrapResult.Rewrapped)
        assertThat(writtenRing().keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `a vault another device made with a different code is not overwritten`() = runTest {
        serverHas(vaultHolding(oldRing, RecoveryCode.generate()))

        val result = vault().rewrapAsync(UID, code, newRing).await()

        assertThat(result).isEqualTo(RewrapResult.Replaced)
        verify(exactly = 0) { transaction.set(any(), any()) }
    }

    @Test
    fun `a deleted vault is not brought back by a re-wrap`() = runTest {
        serverHas(snapshot(null, null))

        val result = vault().rewrapAsync(UID, code, newRing).await()

        assertThat(result).isEqualTo(RewrapResult.Missing)
        verify(exactly = 0) { transaction.set(any(), any()) }
    }

    @Test
    fun `opening a vault returns every epoch it holds`() = runTest {
        serverHas(vaultHolding(newRing, code))

        assertThat(vault().open(UID, code).keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `opening with the wrong code or no vault is reported as such`() = runTest {
        serverHas(vaultHolding(newRing, code))
        assertFailure { vault().open(UID, RecoveryCode.generate()) }.isInstanceOf(WrongRecoveryCodeException::class)

        serverHas(snapshot(null, null))
        assertFailure { vault().open(UID, code) }.isInstanceOf(NoRecoveryVaultException::class)
    }
}
