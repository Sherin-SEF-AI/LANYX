package com.lanyx.mapper.ar

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import com.lanyx.mapper.R
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/** Outcome of an [ArSessionController.resume] attempt, surfaced to the UI. */
sealed class ArStatus {
    /** Session created/resumed and ready to render. */
    object Ready : ArStatus()

    /** Play Services for AR install was requested; the Activity will resume again afterwards. */
    object Installing : ArStatus()

    /** Availability still resolving; a retry is scheduled. */
    object Checking : ArStatus()

    data class Error(val messageRes: Int, val fatal: Boolean) : ArStatus()
}

/**
 * Owns the ARCore [Session] lifecycle: availability check (with transient re-poll), the
 * Play-Services-for-AR install flow, session creation + configuration, and resume/pause. All errors
 * are mapped to [ArStatus] for the UI. The renderer reads [session] on the GL thread.
 *
 * Correct order (driven by the Activity): permission gate → [resume] (which ends with
 * `session.resume()`) → `glSurfaceView.onResume()`. On pause: `glSurfaceView.onPause()` → [pause].
 */
class ArSessionController(
    private val onStatus: (ArStatus) -> Unit,
    private val onNewSession: () -> Unit,
) {
    @Volatile
    var session: Session? = null
        private set

    private var userRequestedInstall = true
    private val handler = Handler(Looper.getMainLooper())
    private var retryScheduled = false

    /** @return true if the session is created and resumed (ready to render). */
    fun resume(activity: Activity): Boolean {
        val availability = ArCoreApk.getInstance().checkAvailability(activity)
        if (availability.isTransient) {
            onStatus(ArStatus.Checking)
            if (!retryScheduled) {
                retryScheduled = true
                handler.postDelayed({
                    retryScheduled = false
                    if (!activity.isFinishing) resume(activity)
                }, RETRY_DELAY_MS)
            }
            return false
        }
        if (availability.isUnsupported) {
            onStatus(ArStatus.Error(R.string.ar_not_supported, fatal = true))
            return false
        }

        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(activity, userRequestedInstall)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        userRequestedInstall = false
                        onStatus(ArStatus.Installing)
                        return false
                    }
                    ArCoreApk.InstallStatus.INSTALLED -> Unit // proceed
                }
                val s = Session(activity)
                s.configure(buildConfig(s))
                session = s
                Timber.tag(Tags.AR).i("ARCore session created and configured")
                onNewSession()
            } catch (e: UnavailableUserDeclinedInstallationException) {
                onStatus(ArStatus.Error(R.string.ar_install_failed, false)); return false
            } catch (e: UnavailableArcoreNotInstalledException) {
                onStatus(ArStatus.Error(R.string.ar_not_installed, false)); return false
            } catch (e: UnavailableApkTooOldException) {
                onStatus(ArStatus.Error(R.string.ar_apk_too_old, false)); return false
            } catch (e: UnavailableSdkTooOldException) {
                onStatus(ArStatus.Error(R.string.ar_sdk_too_old, false)); return false
            } catch (e: UnavailableDeviceNotCompatibleException) {
                onStatus(ArStatus.Error(R.string.ar_not_supported, true)); return false
            } catch (e: Exception) {
                Timber.tag(Tags.AR).e(e, "Failed to create ARCore session")
                onStatus(ArStatus.Error(R.string.ar_unknown_error, false)); return false
            }
        }

        return try {
            session!!.resume()
            onStatus(ArStatus.Ready)
            true
        } catch (e: CameraNotAvailableException) {
            Timber.tag(Tags.AR).w(e, "Camera not available on resume")
            onStatus(ArStatus.Error(R.string.ar_camera_unavailable, false))
            try { session?.close() } catch (_: Exception) {}
            session = null
            false
        }
    }

    fun pause() {
        try {
            session?.pause()
            Timber.tag(Tags.AR).i("ARCore session paused")
        } catch (e: Exception) {
            Timber.tag(Tags.AR).w(e, "session.pause failed")
        }
    }

    fun close() {
        try { session?.close() } catch (e: Exception) { Timber.tag(Tags.AR).w(e, "session.close failed") }
        session = null
    }

    private fun buildConfig(session: Session): Config = Config(session).apply {
        focusMode = Config.FocusMode.AUTO
        // BLOCKING: session.update() waits for the next camera frame, pacing the GL render loop.
        updateMode = Config.UpdateMode.BLOCKING
        // Flat-ground assumption — we don't use depth or planes; disabling saves CPU/GPU.
        depthMode = Config.DepthMode.DISABLED
        planeFindingMode = Config.PlaneFindingMode.DISABLED
        lightEstimationMode = Config.LightEstimationMode.DISABLED
    }

    companion object {
        private const val RETRY_DELAY_MS = 200L
    }
}
