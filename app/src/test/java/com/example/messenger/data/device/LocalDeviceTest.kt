package com.example.messenger.data.device

import assertk.assertThat
import assertk.assertions.hasLength
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LocalDeviceTest {

    @TempDir
    lateinit var dir: File

    private fun device(baseDir: File = dir) = LocalDevice(baseDir, name = "Pixel 8", appVersion = "1.0")

    @Test
    fun `the device id survives a restart`() {
        val first = device().id

        assertThat(device().id).isEqualTo(first)
    }

    @Test
    fun `two installs get different ids`() {
        val other = File(dir, "other")

        assertThat(device().id).isNotEqualTo(device(other).id)
    }

    @Test
    fun `an unreadable id file is replaced with a fresh id`() {
        File(dir, "device_id").writeText("not an id")

        val id = device().id

        assertThat(id).hasLength(36)
        assertThat(File(dir, "device_id").readText()).isEqualTo(id)
    }

    @Test
    fun `rotating gives a new id that survives a restart`() {
        val device = device()
        val first = device.id

        val rotated = device.rotate()

        assertThat(rotated).isNotEqualTo(first)
        assertThat(device.id).isEqualTo(rotated)
        assertThat(device().id).isEqualTo(rotated)
    }

    @Test
    fun `the model is shown after the brand`() {
        assertThat(LocalDevice.displayName("samsung", "SM-S911B")).isEqualTo("Samsung SM-S911B")
    }

    @Test
    fun `a model that already names the brand is not repeated`() {
        assertThat(LocalDevice.displayName("Google", "Google Pixel 8")).isEqualTo("Google Pixel 8")
    }

    @Test
    fun `a device without names still gets a label`() {
        assertThat(LocalDevice.displayName(" ", "")).isEqualTo("Android device")
    }

    @Test
    fun `a long name is cut to the stored limit`() {
        assertThat(LocalDevice.displayName("Brand", "x".repeat(200))).hasLength(100)
    }
}
