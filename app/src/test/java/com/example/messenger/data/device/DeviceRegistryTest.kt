package com.example.messenger.data.device

import android.util.Log
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import com.example.messenger.data.remote.firebase.FirebaseMessagingManager
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

private const val UID = "uid1"
private const val TOKEN = "token-a"

class DeviceRegistryTest {

    @TempDir
    lateinit var dir: File

    private lateinit var localDevice: LocalDevice
    private val deviceRef = mockk<DocumentReference>(relaxed = true)
    private val userRef = mockk<DocumentReference>(relaxed = true)
    private val firestore = mockk<FirebaseFirestore>()
    private val messaging = mockk<FirebaseMessagingManager> {
        coEvery { getFcmToken() } returns Result.success(TOKEN)
    }
    private val written = slot<Map<String, Any>>()

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        localDevice = LocalDevice(dir, name = "Google Pixel 8", appVersion = "0.2.2.0")
        every { firestore.collection("users") } returns mockk { every { document(UID) } returns userRef }
        every { userRef.collection("devices") } returns mockk { every { document(localDevice.id) } returns deviceRef }
        every { deviceRef.set(capture(written), any<SetOptions>()) } returns Tasks.forResult(null)
        every { deviceRef.update(any<Map<String, Any>>()) } returns Tasks.forResult(null)
        every { userRef.update(any<String>(), any()) } returns Tasks.forResult(null)
        deviceExists(false)
        every { deviceRef.get(Source.CACHE) } returns Tasks.forException(IllegalStateException("not cached"))
        legacyToken(null)
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun rowSnapshot(exists: Boolean, status: String?): DocumentSnapshot = mockk {
        every { exists() } returns exists
        every { getString("status") } returns status
    }

    private fun deviceExists(exists: Boolean, status: String? = null) {
        every { deviceRef.get(Source.SERVER) } returns Tasks.forResult(rowSnapshot(exists, status))
    }

    private fun serverUnreachable() {
        every { deviceRef.get(Source.SERVER) } returns Tasks.forException(IllegalStateException("offline"))
    }

    private fun cachedRow(exists: Boolean, status: String? = null) {
        every { deviceRef.get(Source.CACHE) } returns Tasks.forResult(rowSnapshot(exists, status))
    }

    private fun legacyToken(token: String?) {
        val snapshot = mockk<DocumentSnapshot> { every { getString("fcmToken") } returns token }
        every { userRef.get() } returns Tasks.forResult(snapshot)
    }

    private fun registry() = DeviceRegistry(firestore, localDevice, messaging)

    @Test
    fun `a new device row records its token and when it was created`() = runTest {
        val result = registry().register(UID, TOKEN)

        assertThat(result.isSuccess).isTrue()
        assertThat(written.captured["fcmToken"]).isEqualTo(TOKEN)
        assertThat(written.captured["name"]).isEqualTo("Google Pixel 8")
        assertThat(written.captured["platform"]).isEqualTo("android")
        assertThat(written.captured["signedOutAt"]).isEqualTo(FieldValue.delete())
        assertThat(written.captured.keys).contains("createdAt")
    }

    @Test
    fun `an existing device row keeps its creation time`() = runTest {
        deviceExists(true)

        registry().register(UID, TOKEN)

        assertThat(written.captured.keys).doesNotContain("createdAt")
    }

    @Test
    fun `the shared token is still written for functions that only read it`() = runTest {
        registry().register(UID, TOKEN)

        verify { userRef.update("fcmToken", TOKEN) }
    }

    @Test
    fun `registering still counts when only the shared token could be written`() = runTest {
        every { deviceRef.set(any(), any<SetOptions>()) } returns Tasks.forException(IllegalStateException("denied"))

        val result = registry().register(UID, TOKEN)

        assertThat(result.isSuccess).isTrue()
    }

    @Test
    fun `a removed device registers its token nowhere`() = runTest {
        deviceExists(true, status = "revoked")

        val result = registry().register(UID, TOKEN)

        assertThat(result.isFailure).isTrue()
        verify(exactly = 0) { deviceRef.set(any(), any<SetOptions>()) }
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `registering still works when the row can't be read`() = runTest {
        serverUnreachable()

        val result = registry().register(UID, TOKEN)

        assertThat(result.isSuccess).isTrue()
        assertThat(written.captured.keys).contains("createdAt")
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `a device the server says is removed writes nothing even if the cache says active`() = runTest {
        deviceExists(true, status = "revoked")
        cachedRow(true, status = "active")

        val result = registry().register(UID, TOKEN)

        assertThat(result.isFailure).isTrue()
        verify(exactly = 0) { deviceRef.set(any(), any<SetOptions>()) }
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `offline with an active cached row writes the row but not the shared token`() = runTest {
        serverUnreachable()
        cachedRow(true, status = "active")

        val result = registry().register(UID, TOKEN)

        assertThat(result.isSuccess).isTrue()
        assertThat(written.captured["fcmToken"]).isEqualTo(TOKEN)
        assertThat(written.captured.keys).doesNotContain("createdAt")
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `offline with a removed cached row writes nothing`() = runTest {
        serverUnreachable()
        cachedRow(true, status = "revoked")

        val result = registry().register(UID, TOKEN)

        assertThat(result.isFailure).isTrue()
        verify(exactly = 0) { deviceRef.set(any(), any<SetOptions>()) }
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `offline with nothing cached writes the row with its creation time and skips the shared token`() = runTest {
        serverUnreachable()

        val result = registry().register(UID, TOKEN)

        assertThat(result.isSuccess).isTrue()
        assertThat(written.captured.keys).contains("createdAt")
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `offline registering reports the row failure`() = runTest {
        serverUnreachable()
        every { deviceRef.set(any(), any<SetOptions>()) } returns Tasks.forException(IllegalStateException("denied"))

        val result = registry().register(UID, TOKEN)

        assertThat(result.isFailure).isTrue()
        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `registering fails when neither write lands`() = runTest {
        every { deviceRef.set(any(), any<SetOptions>()) } returns Tasks.forException(IllegalStateException("denied"))
        every { userRef.update(any<String>(), any()) } returns Tasks.forException(IllegalStateException("offline"))

        val result = registry().register(UID, TOKEN)

        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `signing out clears this device's row token`() = runTest {
        val update = slot<Map<String, Any>>()
        every { deviceRef.update(capture(update)) } returns Tasks.forResult(null)

        val result = registry().signOut(UID)

        assertThat(result.isSuccess).isTrue()
        assertThat(update.captured["fcmToken"]).isEqualTo(FieldValue.delete())
        assertThat(update.captured.keys).contains("signedOutAt")
    }

    @Test
    fun `signing out clears the shared token when it is this device's`() = runTest {
        legacyToken(TOKEN)

        registry().signOut(UID)

        verify { userRef.update("fcmToken", FieldValue.delete()) }
    }

    @Test
    fun `signing out leaves another device's shared token alone`() = runTest {
        legacyToken("token-other")

        registry().signOut(UID)

        verify(exactly = 0) { userRef.update(any<String>(), any()) }
    }

    @Test
    fun `a failed sign-out is reported instead of thrown`() = runTest {
        every { deviceRef.update(any<Map<String, Any>>()) } returns Tasks.forException(IllegalStateException("gone"))

        val result = registry().signOut(UID)

        assertThat(result.isFailure).isTrue()
    }
}
