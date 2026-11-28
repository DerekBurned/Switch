package com.example.messenger.presentation.screens.link

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.example.messenger.data.crypto.LinkQr
import com.example.messenger.data.crypto.LinkRequest
import org.junit.jupiter.api.Test

class QrCodesTest {

    private fun luminanceOf(text: String, scale: Int, padding: Int): Triple<ByteArray, Int, Int> {
        val matrix = QrCodes.encode(text)
        val width = matrix.width * scale + padding
        val height = matrix.height * scale
        val bytes = ByteArray(width * height) { 0xFF.toByte() }
        for (y in 0 until height) {
            for (x in 0 until matrix.width * scale) {
                if (matrix.get(x / scale, y / scale)) bytes[y * width + x] = 0
            }
        }
        return Triple(bytes, width, height)
    }

    @Test
    fun `a link code drawn as a QR reads back unchanged`() {
        val text = LinkQr.encode(LinkRequest("uid1", "123e4567-e89b-42d3-a456-426614174000", ByteArray(32) { 1 }, LinkQr.newSecret()))
        val (bytes, width, height) = luminanceOf(text, scale = 4, padding = 0)

        assertThat(QrCodes.decode(bytes, rowStride = width, width = width, height = height)).isEqualTo(text)
    }

    @Test
    fun `a frame whose rows are padded past its width still reads`() {
        val text = "msgr-link:1:uid1"
        val (bytes, stride, height) = luminanceOf(text, scale = 4, padding = 16)

        assertThat(QrCodes.decode(bytes, rowStride = stride, width = stride - 16, height = height)).isEqualTo(text)
    }

    @Test
    fun `a frame without a code reads as nothing`() {
        assertThat(QrCodes.decode(ByteArray(64 * 64) { 0x7F }, rowStride = 64, width = 64, height = 64)).isNull()
    }

    @Test
    fun `a malformed frame reads as nothing instead of throwing`() {
        val (bytes, width, height) = luminanceOf("msgr-link:1:uid1", scale = 4, padding = 0)

        assertThat(QrCodes.decode(bytes, rowStride = width - 1, width = width, height = height)).isNull()
        assertThat(QrCodes.decode(bytes.copyOf(bytes.size - 1), rowStride = width, width = width, height = height)).isNull()
        assertThat(QrCodes.decode(bytes, rowStride = width, width = 0, height = height)).isNull()
        assertThat(QrCodes.decode(ByteArray(0), rowStride = 0, width = 0, height = 0)).isNull()
    }

    @Test
    fun `a frame whose last row is not padded still reads`() {
        val text = "msgr-link:1:uid1"
        val (bytes, stride, height) = luminanceOf(text, scale = 4, padding = 16)

        assertThat(QrCodes.decode(bytes.copyOf(bytes.size - 16), rowStride = stride, width = stride - 16, height = height)).isEqualTo(text)
    }

    @Test
    fun `the drawn code keeps a quiet zone around it`() {
        val matrix = QrCodes.encode("msgr-link:1:uid1")

        assertThat((0 until matrix.width).count { matrix.get(it, 0) || matrix.get(it, 1) }).isEqualTo(0)
    }
}
