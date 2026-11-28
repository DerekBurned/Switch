package com.example.messenger.data.crypto

import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Hkdf
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object DeviceCert {

    private const val MAC_ALGORITHM = "HmacSHA256"
    private const val KEY_SIZE = 32
    private const val INFO_PREFIX = "msgr-device-cert"
    private const val REVOKE_INFO_PREFIX = "msgr-revoke"

    fun sign(uid: String, deviceId: String, devicePub: ByteArray, key: IdentityKey): ByteArray =
        mac(key, "$INFO_PREFIX|$uid|${key.epoch}", "$uid|$deviceId|${b64(devicePub)}")

    fun isValid(uid: String, deviceId: String, devicePub: ByteArray, cert: ByteArray, key: IdentityKey): Boolean =
        MessageDigest.isEqual(sign(uid, deviceId, devicePub, key), cert)

    fun revokeProof(uid: String, deviceId: String, key: IdentityKey): ByteArray =
        mac(key, "$REVOKE_INFO_PREFIX|$uid|${key.epoch}", "revoke|$uid|$deviceId")

    fun isValidRevokeProof(uid: String, deviceId: String, proof: ByteArray, key: IdentityKey): Boolean =
        MessageDigest.isEqual(revokeProof(uid, deviceId, key), proof)

    private fun mac(key: IdentityKey, info: String, message: String): ByteArray {
        val macKey = Hkdf.computeHkdf("HMACSHA256", key.privateKey, ByteArray(0), info.toByteArray(), KEY_SIZE)
        val mac = Mac.getInstance(MAC_ALGORITHM)
        mac.init(SecretKeySpec(macKey, MAC_ALGORITHM))
        return mac.doFinal(message.toByteArray())
    }
}
