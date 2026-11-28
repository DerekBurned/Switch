package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import com.example.messenger.data.crypto.model.IdentityKey
import org.junit.jupiter.api.Test

class IdentityKeyCodecTest {

    private fun newKey(epoch: Int = 3): IdentityKey {
        val (privateKey, publicKey) = ConversationCrypto.generateKeyPair()
        return IdentityKey(privateKey, publicKey, epoch)
    }

    @Test
    fun `encode then decode returns the same key`() {
        val key = newKey()

        val decoded = IdentityKeyCodec.decode(IdentityKeyCodec.encode(key))

        assertThat(decoded).isNotNull()
        assertThat(decoded!!.epoch).isEqualTo(3)
        assertThat(decoded.privateKey.toList()).isEqualTo(key.privateKey.toList())
        assertThat(decoded.publicKey.toList()).isEqualTo(key.publicKey.toList())
    }

    @Test
    fun `encoded key is the fixed blob size`() {
        assertThat(IdentityKeyCodec.encode(newKey()).size).isEqualTo(IdentityKeyCodec.SIZE)
    }

    @Test
    fun `rejects a blob whose public key does not match its private key`() {
        val key = newKey()
        val other = newKey()
        val mismatched = IdentityKey(key.privateKey, other.publicKey, key.epoch)

        assertThat(IdentityKeyCodec.decode(IdentityKeyCodec.encode(mismatched))).isNull()
    }

    @Test
    fun `rejects wrong size, wrong version and non-positive epoch`() {
        val good = IdentityKeyCodec.encode(newKey())
        val wrongVersion = good.copyOf().also { it[0] = 2 }
        val zeroEpoch = IdentityKeyCodec.encode(newKey(epoch = 0))

        assertThat(IdentityKeyCodec.decode(good.copyOf(good.size - 1))).isNull()
        assertThat(IdentityKeyCodec.decode(wrongVersion)).isNull()
        assertThat(IdentityKeyCodec.decode(zeroEpoch)).isNull()
    }
}
