package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.X25519
import java.nio.ByteBuffer

object IdentityKeyCodec {

    const val SIZE = 69
    private const val VERSION: Byte = 1
    private const val KEY_SIZE = 32

    fun encode(key: IdentityKey): ByteArray =
        ByteBuffer.allocate(SIZE)
            .put(VERSION)
            .putInt(key.epoch)
            .put(key.privateKey)
            .put(key.publicKey)
            .array()

    fun decode(bytes: ByteArray): IdentityKey? {
        if (bytes.size != SIZE || bytes[0] != VERSION) return null
        val buffer = ByteBuffer.wrap(bytes, 1, SIZE - 1)
        val epoch = buffer.int
        val privateKey = ByteArray(KEY_SIZE).also { buffer.get(it) }
        val publicKey = ByteArray(KEY_SIZE).also { buffer.get(it) }
        if (epoch < 1) return null
        val derived = runCatching { X25519.publicFromPrivate(privateKey) }.getOrNull() ?: return null
        if (!derived.contentEquals(publicKey)) return null
        return IdentityKey(privateKey, publicKey, epoch)
    }
}
