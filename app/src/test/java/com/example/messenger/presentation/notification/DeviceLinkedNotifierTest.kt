package com.example.messenger.presentation.notification

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private const val OWN_ID = "123e4567-e89b-42d3-a456-426614174000"

@RunWith(RobolectricTestRunner::class)
class DeviceLinkedNotifierTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `another device's link is announced by its name`() {
        val name = DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceId" to "other", "deviceName" to " Pixel 9 "), OWN_ID, "A new device")

        assertEquals("Pixel 9", name)
    }

    @Test
    fun `a link without a name is announced as a new device`() {
        assertEquals("A new device", DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceId" to "other", "deviceName" to ""), OWN_ID, "A new device"))
        assertEquals("A new device", DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceId" to "other"), OWN_ID, "A new device"))
    }

    @Test
    fun `this device's own link and a push without a device are not announced`() {
        assertNull(DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceId" to OWN_ID, "deviceName" to "Pixel 8"), OWN_ID, "A new device"))
        assertNull(DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceName" to "Pixel 9"), OWN_ID, "A new device"))
        assertNull(DeviceLinkedNotifier.deviceNameFrom(mapOf("deviceId" to " ", "deviceName" to "Pixel 9"), OWN_ID, "A new device"))
    }

    @Test
    fun `the announcement goes to the account security channel with the device's name`() {
        DeviceLinkedNotifier.notify(context, "Pixel 9")

        val manager = context.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals(NotificationChannels.ACCOUNT_SECURITY, posted.channelId)
        assertEquals("New device linked", posted.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals(
            "Pixel 9 can now read your messages. If you didn't link it, check Settings, Security.",
            posted.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString(),
        )
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(NotificationChannels.ACCOUNT_SECURITY).importance)
    }
}
