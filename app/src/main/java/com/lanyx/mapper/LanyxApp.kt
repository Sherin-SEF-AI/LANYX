package com.lanyx.mapper

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.lanyx.mapper.service.CaptureService
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/** Application entry point. Plants the Timber debug tree and logs fatal crashes with our tag. */
class LanyxApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        createCaptureChannel()
        // Capture otherwise-uncaught crashes in logcat (with our tag) before the default handler
        // tears the process down. We do NOT swallow them — the app still crashes as expected.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Timber.tag(Tags.APP).e(throwable, "Uncaught exception on thread ${thread.name}")
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun createCaptureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CaptureService.CHANNEL_ID, "Mapping session", NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Ongoing notification while LANYX is mapping" }
        mgr.createNotificationChannel(channel)
    }
}
