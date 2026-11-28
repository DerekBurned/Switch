package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.AccountSigner
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.X25519
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

object IdentityKeyringCodec {

    private const val VERSION: Byte = 2
    private const val KEY_SIZE = 32
    private const val ENTRY_SIZE = 4 + KEY_SIZE + KEY_SIZE
    private const val SIGNER_SIZE = 4 + 4 + 1 + KEY_SIZE + KEY_SIZE
    private const val MAX_KEYS = 0xFFFF

    fun encode(ring: IdentityKeyring): ByteArray {
        require(ring.keys.size <= MAX_KEYS) { "too many keys to encode" }
        val signer = ring.signer
        val size = 1 + 2 + ring.keys.size * ENTRY_SIZE + 1 + if (signer != null) SIGNER_SIZE else 0
        val buffer = ByteBuffer.allocate(size)
            .put(VERSION)
            .putShort(ring.keys.size.toShort())
        ring.keys.forEach { buffer.putInt(it.epoch).put(it.privateKey).put(it.publicKey) }
        if (signer == null) {
            buffer.put(0)
        } else {
            buffer.put(1)
                .putInt(signer.generation)
                .putInt(signer.fromEpoch)
                .put(if (signer.pending) 1 else 0)
                .put(signer.seed)
                .put(signer.publicKey)
        }
        return buffer.array()
    }

    fun decode(bytes: ByteArray): IdentityKeyring? {
        if (bytes.isEmpty()) return null
        if (bytes[0] != VERSION) return IdentityKeyCodec.decode(bytes)?.let { IdentityKeyring.of(it) }
        return try {
            val buffer = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
            val count = buffer.short.toInt() and MAX_KEYS
            if (count == 0) return null
            val keys = List(count) {
                val epoch = buffer.int
                val privateKey = ByteArray(KEY_SIZE).also { buffer.get(it) }
                val publicKey = ByteArray(KEY_SIZE).also { buffer.get(it) }
                validKey(epoch, privateKey, publicKey) ?: return null
            }
            if (keys.distinctBy { it.epoch }.size != keys.size) return null
            val signer = when (buffer.get().toInt()) {
                0 -> null
                1 -> validSigner(buffer) ?: return null
                else -> return null
            }
            if (buffer.hasRemaining()) return null
            IdentityKeyring(keys, signer)
        } catch (e: BufferUnderflowException) {
            null
        }
    }

    private fun validKey(epoch: Int, privateKey: ByteArray, publicKey: ByteArray): IdentityKey? {
        if (epoch < 1) return null
        val derived = runCatching { X25519.publicFromPrivate(privateKey) }.getOrNull() ?: return null
        return if (derived.contentEquals(publicKey)) IdentityKey(privateKey, publicKey, epoch) else null
    }

    private fun validSigner(buffer: ByteBuffer): AccountSigner? {
        val generation = buffer.int
        val fromEpoch = buffer.int
        val pending = when (buffer.get().toInt()) {
            0 -> false
            1 -> true
            else -> return null
        }
        val seed = ByteArray(KEY_SIZE).also { buffer.get(it) }
        val publicKey = ByteArray(KEY_SIZE).also { buffer.get(it) }
        if (generation < 1 || fromEpoch < 1) return null
        val derived = runCatching { Ed25519Sign.KeyPair.newKeyPairFromSeed(seed).publicKey }.getOrNull() ?: return null
        return if (derived.contentEquals(publicKey)) AccountSigner(generation, fromEpoch, pending, seed, publicKey) else null
    }
}
