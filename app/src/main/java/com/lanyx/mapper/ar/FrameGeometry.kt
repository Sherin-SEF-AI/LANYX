package com.lanyx.mapper.ar

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.view.Surface
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/** Device-orientation helpers needed to build the sensor→display-up rotation. */
object FrameGeometry {

    /** SENSOR_ORIENTATION of the first back-facing camera (degrees CW), defaulting to 90. */
    fun backCameraSensorOrientation(context: Context): Int {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val ch = cm.getCameraCharacteristics(id)
                if (ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    return ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                }
            }
            90
        } catch (e: Exception) {
            Timber.tag(Tags.AR).w(e, "Could not read sensor orientation; defaulting to 90")
            90
        }
    }

    /** Current display rotation as a Surface.ROTATION_* constant (handles API 24..30+). */
    @Suppress("DEPRECATION")
    fun currentDisplayRotation(context: Context): Int {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display
        } else {
            (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
        }
        return display?.rotation ?: Surface.ROTATION_0
    }

    /** Surface.ROTATION_* → degrees. */
    fun rotationToDegrees(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_0 -> 0
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
}
