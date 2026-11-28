package com.example.messenger.presentation.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ChatNotifierTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Before
    fun setUp() {
        manager.createNotificationChannel(
            NotificationChannel(
                NotificationChannels.CHAT_MESSAGES,
                "Messages",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }

    private fun posted(): Notification = shadowOf(manager).allNotifications.single()

    @Test
    fun `the fallback notification text has markup stripped and spoilers covered`() {
        ChatNotifier.notifyFallback(context, "Alice", "code ||123456|| now")

        val text = posted().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertThat(text).isEqualTo("code ***** now")
        assertThat(text).doesNotContain("123456")
        assertThat(text).doesNotContain("||")
    }

    @Test
    fun `the fallback big text body has markup stripped and spoilers covered`() {
        ChatNotifier.notifyFallback(context, "Alice", "code ||123456|| now **bold**")

        val bigText = posted().extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertThat(bigText).isEqualTo("code ***** now bold")
        assertThat(bigText).doesNotContain("123456")
        assertThat(bigText).doesNotContain("||")
        assertThat(bigText).doesNotContain("**bold**")
    }

    @Test
    fun `the fallback title is left as sent`() {
        ChatNotifier.notifyFallback(context, "Alice", "hi ||x||")

        val title = posted().extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertThat(title).isEqualTo("Alice")
    }
}
