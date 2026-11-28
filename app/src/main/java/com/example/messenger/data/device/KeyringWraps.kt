package com.example.messenger.data.device

import com.example.messenger.data.crypto.SealedKeyring
import com.example.messenger.data.crypto.b64
import com.example.messenger.data.crypto.unb64
import com.google.firebase.firestore.DocumentSnapshot

object KeyringWraps {

    private const val EPOCH = "epoch"
    private const val VERSION = "v"
    private const val EPHEMERAL_PUB = "eph"
    private const val NONCE = "nonce"
    private const val CIPHERTEXT = "ct"
    private const val AUTH_EPOCH = "authEpoch"

    fun fromDoc(doc: DocumentSnapshot): SealedKeyring? {
        val epoch = doc.getLong(EPOCH)?.toInt() ?: return null
        val version = doc.getLong(VERSION)?.toInt() ?: return null
        val ephemeralPub = doc.getString(EPHEMERAL_PUB) ?: return null
        val nonce = doc.getString(NONCE) ?: return null
        val ciphertext = doc.getString(CIPHERTEXT) ?: return null
        val authEpoch = doc.getLong(AUTH_EPOCH)?.toInt()
        return runCatching {
            SealedKeyring(epoch, version, unb64(ephemeralPub), unb64(nonce), unb64(ciphertext), authEpoch)
        }.getOrNull()
    }

    fun fields(sealed: SealedKeyring): Map<String, Any> = buildMap {
        put(EPOCH, sealed.epoch)
        put(VERSION, sealed.version)
        put(EPHEMERAL_PUB, b64(sealed.ephemeralPub))
        put(NONCE, b64(sealed.nonce))
        put(CIPHERTEXT, b64(sealed.ciphertext))
        sealed.authEpoch?.let { put(AUTH_EPOCH, it) }
        put(DeviceRow.CREATED_AT, System.currentTimeMillis())
    }
}
