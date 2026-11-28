package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.DeviceKey
import com.google.crypto.tink.subtle.X25519
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

class DeviceKeyStore(
    private val baseDir: File,
    private val keyWrapper: KeyWrapper,
) {

    private val cache = ConcurrentHashMap<String, DeviceKey>()

    fun current(uid: String): DeviceKey? {
        cache[uid]?.let { return it }
        if (!keyFile(uid).exists()) return null
        val loaded = load(uid)
        return cache.putIfAbsent(uid, loaded) ?: loaded
    }

    @Synchronized
    fun create(uid: String): DeviceKey {
        val (privateKey, publicKey) = ConversationCrypto.generateKeyPair()
        baseDir.mkdirs()
        val staged = File(baseDir, "device_key_v1_$uid.bin.tmp")
        staged.writeBytes(keyWrapper.wrap(byteArrayOf(VERSION) + privateKey))
        Files.move(staged.toPath(), keyFile(uid).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        val key = DeviceKey(privateKey, publicKey)
        cache[uid] = key
        return key
    }

    @Synchronized
    fun delete(uid: String) {
        cache.remove(uid)
        keyFile(uid).delete()
    }

    private fun load(uid: String): DeviceKey {
        val bytes = keyWrapper.unwrap(keyFile(uid).readBytes())
        check(bytes.size == 1 + KEY_SIZE && bytes[0] == VERSION) { "device key file for $uid is present but unreadable" }
        val privateKey = bytes.copyOfRange(1, bytes.size)
        return DeviceKey(privateKey, X25519.publicFromPrivate(privateKey))
    }

    private fun keyFile(uid: String) = File(baseDir, "device_key_v1_$uid.bin")

    private companion object {
        const val VERSION: Byte = 1
        const val KEY_SIZE = 32
    }
}
