package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import com.google.crypto.tink.subtle.X25519
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DeviceKeyStoreTest {

    @TempDir
    lateinit var dir: File

    private val file get() = File(dir, "device_key_v1_uid1.bin")

    @Test
    fun `a created device key reloads unchanged`() {
        val created = DeviceKeyStore(dir, FakeWrapper()).create("uid1")

        val reloaded = DeviceKeyStore(dir, FakeWrapper()).current("uid1")!!

        assertThat(reloaded.privateKey.toList()).isEqualTo(created.privateKey.toList())
        assertThat(reloaded.publicKey.toList()).isEqualTo(created.publicKey.toList())
        assertThat(created.publicKey.toList()).isEqualTo(X25519.publicFromPrivate(created.privateKey).toList())
    }

    @Test
    fun `current never creates a key`() {
        assertThat(DeviceKeyStore(dir, FakeWrapper()).current("uid1")).isNull()
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun `each account gets its own device key`() {
        val store = DeviceKeyStore(dir, FakeWrapper())

        assertThat(store.create("uid1").publicKey.toList()).isNotEqualTo(store.create("uid2").publicKey.toList())
    }

    @Test
    fun `creating a key again replaces the old one`() {
        val store = DeviceKeyStore(dir, FakeWrapper())
        store.create("uid1")

        val second = store.create("uid1")

        assertThat(DeviceKeyStore(dir, FakeWrapper()).current("uid1")!!.publicKey.toList()).isEqualTo(second.publicKey.toList())
    }

    @Test
    fun `the key file is wrapped and no staging file is left behind`() {
        val key = DeviceKeyStore(dir, FakeWrapper()).create("uid1")
        val plain = byteArrayOf(1) + key.privateKey

        assertThat(file.readBytes().toList()).isNotEqualTo(plain.toList())
        assertThat(FakeWrapper().unwrap(file.readBytes()).toList()).isEqualTo(plain.toList())
        assertThat(dir.list()!!.toList()).containsExactly("device_key_v1_uid1.bin")
    }

    @Test
    fun `an unreadable key file is reported and left in place`() {
        val corrupt = FakeWrapper().wrap(byteArrayOf(1, 2, 3))
        file.writeBytes(corrupt)

        assertFailure { DeviceKeyStore(dir, FakeWrapper()).current("uid1") }.isInstanceOf(IllegalStateException::class)
        assertThat(file.readBytes().toList()).isEqualTo(corrupt.toList())
    }

    @Test
    fun `a key file of another format version is unreadable`() {
        file.writeBytes(FakeWrapper().wrap(byteArrayOf(2) + ConversationCrypto.generateKeyPair().first))

        assertFailure { DeviceKeyStore(dir, FakeWrapper()).current("uid1") }.isInstanceOf(IllegalStateException::class)
    }

    @Test
    fun `delete removes the key from disk and memory`() {
        val store = DeviceKeyStore(dir, FakeWrapper())
        store.create("uid1")

        store.delete("uid1")

        assertThat(store.current("uid1")).isNull()
        assertThat(file.exists()).isFalse()
    }
}
