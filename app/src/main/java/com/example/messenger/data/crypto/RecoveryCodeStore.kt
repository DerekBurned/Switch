package com.example.messenger.data.crypto

import java.io.File
import java.nio.ByteBuffer

class StoredRecoveryCode(val code: RecoveryCode, val ringDigest: String)

class RecoveryCodeStore(
    private val baseDir: File,
    private val keyWrapper: KeyWrapper,
) {

    fun load(uid: String): StoredRecoveryCode? {
        val file = file(uid)
        if (!file.exists()) return null
        val bytes = runCatching { keyWrapper.unwrap(file.readBytes()) }.getOrNull() ?: return null
        return when {
            bytes.size == SIZE && bytes[0] == VERSION -> {
                val buffer = ByteBuffer.wrap(bytes, 1, SIZE - 1)
                val digest = ByteArray(DIGEST_SIZE).also { buffer.get(it) }
                val secret = ByteArray(RecoveryCode.SECRET_SIZE).also { buffer.get(it) }
                RecoveryCode.fromBytes(secret)?.let { StoredRecoveryCode(it, b64(digest)) }
            }
            bytes.size == V1_SIZE && bytes[0] == V1 -> {
                val secret = bytes.copyOfRange(V1_SIZE - RecoveryCode.SECRET_SIZE, V1_SIZE)
                RecoveryCode.fromBytes(secret)?.let { StoredRecoveryCode(it, UNKNOWN_DIGEST) }
            }
            else -> null
        }
    }

    fun save(uid: String, code: RecoveryCode, ringDigest: String) {
        val digest = unb64(ringDigest)
        require(digest.size == DIGEST_SIZE) { "ring digest must be $DIGEST_SIZE bytes" }
        val bytes = ByteBuffer.allocate(SIZE)
            .put(VERSION)
            .put(digest)
            .put(code.bytes)
            .array()
        baseDir.mkdirs()
        file(uid).writeBytes(keyWrapper.wrap(bytes))
    }

    fun delete(uid: String) {
        file(uid).delete()
    }

    private fun file(uid: String) = File(baseDir, "recovery_v1_$uid.bin")

    private companion object {
        const val VERSION: Byte = 2
        const val V1: Byte = 1
        const val DIGEST_SIZE = 32
        const val SIZE = 1 + DIGEST_SIZE + RecoveryCode.SECRET_SIZE
        const val V1_SIZE = 1 + 4 + RecoveryCode.SECRET_SIZE
        const val UNKNOWN_DIGEST = ""
    }
}
