package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import java.security.MessageDigest

class SealedKeyring(
    val epoch: Int,
    val version: Int,
    val ephemeralPub: ByteArray,
    val nonce: ByteArray,
    val ciphertext: ByteArray,
    val authEpoch: Int? = null,
)

class OpenedKeyring(val ring: IdentityKeyring, val retireRecoveryCode: Boolean)

object KeyringSealer {

    const val VERSION = 1
    private const val PAYLOAD_VERSION: Byte = 1
    private const val RETIRE_RECOVERY_CODE: Byte = 1
    private const val KEEP_RECOVERY_CODE: Byte = 0
    private const val HEADER_SIZE = 2
    private const val KEY_SIZE = 32
    private const val INFO_PREFIX = "msgr-wrap-v1"
    private const val AUTH_INFO_PREFIX = "msgr-wrap-auth"
    private const val LINK = "link"
    private const val ROTATE = "rotate"

    fun sealForLink(
        uid: String,
        deviceId: String,
        devicePub: ByteArray,
        linkSecret: ByteArray,
        ring: IdentityKeyring,
        retireRecoveryCode: Boolean = false,
    ): SealedKeyring {
        require(linkSecret.size == LinkQr.SECRET_SIZE) { "a link secret is ${LinkQr.SECRET_SIZE} bytes" }
        return seal(LINK, uid, deviceId, devicePub, linkSecret, null, ring, retireRecoveryCode)
    }

    fun openLink(
        uid: String,
        deviceId: String,
        deviceKey: DeviceKey,
        linkSecret: ByteArray,
        sealed: SealedKeyring,
    ): OpenedKeyring? = runCatching {
        require(linkSecret.size == LinkQr.SECRET_SIZE) { "a link secret is ${LinkQr.SECRET_SIZE} bytes" }
        if (sealed.authEpoch != null) null else open(LINK, uid, deviceId, deviceKey, linkSecret, sealed)
    }.getOrNull()

    fun sealForRotation(
        uid: String,
        deviceId: String,
        devicePub: ByteArray,
        authKey: IdentityKey,
        ring: IdentityKeyring,
        retireRecoveryCode: Boolean = false,
    ): SealedKeyring {
        require(ring.newest.epoch == authKey.epoch + 1) { "a rotation moves the keyring exactly one epoch forward" }
        return seal(ROTATE, uid, deviceId, devicePub, authSecret(uid, authKey), authKey.epoch, ring, retireRecoveryCode)
    }

    fun openRotation(
        uid: String,
        deviceId: String,
        deviceKey: DeviceKey,
        authKey: IdentityKey,
        sealed: SealedKeyring,
    ): OpenedKeyring? = runCatching {
        if (sealed.authEpoch != authKey.epoch || sealed.epoch != authKey.epoch + 1) {
            null
        } else {
            open(ROTATE, uid, deviceId, deviceKey, authSecret(uid, authKey), sealed)
        }
    }.getOrNull()

    private fun seal(
        kind: String,
        uid: String,
        deviceId: String,
        devicePub: ByteArray,
        secret: ByteArray,
        authEpoch: Int?,
        ring: IdentityKeyring,
        retireRecoveryCode: Boolean,
    ): SealedKeyring {
        val epoch = ring.newest.epoch
        val (ephemeralPrivate, ephemeralPub) = ConversationCrypto.generateKeyPair()
        val shared = X25519.computeSharedSecret(ephemeralPrivate, devicePub)
        val flag = if (retireRecoveryCode) RETIRE_RECOVERY_CODE else KEEP_RECOVERY_CODE
        val payload = byteArrayOf(PAYLOAD_VERSION, flag) + IdentityKeyringCodec.encode(ring)
        val blob = ConversationCrypto.encrypt(
            wrapKey(kind, shared, secret, uid, deviceId, epoch),
            payload,
            aad(uid, deviceId, epoch, VERSION, ephemeralPub, devicePub, authEpoch),
        )
        return SealedKeyring(epoch, VERSION, ephemeralPub, blob.nonce, blob.ciphertext, authEpoch)
    }

    private fun open(
        kind: String,
        uid: String,
        deviceId: String,
        deviceKey: DeviceKey,
        secret: ByteArray,
        sealed: SealedKeyring,
    ): OpenedKeyring? {
        val shared = X25519.computeSharedSecret(deviceKey.privateKey, sealed.ephemeralPub)
        val payload = ConversationCrypto.decrypt(
            wrapKey(kind, shared, secret, uid, deviceId, sealed.epoch),
            sealed.nonce,
            sealed.ciphertext,
            aad(uid, deviceId, sealed.epoch, sealed.version, sealed.ephemeralPub, deviceKey.publicKey, sealed.authEpoch),
        )
        return decodePayload(payload, sealed.epoch)
    }

    private fun decodePayload(payload: ByteArray, epoch: Int): OpenedKeyring? {
        if (payload.size <= HEADER_SIZE || payload[0] != PAYLOAD_VERSION) return null
        val retire = when (payload[1]) {
            RETIRE_RECOVERY_CODE -> true
            KEEP_RECOVERY_CODE -> false
            else -> return null
        }
        val ring = IdentityKeyringCodec.decode(payload.copyOfRange(HEADER_SIZE, payload.size)) ?: return null
        return if (ring.newest.epoch == epoch) OpenedKeyring(ring, retire) else null
    }

    private fun wrapKey(kind: String, shared: ByteArray, secret: ByteArray, uid: String, deviceId: String, epoch: Int): ByteArray {
        val salt = MessageDigest.getInstance("SHA-256").digest("$uid|$deviceId".toByteArray())
        return Hkdf.computeHkdf("HMACSHA256", shared + secret, salt, "$INFO_PREFIX|$kind|$epoch".toByteArray(), KEY_SIZE)
    }

    private fun authSecret(uid: String, authKey: IdentityKey): ByteArray =
        Hkdf.computeHkdf("HMACSHA256", authKey.privateKey, ByteArray(0), "$AUTH_INFO_PREFIX|$uid|${authKey.epoch}".toByteArray(), KEY_SIZE)

    private fun aad(
        uid: String,
        deviceId: String,
        epoch: Int,
        version: Int,
        ephemeralPub: ByteArray,
        devicePub: ByteArray,
        authEpoch: Int?,
    ): ByteArray {
        val base = "$uid|$deviceId|$epoch|$version|${b64(ephemeralPub)}|${b64(devicePub)}"
        return (if (authEpoch == null) base else "$base|$authEpoch").toByteArray()
    }
}
