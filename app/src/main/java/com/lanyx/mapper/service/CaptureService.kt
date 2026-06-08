package com.lanyx.mapper.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lanyx.mapper.R
import com.lanyx.mapper.ui.MainActivity
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/**
 * Foreground service for an active (screen-on) mapping session: keeps the process high-priority and
 * shows an ongoing notification with a live cell count + a Stop action. It does NOT run capture
 * itself (ARCore is bound to the Activity GLSurfaceView) and cannot enable screen-off capture —
 * camera/location FGS can't be started from the background. Type is LOCATION when location permission
 * is held, else SPECIAL_USE (the service doesn't own the camera, so no camera type).
 *
 * Started/updated from the resumed Activity via [start]/[update]; stopped via [stop] or the Stop action
 * (which broadcasts [ACTION_BROADCAST_STOP] so the Activity pauses mapping).
 */
class CaptureService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                sendBroadcast(Intent(ACTION_BROADCAST_STOP).setPackage(packageName))
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val cells = intent?.getIntExtra(EXTRA_CELLS, 0) ?: 0
                val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) ?: false
                val type = if (hasLocationPermission()) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                try {
                    ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(cells, paused), type)
                } catch (e: Exception) {
                    Timber.tag(Tags.APP).e(e, "startForeground failed")
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun buildNotification(cells: Int, paused: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (paused) "Paused" else "Mapping — $cells cells"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("LANYX")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "lanyx_capture"
        const val ACTION_STOP = "com.lanyx.mapper.action.STOP_CAPTURE"
        const val ACTION_BROADCAST_STOP = "com.lanyx.mapper.STOP_MAPPING"
        private const val EXTRA_CELLS = "cells"
        private const val EXTRA_PAUSED = "paused"
        private const val NOTIF_ID = 0x1A47

        /** Start or refresh the foreground notification. Call only while the Activity is resumed. */
        fun start(context: Context, cells: Int, paused: Boolean) {
            val i = Intent(context, CaptureService::class.java)
                .putExtra(EXTRA_CELLS, cells)
                .putExtra(EXTRA_PAUSED, paused)
            ContextCompat.startForegroundService(context, i)
        }

        fun update(context: Context, cells: Int, paused: Boolean) = start(context, cells, paused)

        fun stop(context: Context) {
            context.startService(
                Intent(context, CaptureService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
