package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import com.example.messenger.data.crypto.model.AccountSigner
import com.example.messenger.data.crypto.model.IdentityKey
import org.junit.jupiter.api.Test

class IdentityKeyringTest {

    private fun key(epoch: Int): IdentityKey =
        ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private fun ring(vararg keys: IdentityKey) = IdentityKeyring(keys.toList())

    private fun published(vararg keys: IdentityKey): Map<Int, String> = keys.associate { it.epoch to b64(it.publicKey) }

    private fun signer(generation: Int, pending: Boolean = false, publicKey: ByteArray = ByteArray(32)) =
        AccountSigner(generation, fromEpoch = 1, pending = pending, seed = ByteArray(32), publicKey = publicKey)

    private fun IdentityKeyring?.epochs() = this!!.keys.map { it.epoch }

    @Test
    fun `keys are kept in epoch order and the newest is the highest epoch`() {
        val ring = ring(key(3), key(1), key(2))

        assertThat(ring.keys.map { it.epoch }).containsExactly(1, 2, 3)
        assertThat(ring.newest.epoch).isEqualTo(3)
    }

    @Test
    fun `a keyring needs at least one key and one key per epoch`() {
        assertFailure { IdentityKeyring(emptyList()) }.isInstanceOf(IllegalArgumentException::class)
        assertFailure { ring(key(1), key(1)) }.isInstanceOf(IllegalArgumentException::class)
    }

    @Test
    fun `adding a key for an existing epoch replaces it`() {
        val replacement = key(1)

        val ring = ring(key(1), key(2)).with(replacement)

        assertThat(ring.keyFor(1)).isSameInstanceAs(replacement)
        assertThat(ring.keys.size).isEqualTo(2)
    }

    @Test
    fun `removing the only key leaves no ring`() {
        assertThat(ring(key(1)).without(1)).isNull()
        assertThat(ring(key(1), key(2)).without(2)!!.newest.epoch).isEqualTo(1)
    }

    @Test
    fun `newestOnly keeps the most recent epochs`() {
        assertThat(ring(key(1), key(2), key(3)).newestOnly(2).keys.map { it.epoch }).containsExactly(2, 3)
    }

    @Test
    fun `the digest changes when an epoch is added and not otherwise`() {
        val one = key(1)
        val two = key(2)

        assertThat(ring(one).digest()).isEqualTo(ring(one).digest())
        assertThat(ring(one, two).digest()).isNotEqualTo(ring(one).digest())
        assertThat(ring(one).digest()).isNotEqualTo(ring(key(1)).digest())
    }

    @Test
    fun `the digest changes with the signer`() {
        val one = key(1)

        assertThat(IdentityKeyring(listOf(one), signer(generation = 1)).digest())
            .isNotEqualTo(IdentityKeyring(listOf(one), signer(generation = 2)).digest())
        assertThat(IdentityKeyring(listOf(one), signer(generation = 1)).digest()).isNotEqualTo(ring(one).digest())
    }

    @Test
    fun `the digest covers the signer's pending flag and public key`() {
        val one = key(1)
        val settled = IdentityKeyring(listOf(one), signer(generation = 1)).digest()

        assertThat(IdentityKeyring(listOf(one), signer(generation = 1, pending = true)).digest()).isNotEqualTo(settled)
        assertThat(IdentityKeyring(listOf(one), signer(generation = 1, publicKey = ByteArray(32) { 1 })).digest())
            .isNotEqualTo(settled)
    }

    @Test
    fun `merging with nothing local takes the incoming keys`() {
        val one = key(1)
        val two = key(2)

        assertThat(IdentityKeyring.merge(null, ring(one, two), published(one, two)).epochs()).containsExactly(1, 2)
    }

    @Test
    fun `merging adds the epochs only one side has`() {
        val one = key(1)
        val two = key(2)
        val three = key(3)

        val merged = IdentityKeyring.merge(ring(one, two), ring(two, three), published(one, two, three))

        assertThat(merged.epochs()).containsExactly(1, 2, 3)
        assertThat(merged!!.newest).isSameInstanceAs(three)
    }

    @Test
    fun `the key the account published wins over the local one`() {
        val wrongLocal = key(2)
        val right = key(2)

        val merged = IdentityKeyring.merge(ring(wrongLocal), ring(right), published(right))

        assertThat(merged!!.keyFor(2)).isSameInstanceAs(right)
    }

    @Test
    fun `an incoming ring that contradicts a published local key is refused whole`() {
        val mine = key(1)

        assertThat(IdentityKeyring.merge(ring(mine), ring(key(1), key(2)), published(mine))).isNull()
    }

    @Test
    fun `when neither side matches the server the local key is kept`() {
        val mine = key(1)

        val merged = IdentityKeyring.merge(ring(mine), ring(key(1)), published(key(1)))

        assertThat(merged!!.keyFor(1)).isSameInstanceAs(mine)
    }

    @Test
    fun `an epoch the server has not published is kept from the local side`() {
        val mine = key(1)

        val merged = IdentityKeyring.merge(ring(mine), ring(key(1)), emptyMap())

        assertThat(merged!!.keyFor(1)).isSameInstanceAs(mine)
    }

    @Test
    fun `keys newer than anything the account published are dropped`() {
        val one = key(1)

        val merged = IdentityKeyring.merge(ring(key(3)), ring(one), published(one))

        assertThat(merged.epochs()).containsExactly(1)
    }

    @Test
    fun `nothing is left to merge when every key is newer than the server`() {
        assertThat(IdentityKeyring.merge(ring(key(3)), ring(key(2)), published(key(1)))).isNull()
    }

    @Test
    fun `the signer with the higher generation is kept`() {
        val local = IdentityKeyring(listOf(key(1)), signer(generation = 1))
        val incoming = IdentityKeyring(listOf(key(1)), signer(generation = 2))

        assertThat(IdentityKeyring.merge(local, incoming, emptyMap())!!.signer!!.generation).isEqualTo(2)
        assertThat(IdentityKeyring.merge(incoming, local, emptyMap())!!.signer!!.generation).isEqualTo(2)
    }

    @Test
    fun `a local signer survives a merge with a ring that has none`() {
        val local = IdentityKeyring(listOf(key(1)), signer(generation = 1))

        assertThat(IdentityKeyring.merge(local, ring(key(1)), emptyMap())!!.signer).isNotNull()
    }
}
