package com.example.messenger.data.crypto

import java.security.MessageDigest
import java.security.SecureRandom

class RecoveryCode private constructor(private val secret: ByteArray) {

    val bytes: ByteArray get() = secret.copyOf()

    val formatted: String get() = encodeWithCheck(secret).chunked(GROUP).joinToString("-")

    override fun equals(other: Any?): Boolean = other is RecoveryCode && other.secret.contentEquals(secret)

    override fun hashCode(): Int = secret.contentHashCode()

    override fun toString(): String = "RecoveryCode(****)"

    companion object {

        const val SECRET_SIZE = 16
        const val LENGTH = 28
        private const val BODY_LENGTH = 26
        private const val GROUP = 4
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun generate(random: SecureRandom = SecureRandom()): RecoveryCode =
            RecoveryCode(ByteArray(SECRET_SIZE).also { random.nextBytes(it) })

        fun fromBytes(bytes: ByteArray): RecoveryCode? =
            if (bytes.size == SECRET_SIZE) RecoveryCode(bytes.copyOf()) else null

        fun parse(input: String): RecoveryCode? {
            val normalized = normalize(input) ?: return null
            if (normalized.length != LENGTH) return null
            val body = normalized.substring(0, BODY_LENGTH)
            val secret = decodeBase32(body) ?: return null
            if (checkSymbols(secret) != normalized.substring(BODY_LENGTH)) return null
            return RecoveryCode(secret)
        }

        private fun normalize(input: String): String? {
            val out = StringBuilder(LENGTH)
            for (raw in input) {
                if (raw.isWhitespace() || raw == '-') continue
                val c = when (val upper = raw.uppercaseChar()) {
                    'I', 'L' -> '1'
                    'O' -> '0'
                    else -> upper
                }
                if (c !in ALPHABET) return null
                out.append(c)
            }
            return out.toString()
        }

        private fun encodeWithCheck(secret: ByteArray): String = encodeBase32(secret) + checkSymbols(secret)

        private fun checkSymbols(secret: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(secret)
            val value = ((digest[0].toInt() and 0xFF) shl 2) or ((digest[1].toInt() and 0xFF) ushr 6)
            return "${ALPHABET[value ushr 5]}${ALPHABET[value and 31]}"
        }

        private fun encodeBase32(bytes: ByteArray): String {
            val out = StringBuilder(BODY_LENGTH)
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bits += 8
                while (bits >= 5) {
                    out.append(ALPHABET[(buffer ushr (bits - 5)) and 31])
                    bits -= 5
                }
                buffer = buffer and ((1 shl bits) - 1)
            }
            if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
            return out.toString()
        }

        private fun decodeBase32(chars: String): ByteArray? {
            val out = ByteArray(SECRET_SIZE)
            var buffer = 0
            var bits = 0
            var index = 0
            for (c in chars) {
                buffer = (buffer shl 5) or ALPHABET.indexOf(c)
                bits += 5
                if (bits >= 8) {
                    if (index == SECRET_SIZE) return null
                    out[index++] = (buffer ushr (bits - 8)).toByte()
                    bits -= 8
                    buffer = buffer and ((1 shl bits) - 1)
                }
            }
            if (index != SECRET_SIZE || buffer != 0) return null
            return out
        }
    }
}
