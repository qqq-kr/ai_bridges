package app.geminibridge.util

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.geminibridge.MainActivity
import app.geminibridge.R
import app.geminibridge.log.EventLog

object Notifier {
    const val CHANNEL_SERVICE = "bridge_service"
    const val CHANNEL_ALERTS = "bridge_alerts"
    const val CHANNEL_STATUS = "glasses_status"
    const val SERVICE_NOTIFICATION_ID = 1001
    private const val STATUS_NOTIFICATION_ID = 3001
    private const val ALERT_NOTIFICATION_ID = 2001

    fun ensureChannels(ctx: Context) {
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            "안경 연결 유지",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "안경 BLE 연결 상태를 표시합니다."
            setShowBadge(false)
        }
        val alertChannel = NotificationChannel(
            CHANNEL_ALERTS,
            "동작 안내",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "잠금 해제, 접근성, 사진 전송 오류 안내"
        }
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS,
            "안경 연결 상태",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "안경 연결 끊김 등 — 소리·진동 없이 표시"
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(statusChannel)
        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(alertChannel)
    }

    fun buildServiceNotification(ctx: Context, statusText: String): Notification {
        ensureChannels(ctx)
        val openIntent = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(ctx, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .build()
    }

    fun updateServiceNotification(ctx: Context, statusText: String) {
        if (!canPostNotifications(ctx)) return
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(ctx, statusText))
    }

    fun notifyAlert(ctx: Context, message: String) {
        EventLog.add("alert", message)
        if (!canPostNotifications(ctx)) return
        ensureChannels(ctx)
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        val openIntent = PendingIntent.getActivity(
            ctx,
            1,
            Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        manager.notify(ALERT_NOTIFICATION_ID, notification)
    }

    /** 소리·진동 없는 알림(끊김 안내, 안경으로 말할 수 없을 때의 대신 안내). */
    fun notifySilent(ctx: Context, message: String) {
        EventLog.add("status", "알림(무음): $message")
        if (!canPostNotifications(ctx)) return
        ensureChannels(ctx)
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        val openIntent = PendingIntent.getActivity(
            ctx,
            2,
            Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(message)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        manager.notify(STATUS_NOTIFICATION_ID, notification)
    }

    fun canPostNotifications(ctx: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }
}
