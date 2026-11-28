package com.example.messenger.data.crypto

import com.example.messenger.data.device.LocalDevice
import java.security.SecureRandom

class LinkRequest(
    val uid: String,
    val deviceId: String,
    val devicePub: ByteArray,
    val linkSecret: ByteArray,
)

object LinkQr {

    const val SECRET_SIZE = 32
    private const val PREFIX = "msgr-link"
    private const val VERSION = "1"
    private const val PARTS = 6
    private const val KEY_SIZE = 32
    private val UID_PATTERN = Regex("[^:|\\s]{1,128}")

    fun newSecret(): ByteArray = ByteArray(SECRET_SIZE).also { SecureRandom().nextBytes(it) }

    fun encode(request: LinkRequest): String =
        "$PREFIX:$VERSION:${request.uid}:${request.deviceId}:${b64(request.devicePub)}:${b64(request.linkSecret)}"

    fun parse(text: String): LinkRequest? {
        val parts = text.split(':')
        if (parts.size != PARTS || parts[0] != PREFIX || parts[1] != VERSION) return null
        val uid = parts[2].takeIf { UID_PATTERN.matches(it) } ?: return null
        val deviceId = parts[3].takeIf { LocalDevice.ID_PATTERN.matches(it) } ?: return null
        val devicePub = decode(parts[4], KEY_SIZE) ?: return null
        val linkSecret = decode(parts[5], SECRET_SIZE) ?: return null
        return LinkRequest(uid, deviceId, devicePub, linkSecret)
    }

    private fun decode(value: String, size: Int): ByteArray? =
        runCatching { unb64(value) }.getOrNull()?.takeIf { it.size == size }
}
