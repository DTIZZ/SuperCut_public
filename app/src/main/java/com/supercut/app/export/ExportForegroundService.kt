package com.supercut.app.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.supercut.app.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Foreground service keeping long exports alive under One UI 7+ background limits.
 * Declares `mediaProcessing` foregroundServiceType on API 35+ (API 34+ fallback).
 */
class ExportForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                _cancelRequests.tryEmit(Unit)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_PROGRESS -> {
                val pct = intent.getIntExtra(EXTRA_PROGRESS_PCT, 0).coerceIn(0, 100)
                val notification = buildNotification(pct)
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFICATION_ID, notification)
            }
            else -> {
                val notification = buildNotification(0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.export_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.export_notification_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(progressPct: Int): Notification {
        val cancelIntent = Intent(this, ExportForegroundService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            0,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.export_notification_title))
            .setContentText("$progressPct%")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(100, progressPct, progressPct == 0)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.export_notification_cancel),
                cancelPendingIntent
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "supercut_export"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.supercut.app.export.START"
        private const val ACTION_UPDATE_PROGRESS = "com.supercut.app.export.PROGRESS"
        private const val ACTION_CANCEL = "com.supercut.app.export.CANCEL"
        private const val EXTRA_PROGRESS_PCT = "progress_pct"

        /**
         * One event per tap on the notification's Cancel action. A SharedFlow without replay,
         * so a recreated Activity doesn't see an old cancel and cancel the next export.
         */
        private val _cancelRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val cancelRequests: SharedFlow<Unit> = _cancelRequests.asSharedFlow()

        fun start(context: Context) {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun updateProgress(context: Context, progress: Float) {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ACTION_UPDATE_PROGRESS
                putExtra(EXTRA_PROGRESS_PCT, (progress * 100f).toInt().coerceIn(0, 100))
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ExportForegroundService::class.java))
        }
    }
}
