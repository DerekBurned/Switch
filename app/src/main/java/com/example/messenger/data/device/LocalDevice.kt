package com.example.messenger.data.device

import java.io.File
import java.util.UUID

class LocalDevice(
    private val baseDir: File,
    val name: String,
    val appVersion: String,
) {

    @Volatile
    private var cachedId: String? = null

    val id: String
        get() = cachedId ?: synchronized(this) { cachedId ?: loadOrCreate().also { cachedId = it } }

    fun rotate(): String = synchronized(this) { writeFresh().also { cachedId = it } }

    private fun loadOrCreate(): String {
        val stored = runCatching { File(baseDir, FILE_NAME).readText().trim() }.getOrNull()
        if (stored != null && ID_PATTERN.matches(stored)) return stored
        return writeFresh()
    }

    private fun writeFresh(): String {
        val fresh = UUID.randomUUID().toString()
        baseDir.mkdirs()
        File(baseDir, FILE_NAME).writeText(fresh)
        return fresh
    }

    companion object {
        const val PLATFORM = "android"
        private const val FILE_NAME = "device_id"
        private const val MAX_NAME_LENGTH = 100
        val ID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun displayName(manufacturer: String, model: String): String {
            val brand = manufacturer.trim().replaceFirstChar { it.uppercaseChar() }
            val device = model.trim()
            val name = when {
                device.isEmpty() -> brand
                brand.isEmpty() || device.startsWith(brand, ignoreCase = true) -> device
                else -> "$brand $device"
            }
            return name.ifEmpty { "Android device" }.take(MAX_NAME_LENGTH)
        }
    }
}
