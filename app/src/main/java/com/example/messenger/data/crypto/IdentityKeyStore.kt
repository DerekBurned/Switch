package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.IdentityKey
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

class IdentityUnavailableException(uid: String) :
    IllegalStateException("no identity key on this device for $uid")

class IdentityKeyStore(
    private val baseDir: File,
    private val keyWrapper: KeyWrapper,
) {

    private val cache = ConcurrentHashMap<String, IdentityKeyring>()

    fun hasLocalKey(uid: String): Boolean = cache.containsKey(uid) || keyFile(uid).exists()

    fun ring(uid: String): IdentityKeyring? {
        cache[uid]?.let { return it }
        if (!keyFile(uid).exists()) return null
        val loaded = load(uid)
        return cache.putIfAbsent(uid, loaded) ?: loaded
    }

    fun current(uid: String): IdentityKey? = ring(uid)?.newest

    fun keyFor(uid: String, epoch: Int): IdentityKey? = ring(uid)?.keyFor(epoch)

    fun require(uid: String): IdentityKey = current(uid) ?: throw IdentityUnavailableException(uid)

    @Synchronized
    fun create(uid: String, epoch: Int = 1): IdentityKey =
        generate(epoch).also { persist(uid, IdentityKeyring.of(it)) }

    @Synchronized
    fun addEpoch(uid: String, epoch: Int): IdentityKey {
        val key = generate(epoch)
        persist(uid, readableRing(uid)?.with(key) ?: IdentityKeyring.of(key))
        return key
    }

    @Synchronized
    fun install(uid: String, incoming: IdentityKeyring, published: Map<Int, String>): IdentityKeyring? {
        val merged = IdentityKeyring.merge(readableRing(uid), incoming, published) ?: return null
        persist(uid, merged)
        return merged
    }

    @Synchronized
    fun discard(uid: String, epoch: Int) {
        val remaining = readableRing(uid)?.without(epoch)
        if (remaining == null) {
            cache.remove(uid)
            keyFile(uid).delete()
        } else {
            persist(uid, remaining)
        }
    }

    @Synchronized
    fun setAside(uid: String, epochs: Collection<Int>) {
        if (epochs.isEmpty()) return
        keyFile(uid).takeIf { it.exists() }?.copyTo(rejectedFile(uid), overwrite = true)
        epochs.forEach { discard(uid, it) }
    }

    fun behindState(uid: String): E2eeState.Behind? {
        val file = behindFile(uid)
        if (!file.exists()) return null
        val hasVault = runCatching { file.readBytes().firstOrNull() == HAS_VAULT }.getOrDefault(false)
        return E2eeState.Behind(hasVault)
    }

    @Synchronized
    fun rememberBehind(uid: String, state: E2eeState.Behind) {
        baseDir.mkdirs()
        behindFile(uid).writeBytes(byteArrayOf(if (state.hasVault) HAS_VAULT else NO_VAULT))
    }

    @Synchronized
    fun forgetBehind(uid: String) {
        behindFile(uid).delete()
    }

    @Synchronized
    fun delete(uid: String) {
        cache.remove(uid)
        keyFile(uid).delete()
        rejectedFile(uid).delete()
        behindFile(uid).delete()
    }

    @Synchronized
    fun quarantine(uid: String) {
        cache.remove(uid)
        val file = keyFile(uid)
        if (!file.exists()) return
        file.copyTo(rejectedFile(uid), overwrite = true)
        file.delete()
    }

    private fun readableRing(uid: String): IdentityKeyring? =
        runCatching { ring(uid) }.getOrElse {
            quarantine(uid)
            null
        }

    private fun load(uid: String): IdentityKeyring {
        val bytes = keyWrapper.unwrap(keyFile(uid).readBytes())
        return IdentityKeyringCodec.decode(bytes) ?: error("identity key file for $uid is present but unreadable")
    }

    private fun generate(epoch: Int): IdentityKey {
        val (privateKey, publicKey) = ConversationCrypto.generateKeyPair()
        return IdentityKey(privateKey, publicKey, epoch)
    }

    private fun persist(uid: String, ring: IdentityKeyring) {
        baseDir.mkdirs()
        val staged = File(baseDir, "identity_v1_$uid.bin.tmp")
        staged.writeBytes(keyWrapper.wrap(IdentityKeyringCodec.encode(ring)))
        Files.move(staged.toPath(), keyFile(uid).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        cache[uid] = ring
    }

    private fun keyFile(uid: String) = File(baseDir, "identity_v1_$uid.bin")

    private fun rejectedFile(uid: String) = File(baseDir, "identity_v1_$uid.rejected.bin")

    private fun behindFile(uid: String) = File(baseDir, "behind_v1_$uid.bin")

    private companion object {
        const val HAS_VAULT: Byte = 1
        const val NO_VAULT: Byte = 0
    }
}
