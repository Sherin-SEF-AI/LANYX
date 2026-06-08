package com.lanyx.mapper.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** Runtime-permission bookkeeping. The Activity owns the result launcher; this holds the policy. */
object PermissionsHelper {

    /** CAMERA is mandatory (ARCore). Location is for loose georeferencing. */
    val REQUIRED = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    fun hasCamera(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun hasAllRequired(context: Context): Boolean =
        REQUIRED.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun missing(context: Context): Array<String> =
        REQUIRED.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

    fun shouldShowRationale(activity: Activity): Boolean =
        REQUIRED.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
}
