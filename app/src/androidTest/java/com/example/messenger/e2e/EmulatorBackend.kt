package com.example.messenger.e2e

import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object EmulatorBackend {

    private const val POLL_MS = 200L
    private const val CODE_TIMEOUT_MS = 20_000L
    private const val FIXTURE_FIELD = "json"

    private val codesUrl = "http://${FirebaseEmulators.HOST}:${FirebaseEmulators.AUTH_PORT}" +
        "/emulator/v1/projects/${FirebaseEmulators.PROJECT_ID}/verificationCodes"

    private val fixtureUrl = "http://${FirebaseEmulators.HOST}:${FirebaseEmulators.FIRESTORE_PORT}" +
        "/v1/projects/${FirebaseEmulators.PROJECT_ID}/databases/(default)/documents/e2eFixtures/partner"

    fun codesFor(phone: String): List<String> {
        val codes = JSONObject(get(codesUrl)).optJSONArray("verificationCodes") ?: return emptyList()
        return (0 until codes.length())
            .map(codes::getJSONObject)
            .filter { it.getString("phoneNumber") == phone }
            .map { it.getString("code") }
    }

    fun newCodeFor(phone: String, alreadySent: Int): String {
        val deadline = SystemClock.elapsedRealtime() + CODE_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val codes = codesFor(phone)
            if (codes.size > alreadySent) return codes.last()
            SystemClock.sleep(POLL_MS)
        }
        error("The Auth emulator sent no new code to $phone within ${CODE_TIMEOUT_MS / 1000}s")
    }

    fun saveFixture(json: String) {
        val body = JSONObject().put(
            "fields",
            JSONObject().put(FIXTURE_FIELD, JSONObject().put("stringValue", json)),
        )
        val connection = URL(fixtureUrl).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Saving the fixture failed with ${connection.responseCode}"
            }
        } finally {
            connection.disconnect()
        }
    }

    fun loadFixture(): String {
        val connection = URL(fixtureUrl).openConnection() as HttpURLConnection
        return try {
            connection.setRequestProperty("Authorization", "Bearer owner")
            val document = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(document).getJSONObject("fields").getJSONObject(FIXTURE_FIELD).getString("stringValue")
        } finally {
            connection.disconnect()
        }
    }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
