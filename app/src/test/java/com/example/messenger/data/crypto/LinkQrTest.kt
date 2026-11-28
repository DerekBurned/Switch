package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import org.junit.jupiter.api.Test

private const val DEVICE_ID = "123e4567-e89b-42d3-a456-426614174000"

class LinkQrTest {

    private val request = LinkRequest("uid1", DEVICE_ID, ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val parts = LinkQr.encode(request).split(':')

    private fun withPart(index: Int, value: String) = parts.toMutableList().also { it[index] = value }.joinToString(":")

    @Test
    fun `a request comes back from its text unchanged`() {
        val parsed = LinkQr.parse(LinkQr.encode(request))!!

        assertThat(parsed.uid).isEqualTo("uid1")
        assertThat(parsed.deviceId).isEqualTo(DEVICE_ID)
        assertThat(parsed.devicePub.toList()).isEqualTo(request.devicePub.toList())
        assertThat(parsed.linkSecret.toList()).isEqualTo(request.linkSecret.toList())
    }

    @Test
    fun `the text has the documented layout`() {
        assertThat(LinkQr.encode(request))
            .isEqualTo("msgr-link:1:uid1:$DEVICE_ID:${b64(request.devicePub)}:${b64(request.linkSecret)}")
    }

    @Test
    fun `another prefix or version is refused`() {
        assertThat(LinkQr.parse(withPart(0, "msgr-pair"))).isNull()
        assertThat(LinkQr.parse(withPart(1, "2"))).isNull()
    }

    @Test
    fun `a missing or extra part is refused`() {
        assertThat(LinkQr.parse(parts.dropLast(1).joinToString(":"))).isNull()
        assertThat(LinkQr.parse(LinkQr.encode(request) + ":extra")).isNull()
        assertThat(LinkQr.parse("")).isNull()
    }

    @Test
    fun `an account id that is empty, too long or holds a separator is refused`() {
        assertThat(LinkQr.parse(withPart(2, ""))).isNull()
        assertThat(LinkQr.parse(withPart(2, "a|b"))).isNull()
        assertThat(LinkQr.parse(withPart(2, "a b"))).isNull()
        assertThat(LinkQr.parse(withPart(2, "a".repeat(129)))).isNull()
        assertThat(LinkQr.parse(withPart(2, "a".repeat(128)))).isNotNull()
    }

    @Test
    fun `a device id that is not a lowercase uuid is refused`() {
        assertThat(LinkQr.parse(withPart(3, DEVICE_ID.uppercase()))).isNull()
        assertThat(LinkQr.parse(withPart(3, "device-1"))).isNull()
    }

    @Test
    fun `a key or secret of the wrong size or encoding is refused`() {
        assertThat(LinkQr.parse(withPart(4, b64(ByteArray(31))))).isNull()
        assertThat(LinkQr.parse(withPart(5, b64(ByteArray(33))))).isNull()
        assertThat(LinkQr.parse(withPart(4, "not base64!"))).isNull()
        assertThat(LinkQr.parse(withPart(5, "not base64!"))).isNull()
    }

    @Test
    fun `every link secret is fresh and 32 bytes`() {
        val first = LinkQr.newSecret()
        val second = LinkQr.newSecret()

        assertThat(first.size).isEqualTo(32)
        assertThat(first.contentEquals(second)).isFalse()
    }
}
