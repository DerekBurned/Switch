package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.AccountSigner
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Ed25519Sign
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class IdentityKeyringCodecTest {

    private fun key(epoch: Int): IdentityKey =
        ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private fun signer(pending: Boolean = false): AccountSigner {
        val pair = Ed25519Sign.KeyPair.newKeyPair()
        return AccountSigner(generation = 2, fromEpoch = 3, pending = pending, seed = pair.privateKey, publicKey = pair.publicKey)
    }

    @Test
    fun `a ring of several epochs comes back unchanged`() {
        val keys = listOf(key(1), key(2), key(5))

        val decoded = IdentityKeyringCodec.decode(IdentityKeyringCodec.encode(IdentityKeyring(keys)))!!

        assertThat(decoded.keys.map { it.epoch }).containsExactly(1, 2, 5)
        decoded.keys.zip(keys).forEach { (got, want) ->
            assertThat(got.privateKey.toList()).isEqualTo(want.privateKey.toList())
            assertThat(got.publicKey.toList()).isEqualTo(want.publicKey.toList())
        }
        assertThat(decoded.signer).isNull()
    }

    @Test
    fun `the signer slot comes back unchanged`() {
        val original = signer(pending = true)

        val decoded = IdentityKeyringCodec.decode(IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), original)))!!

        val signer = decoded.signer!!
        assertThat(signer.generation).isEqualTo(2)
        assertThat(signer.fromEpoch).isEqualTo(3)
        assertThat(signer.pending).isTrue()
        assertThat(signer.seed.toList()).isEqualTo(original.seed.toList())
        assertThat(signer.publicKey.toList()).isEqualTo(original.publicKey.toList())
    }

    @Test
    fun `a signer that is no longer pending comes back that way`() {
        val decoded = IdentityKeyringCodec.decode(IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), signer(pending = false))))!!

        assertThat(decoded.signer!!.pending).isFalse()
    }

    @Test
    fun `a signer with no generation or no first epoch is rejected`() {
        val noGeneration = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), signer()))
        ByteBuffer.wrap(noGeneration).putInt(noGeneration.size - 73, 0)
        val noFirstEpoch = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), signer()))
        ByteBuffer.wrap(noFirstEpoch).putInt(noFirstEpoch.size - 69, 0)

        assertThat(IdentityKeyringCodec.decode(noGeneration)).isNull()
        assertThat(IdentityKeyringCodec.decode(noFirstEpoch)).isNull()
    }

    @Test
    fun `a single key from the first format reads as a one-key ring`() {
        val old = key(4)

        val decoded = IdentityKeyringCodec.decode(IdentityKeyCodec.encode(old))!!

        assertThat(decoded.keys.map { it.epoch }).containsExactly(4)
        assertThat(decoded.newest.privateKey.toList()).isEqualTo(old.privateKey.toList())
    }

    @Test
    fun `truncated or padded bytes are rejected`() {
        val good = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1), key(2))))

        assertThat(IdentityKeyringCodec.decode(good.copyOf(good.size - 1))).isNull()
        assertThat(IdentityKeyringCodec.decode(good + 0)).isNull()
        assertThat(IdentityKeyringCodec.decode(ByteArray(0))).isNull()
    }

    @Test
    fun `a ring that claims no keys is rejected`() {
        assertThat(IdentityKeyringCodec.decode(byteArrayOf(2, 0, 0, 0))).isNull()
    }

    @Test
    fun `a key whose public half does not match its private half is rejected`() {
        val bytes = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1))))
        bytes[bytes.size - 2] = (bytes[bytes.size - 2] + 1).toByte()

        assertThat(IdentityKeyringCodec.decode(bytes)).isNull()
    }

    @Test
    fun `a zero epoch or a repeated epoch is rejected`() {
        val zero = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1))))
        ByteBuffer.wrap(zero).putInt(3, 0)
        val repeated = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1), key(2))))
        ByteBuffer.wrap(repeated).putInt(3 + 68, 1)

        assertThat(IdentityKeyringCodec.decode(zero)).isNull()
        assertThat(IdentityKeyringCodec.decode(repeated)).isNull()
    }

    @Test
    fun `a signer whose public key does not match its seed is rejected`() {
        val bytes = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), signer()))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()

        assertThat(IdentityKeyringCodec.decode(bytes)).isNull()
    }

    @Test
    fun `an unknown signer flag is rejected`() {
        val bytes = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1))))
        bytes[bytes.size - 1] = 7

        assertThat(IdentityKeyringCodec.decode(bytes)).isNull()
    }

    @Test
    fun `an unknown pending flag is rejected`() {
        val bytes = IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1)), signer()))
        bytes[bytes.size - 65] = 9

        assertThat(IdentityKeyringCodec.decode(bytes)).isNull()
    }
}
