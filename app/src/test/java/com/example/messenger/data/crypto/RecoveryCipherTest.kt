package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Hkdf
import org.junit.jupiter.api.Test
import java.security.SecureRandom

class RecoveryCipherTest {

    private fun key(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private val identity = key(2)
    private val ring = IdentityKeyring(listOf(key(1), identity))

    private fun sealFirstFormat(uid: String, code: RecoveryCode, key: IdentityKey): SealedWrap {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wrapKey = Hkdf.computeHkdf("HMACSHA256", code.bytes, salt, "msgr-recovery-v1|$uid".toByteArray(), 32)
        val blob = ConversationCrypto.encrypt(wrapKey, IdentityKeyCodec.encode(key), "$uid|v1".toByteArray())
        return SealedWrap(salt, blob.nonce, blob.ciphertext)
    }

    @Test
    fun `the right code opens the sealed keyring`() {
        val code = RecoveryCode.generate()
        val sealed = RecoveryCipher.seal("uid1", code, ring)

        val opened = RecoveryCipher.open("uid1", code, sealed)

        assertThat(opened.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(opened.newest.privateKey.toList()).isEqualTo(identity.privateKey.toList())
        assertThat(opened.newest.publicKey.toList()).isEqualTo(identity.publicKey.toList())
    }

    @Test
    fun `a vault written before the keyring opens as a one-key ring`() {
        val code = RecoveryCode.generate()
        val sealed = sealFirstFormat("uid1", code, identity)

        val opened = RecoveryCipher.open("uid1", code, sealed, version = 1)

        assertThat(opened.keys.map { it.epoch }).containsExactly(2)
        assertThat(opened.newest.privateKey.toList()).isEqualTo(identity.privateKey.toList())
    }

    @Test
    fun `a wrap cannot be opened as the other format version`() {
        val code = RecoveryCode.generate()

        assertFailure { RecoveryCipher.open("uid1", code, RecoveryCipher.seal("uid1", code, ring), version = 1) }
            .isInstanceOf(WrongRecoveryCodeException::class)
        assertFailure { RecoveryCipher.open("uid1", code, sealFirstFormat("uid1", code, identity)) }
            .isInstanceOf(WrongRecoveryCodeException::class)
    }

    @Test
    fun `a wrong code is reported as a wrong code`() {
        val sealed = RecoveryCipher.seal("uid1", RecoveryCode.generate(), ring)

        assertFailure { RecoveryCipher.open("uid1", RecoveryCode.generate(), sealed) }
            .isInstanceOf(WrongRecoveryCodeException::class)
    }

    @Test
    fun `a wrap for one account cannot be opened as another account`() {
        val code = RecoveryCode.generate()
        val sealed = RecoveryCipher.seal("uid1", code, ring)

        assertFailure { RecoveryCipher.open("uid2", code, sealed) }
            .isInstanceOf(WrongRecoveryCodeException::class)
    }

    @Test
    fun `every seal uses a fresh salt and nonce`() {
        val code = RecoveryCode.generate()
        val first = RecoveryCipher.seal("uid1", code, ring)
        val second = RecoveryCipher.seal("uid1", code, ring)

        assertThat(first.salt.toList() == second.salt.toList()).isEqualTo(false)
        assertThat(first.ciphertext.toList() == second.ciphertext.toList()).isEqualTo(false)
    }
}
