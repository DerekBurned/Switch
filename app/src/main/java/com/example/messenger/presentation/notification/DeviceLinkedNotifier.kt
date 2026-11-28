package com.example.messenger.presentation.notification

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.example.messenger.R
import com.example.messenger.presentation.MainActivity

object DeviceLinkedNotifier {

    fun deviceNameFrom(data: Map<String, String>, ownDeviceId: String, fallback: String): String? {
        val deviceId = data[DEVICE_ID]?.takeIf { it.isNotBlank() } ?: return null
        if (deviceId == ownDeviceId) return null
        return data[DEVICE_NAME]?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
    }

    fun notify(context: Context, deviceName: String) {
        val nm = context.getSystemService<NotificationManager>() ?: return
        NotificationChannels.ensureCreated(context)
        val body = context.getString(R.string.link_notification_body, deviceName)
        val open = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, NotificationChannels.ACCOUNT_SECURITY)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(ContextCompat.getColor(context, R.color.notification_accent))
            .setContentTitle(context.getString(R.string.link_notification_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(System.currentTimeMillis().toInt(), notification)
    }

    private const val DEVICE_ID = "deviceId"
    private const val DEVICE_NAME = "deviceName"
    private const val REQUEST_CODE = 7301
}
