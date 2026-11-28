package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer

class RecoveryCodeStoreTest {

    @TempDir
    lateinit var dir: File

    private val digest = b64(ByteArray(32) { it.toByte() })

    @Test
    fun `a saved code comes back with the keyring it was saved for`() {
        val code = RecoveryCode.generate()
        RecoveryCodeStore(dir, FakeWrapper()).save("uid1", code, digest)

        val loaded = RecoveryCodeStore(dir, FakeWrapper()).load("uid1")!!

        assertThat(loaded.code).isEqualTo(code)
        assertThat(loaded.ringDigest).isEqualTo(digest)
    }

    @Test
    fun `a code saved before the keyring loads with no digest, so the vault is re-wrapped`() {
        val code = RecoveryCode.generate()
        val v1 = ByteBuffer.allocate(1 + 4 + RecoveryCode.SECRET_SIZE).put(1).putInt(3).put(code.bytes).array()
        File(dir, "recovery_v1_uid1.bin").writeBytes(FakeWrapper().wrap(v1))

        val loaded = RecoveryCodeStore(dir, FakeWrapper()).load("uid1")!!

        assertThat(loaded.code).isEqualTo(code)
        assertThat(loaded.ringDigest).isNotEqualTo(digest)
        assertThat(loaded.ringDigest).isEqualTo("")
    }

    @Test
    fun `an unreadable record is treated as no code`() {
        File(dir, "recovery_v1_uid1.bin").writeBytes(byteArrayOf(9, 9, 9))

        assertThat(RecoveryCodeStore(dir, FakeWrapper()).load("uid1")).isNull()
    }

    @Test
    fun `a record of either size with an unknown version is treated as no code`() {
        val code = RecoveryCode.generate()
        val digestSized = ByteBuffer.allocate(1 + 32 + RecoveryCode.SECRET_SIZE).put(7).put(ByteArray(32)).put(code.bytes).array()
        val epochSized = ByteBuffer.allocate(1 + 4 + RecoveryCode.SECRET_SIZE).put(7).putInt(3).put(code.bytes).array()
        val file = File(dir, "recovery_v1_uid1.bin")
        val store = RecoveryCodeStore(dir, FakeWrapper())

        file.writeBytes(FakeWrapper().wrap(digestSized))
        assertThat(store.load("uid1")).isNull()

        file.writeBytes(FakeWrapper().wrap(epochSized))
        assertThat(store.load("uid1")).isNull()
    }

    @Test
    fun `a digest of the wrong size is refused`() {
        assertFailure { RecoveryCodeStore(dir, FakeWrapper()).save("uid1", RecoveryCode.generate(), b64(ByteArray(8))) }
            .isInstanceOf(IllegalArgumentException::class)
    }

    @Test
    fun `delete removes the code`() {
        val store = RecoveryCodeStore(dir, FakeWrapper())
        store.save("uid1", RecoveryCode.generate(), digest)

        store.delete("uid1")

        assertThat(store.load("uid1")).isNull()
    }
}
