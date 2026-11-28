package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.IdentityKey
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class IdentityKeyStoreTest {

    @TempDir
    lateinit var dir: File

    @Test
    fun `created key reloads from disk unchanged`() {
        val first = IdentityKeyStore(dir, FakeWrapper()).create("uid1")
        val second = IdentityKeyStore(dir, FakeWrapper()).current("uid1")
        assertThat(second).isNotNull()
        assertThat(second!!.publicKey.toList()).isEqualTo(first.publicKey.toList())
        assertThat(second.epoch).isEqualTo(1)
    }

    @Test
    fun `current never creates a key`() {
        val store = IdentityKeyStore(dir, FakeWrapper())

        assertThat(store.current("uid1")).isNull()
        assertThat(store.hasLocalKey("uid1")).isFalse()
        assertThat(File(dir, "identity_v1_uid1.bin").exists()).isFalse()
    }

    @Test
    fun `require throws when there is no key`() {
        assertFailure { IdentityKeyStore(dir, FakeWrapper()).require("uid1") }
            .isInstanceOf(IdentityUnavailableException::class)
    }

    @Test
    fun `installed key is what current returns, also after a restart`() {
        val (priv, pub) = ConversationCrypto.generateKeyPair()
        val restored = IdentityKey(priv, pub, 4)

        IdentityKeyStore(dir, FakeWrapper()).install("uid1", IdentityKeyring.of(restored), mapOf(4 to b64(pub)))
        val reloaded = IdentityKeyStore(dir, FakeWrapper()).current("uid1")

        assertThat(reloaded!!.epoch).isEqualTo(4)
        assertThat(reloaded.privateKey.toList()).isEqualTo(priv.toList())
    }

    @Test
    fun `different accounts get different keys`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val a = store.create("uid1")
        val b = store.create("uid2")
        assertThat(a.publicKey.toList()).isNotEqualTo(b.publicKey.toList())
    }

    @Test
    fun `a new epoch keeps the older keys for old messages`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val first = store.create("uid1")

        val second = store.addEpoch("uid1", epoch = 2)

        val reloaded = IdentityKeyStore(dir, FakeWrapper())
        assertThat(reloaded.current("uid1")!!.publicKey.toList()).isEqualTo(second.publicKey.toList())
        assertThat(reloaded.keyFor("uid1", 1)!!.publicKey.toList()).isEqualTo(first.publicKey.toList())
        assertThat(reloaded.keyFor("uid1", 3)).isNull()
    }

    @Test
    fun `a new epoch on a device without keys starts a ring`() {
        val store = IdentityKeyStore(dir, FakeWrapper())

        store.addEpoch("uid1", epoch = 4)

        assertThat(store.ring("uid1")!!.keys.map { it.epoch }).containsExactly(4)
    }

    @Test
    fun `discarding an epoch keeps the others`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val first = store.create("uid1")
        store.addEpoch("uid1", epoch = 2)

        store.discard("uid1", 2)

        assertThat(IdentityKeyStore(dir, FakeWrapper()).current("uid1")!!.publicKey.toList())
            .isEqualTo(first.publicKey.toList())
    }

    @Test
    fun `discarding the last epoch leaves no key`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")

        store.discard("uid1", 1)

        assertThat(store.hasLocalKey("uid1")).isFalse()
        assertThat(IdentityKeyStore(dir, FakeWrapper()).current("uid1")).isNull()
    }

    @Test
    fun `installing a ring merges it with the keys already here`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val mine = store.create("uid1")
        val (priv, pub) = ConversationCrypto.generateKeyPair()
        val newer = IdentityKey(priv, pub, 2)

        store.install("uid1", IdentityKeyring.of(newer), mapOf(1 to b64(mine.publicKey), 2 to b64(pub)))

        val ring = IdentityKeyStore(dir, FakeWrapper()).ring("uid1")!!
        assertThat(ring.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(ring.newest.publicKey.toList()).isEqualTo(pub.toList())
    }

    @Test
    fun `a ring that contradicts a key the account published is refused`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val mine = store.create("uid1")
        val (priv, pub) = ConversationCrypto.generateKeyPair()

        val result = store.install("uid1", IdentityKeyring.of(IdentityKey(priv, pub, 1)), mapOf(1 to b64(mine.publicKey)))

        assertThat(result).isNull()
        assertThat(store.current("uid1")!!.publicKey.toList()).isEqualTo(mine.publicKey.toList())
    }

    @Test
    fun `an unreadable key file is set aside when a ring is installed`() {
        val file = File(dir, "identity_v1_uid1.bin")
        val corrupt = byteArrayOf(9, 9, 9)
        file.writeBytes(corrupt)
        val (priv, pub) = ConversationCrypto.generateKeyPair()

        val installed = IdentityKeyStore(dir, FakeWrapper())
            .install("uid1", IdentityKeyring.of(IdentityKey(priv, pub, 2)), mapOf(2 to b64(pub)))

        assertThat(installed!!.newest.publicKey.toList()).isEqualTo(pub.toList())
        assertThat(IdentityKeyStore(dir, FakeWrapper()).current("uid1")!!.publicKey.toList()).isEqualTo(pub.toList())
        assertThat(File(dir, "identity_v1_uid1.rejected.bin").readBytes().toList()).isEqualTo(corrupt.toList())
    }

    @Test
    fun `an unreadable key file does not stop a new epoch`() {
        File(dir, "identity_v1_uid1.bin").writeBytes(byteArrayOf(9, 9, 9))

        val created = IdentityKeyStore(dir, FakeWrapper()).addEpoch("uid1", epoch = 3)

        assertThat(IdentityKeyStore(dir, FakeWrapper()).ring("uid1")!!.keys.map { it.epoch }).containsExactly(3)
        assertThat(created.epoch).isEqualTo(3)
    }

    @Test
    fun `a key file from before the keyring still loads`() {
        val (priv, pub) = ConversationCrypto.generateKeyPair()
        File(dir, "identity_v1_uid1.bin").writeBytes(FakeWrapper().wrap(IdentityKeyCodec.encode(IdentityKey(priv, pub, 3))))

        val ring = IdentityKeyStore(dir, FakeWrapper()).ring("uid1")!!

        assertThat(ring.keys.map { it.epoch }).containsExactly(3)
        assertThat(ring.newest.privateKey.toList()).isEqualTo(priv.toList())
    }

    @Test
    fun `saving leaves no staging file behind`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")
        store.addEpoch("uid1", epoch = 2)

        assertThat(dir.list()!!.toList()).containsExactly("identity_v1_uid1.bin")
    }

    @Test
    fun `delete removes the key from disk and memory`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")

        store.delete("uid1")

        assertThat(store.current("uid1")).isNull()
        assertThat(File(dir, "identity_v1_uid1.bin").exists()).isFalse()
    }

    @Test
    fun `a quarantined key is no longer used but its bytes are kept`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1", epoch = 3)
        val bytes = File(dir, "identity_v1_uid1.bin").readBytes()

        store.quarantine("uid1")

        assertThat(store.current("uid1")).isNull()
        assertThat(IdentityKeyStore(dir, FakeWrapper()).hasLocalKey("uid1")).isFalse()
        assertThat(File(dir, "identity_v1_uid1.rejected.bin").readBytes().toList()).isEqualTo(bytes.toList())
    }

    @Test
    fun `setting epochs aside keeps the rest and a copy of the old file`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val first = store.create("uid1")
        store.addEpoch("uid1", epoch = 2)
        val before = File(dir, "identity_v1_uid1.bin").readBytes()

        store.setAside("uid1", listOf(2))

        assertThat(IdentityKeyStore(dir, FakeWrapper()).ring("uid1")!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(store.current("uid1")!!.publicKey.toList()).isEqualTo(first.publicKey.toList())
        assertThat(File(dir, "identity_v1_uid1.rejected.bin").readBytes().toList()).isEqualTo(before.toList())
    }

    @Test
    fun `setting every epoch aside leaves no key but keeps the copy`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1", epoch = 3)

        store.setAside("uid1", listOf(3))

        assertThat(store.hasLocalKey("uid1")).isFalse()
        assertThat(File(dir, "identity_v1_uid1.rejected.bin").exists()).isTrue()
    }

    @Test
    fun `setting nothing aside keeps the copy from last time`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")
        store.addEpoch("uid1", epoch = 2)
        val before = File(dir, "identity_v1_uid1.bin").readBytes()
        store.setAside("uid1", listOf(2))

        store.setAside("uid1", emptyList())

        assertThat(File(dir, "identity_v1_uid1.rejected.bin").readBytes().toList()).isEqualTo(before.toList())
    }

    @Test
    fun `setting epochs aside again replaces the earlier copy`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")
        store.addEpoch("uid1", epoch = 2)
        store.setAside("uid1", listOf(2))
        store.addEpoch("uid1", epoch = 3)
        val before = File(dir, "identity_v1_uid1.bin").readBytes()

        store.setAside("uid1", listOf(3))

        assertThat(File(dir, "identity_v1_uid1.rejected.bin").readBytes().toList()).isEqualTo(before.toList())
    }

    @Test
    fun `a remembered behind state survives a restart until it is forgotten`() {
        IdentityKeyStore(dir, FakeWrapper()).rememberBehind("uid1", E2eeState.Behind(hasVault = true))

        assertThat(IdentityKeyStore(dir, FakeWrapper()).behindState("uid1")).isEqualTo(E2eeState.Behind(hasVault = true))

        IdentityKeyStore(dir, FakeWrapper()).forgetBehind("uid1")
        assertThat(IdentityKeyStore(dir, FakeWrapper()).behindState("uid1")).isNull()
    }

    @Test
    fun `a behind state with no vault is remembered without one`() {
        IdentityKeyStore(dir, FakeWrapper()).rememberBehind("uid1", E2eeState.Behind(hasVault = false))

        assertThat(IdentityKeyStore(dir, FakeWrapper()).behindState("uid1")).isEqualTo(E2eeState.Behind(hasVault = false))
    }

    @Test
    fun `delete also forgets the behind state`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")
        store.rememberBehind("uid1", E2eeState.Behind(hasVault = false))

        store.delete("uid1")

        assertThat(store.behindState("uid1")).isNull()
    }

    @Test
    fun `delete also removes a quarantined key`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        store.create("uid1")
        store.quarantine("uid1")

        store.delete("uid1")

        assertThat(File(dir, "identity_v1_uid1.rejected.bin").exists()).isFalse()
    }

    @Test
    fun `key file is wrapped before it reaches disk`() {
        val store = IdentityKeyStore(dir, FakeWrapper())
        val key = store.create("uid1")
        val raw = File(dir, "identity_v1_uid1.bin").readBytes()
        assertThat(raw.toList()).isNotEqualTo(IdentityKeyringCodec.encode(IdentityKeyring.of(key)).toList())
        assertThat(FakeWrapper().unwrap(raw).toList()).isEqualTo(IdentityKeyringCodec.encode(IdentityKeyring.of(key)).toList())
    }

    @Test
    fun `present but unreadable key file is not silently replaced`() {
        IdentityKeyStore(dir, FakeWrapper()).create("uid1")
        val file = File(dir, "identity_v1_uid1.bin")
        val corrupt = byteArrayOf(9, 9, 9)
        file.writeBytes(corrupt)

        val result = runCatching { IdentityKeyStore(dir, FakeWrapper()).current("uid1") }

        assertThat(result.isFailure).isTrue()
        assertThat(file.readBytes().toList()).isEqualTo(corrupt.toList())
    }
}
