package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.AccountSigner
import com.example.messenger.data.crypto.model.IdentityKey
import java.nio.ByteBuffer
import java.security.MessageDigest

class IdentityKeyring(keys: List<IdentityKey>, val signer: AccountSigner? = null) {

    val keys: List<IdentityKey> = keys.sortedBy { it.epoch }

    init {
        require(this.keys.isNotEmpty()) { "a keyring holds at least one key" }
        require(this.keys.distinctBy { it.epoch }.size == this.keys.size) { "a keyring holds one key per epoch" }
    }

    val newest: IdentityKey get() = keys.last()

    fun keyFor(epoch: Int): IdentityKey? = keys.firstOrNull { it.epoch == epoch }

    fun with(key: IdentityKey): IdentityKeyring =
        IdentityKeyring(keys.filter { it.epoch != key.epoch } + key, signer)

    fun without(epoch: Int): IdentityKeyring? =
        keys.filter { it.epoch != epoch }.takeIf { it.isNotEmpty() }?.let { IdentityKeyring(it, signer) }

    fun newestOnly(count: Int): IdentityKeyring = IdentityKeyring(keys.takeLast(count), signer)

    fun digest(): String {
        val sha = MessageDigest.getInstance("SHA-256")
        keys.forEach { key ->
            sha.update(ByteBuffer.allocate(4).putInt(key.epoch).array())
            sha.update(key.publicKey)
        }
        signer?.let { signer ->
            sha.update(ByteBuffer.allocate(9).putInt(signer.generation).putInt(signer.fromEpoch).put(if (signer.pending) 1 else 0).array())
            sha.update(signer.publicKey)
        }
        return b64(sha.digest())
    }

    companion object {

        fun of(key: IdentityKey): IdentityKeyring = IdentityKeyring(listOf(key))

        fun merge(local: IdentityKeyring?, incoming: IdentityKeyring, published: Map<Int, String>): IdentityKeyring? {
            val newestPublished = published.keys.maxOrNull() ?: Int.MAX_VALUE
            val epochs = (local?.keys.orEmpty() + incoming.keys).map { it.epoch }
                .filter { it <= newestPublished }
                .toSortedSet()
            if (epochs.isEmpty()) return null
            val merged = epochs.map { epoch ->
                val mine = local?.keyFor(epoch)
                val theirs = incoming.keyFor(epoch)
                val server = published[epoch]
                when {
                    server == null -> mine ?: theirs
                    theirs != null && b64(theirs.publicKey) == server -> theirs
                    mine != null && b64(mine.publicKey) == server -> if (theirs != null) return null else mine
                    else -> mine ?: theirs
                }
            }
            val signer = listOfNotNull(local?.signer, incoming.signer).maxByOrNull { it.generation }
            return IdentityKeyring(merged.filterNotNull(), signer)
        }
    }
}
