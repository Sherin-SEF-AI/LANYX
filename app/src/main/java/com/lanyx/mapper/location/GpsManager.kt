package com.lanyx.mapper.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/**
 * Thin wrapper over [FusedLocationProviderClient] for loose georeferencing only. The first
 * good-accuracy fix is captured as [anchorFix] (the map's geo-anchor); the live map itself stays in
 * ARCore local metres and is never reprojected. Degrades gracefully when no fix is available.
 *
 * Uses the current API: `LocationRequest.Builder` + `com.google.android.gms.location.Priority`.
 */
class GpsManager(private val context: Context) {

    private val client: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    @Volatile var lastFix: GpsFix? = null; private set
    @Volatile var anchorFix: GpsFix? = null; private set

    private var requesting = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            onLocation(loc)
        }
    }

    private fun onLocation(loc: Location) {
        val fix = GpsFix(
            latitude = loc.latitude,
            longitude = loc.longitude,
            altitude = if (loc.hasAltitude()) loc.altitude else Double.NaN,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else Float.NaN,
            speedMps = if (loc.hasSpeed()) loc.speed else Float.NaN,
            timestampMs = loc.time,
        )
        lastFix = fix
        if (anchorFix == null && fix.hasGoodAccuracy) {
            anchorFix = fix
            Timber.tag(Tags.GPS).i(
                "Geo-anchor captured: %.6f, %.6f (±%.1fm)", fix.latitude, fix.longitude, fix.accuracyM,
            )
        }
    }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        if (requesting) return
        if (!hasLocationPermission()) {
            Timber.tag(Tags.GPS).w("Location permission not granted; GPS disabled")
            return
        }
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MS)
            .setMinUpdateDistanceMeters(0f)
            .build()
        try {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            requesting = true
            // Seed with last known location, if any.
            client.lastLocation.addOnSuccessListener { loc -> if (loc != null) onLocation(loc) }
            Timber.tag(Tags.GPS).i("Location updates started")
        } catch (e: SecurityException) {
            Timber.tag(Tags.GPS).e(e, "Location permission revoked at runtime")
        }
    }

    fun stop() {
        if (!requesting) return
        client.removeLocationUpdates(callback)
        requesting = false
        Timber.tag(Tags.GPS).i("Location updates stopped")
    }

    companion object {
        private const val UPDATE_INTERVAL_MS = 1_000L
        private const val MIN_INTERVAL_MS = 500L
    }
}
