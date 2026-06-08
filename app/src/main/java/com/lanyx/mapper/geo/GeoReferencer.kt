package com.lanyx.mapper.geo

import com.lanyx.mapper.location.GpsFix
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A rigid 2D map from ARCore local (x,z) metres to local-ENU metres about a GPS anchor:
 * `enu = R(theta)·local + (tx, tz)`. Combined with the anchor lat/lon (equirectangular) this yields
 * real WGS84 coordinates with a known heading.
 */
data class GeoTransform(
    val thetaRad: Float,
    val txM: Float,
    val tzM: Float,
    val rmsM: Float,
    val anchorLat: Double,
    val anchorLon: Double,
) {
    /** Map local (x,z) metres → ENU (east,north) metres. Writes into [out] = [east, north]. */
    fun toEnu(x: Float, z: Float, out: FloatArray) {
        val c = cos(thetaRad); val s = sin(thetaRad)
        out[0] = c * x - s * z + txM
        out[1] = s * x + c * z + tzM
    }

    val thetaDeg: Float get() = (thetaRad * 180.0 / PI).toFloat()
}

/** One captured local-pose ↔ GPS-fix correspondence. */
class GeoCorrespondence(val localX: Float, val localZ: Float, val fix: GpsFix)

/**
 * Fits a [GeoTransform] from local↔GPS correspondences (pure JVM, unit-testable). Uses the closed-form
 * 2D rigid Procrustes (rotation + translation, no scale — ARCore is metric; GPS is the noisy sensor):
 * `theta = atan2(Σ aᵢ×bᵢ, Σ aᵢ·bᵢ)` over centroid-subtracted points, then translation from the centroids.
 *
 * Returns null (caller falls back to anchor-only, heading unknown) unless the fit is trustworthy:
 * enough correspondences, a long enough baseline, and a small post-fit residual.
 */
object GeoReferencer {

    const val MIN_CORRESPONDENCES = 8
    const val MIN_BASELINE_M = 30f
    const val MAX_RMS_M = 8f
    private const val EARTH_R = 6_378_137.0

    fun fit(correspondences: List<GeoCorrespondence>, anchor: GpsFix): GeoTransform? {
        val n = correspondences.size
        if (n < MIN_CORRESPONDENCES) return null

        val lat0 = anchor.latitude
        val mPerDegLat = PI * EARTH_R / 180.0
        val mPerDegLon = mPerDegLat * cos(lat0 * PI / 180.0)

        // Local points (a) and ENU-metre GPS points (b) about the anchor.
        val ax = FloatArray(n); val az = FloatArray(n)
        val bx = FloatArray(n); val bz = FloatArray(n)
        for (i in 0 until n) {
            val c = correspondences[i]
            ax[i] = c.localX; az[i] = c.localZ
            bx[i] = ((c.fix.longitude - anchor.longitude) * mPerDegLon).toFloat() // east
            bz[i] = ((c.fix.latitude - anchor.latitude) * mPerDegLat).toFloat()   // north
        }

        // Baseline span of the local points (bounding-box diagonal) — heading is unobservable if tiny.
        var minX = ax[0]; var maxX = ax[0]; var minZ = az[0]; var maxZ = az[0]
        for (i in 1 until n) {
            if (ax[i] < minX) minX = ax[i] else if (ax[i] > maxX) maxX = ax[i]
            if (az[i] < minZ) minZ = az[i] else if (az[i] > maxZ) maxZ = az[i]
        }
        if (hypot(maxX - minX, maxZ - minZ) < MIN_BASELINE_M) return null

        var caX = 0f; var caZ = 0f; var cbX = 0f; var cbZ = 0f
        for (i in 0 until n) { caX += ax[i]; caZ += az[i]; cbX += bx[i]; cbZ += bz[i] }
        caX /= n; caZ /= n; cbX /= n; cbZ /= n

        var sumCross = 0.0; var sumDot = 0.0
        for (i in 0 until n) {
            val px = ax[i] - caX; val pz = az[i] - caZ
            val qx = bx[i] - cbX; val qz = bz[i] - cbZ
            sumDot += px * qx + pz * qz
            sumCross += px * qz - pz * qx
        }
        val theta = atan2(sumCross, sumDot).toFloat()
        val c = cos(theta.toDouble()).toFloat(); val s = sin(theta.toDouble()).toFloat()
        // translation = centroid_b − R·centroid_a
        val tx = cbX - (c * caX - s * caZ)
        val tz = cbZ - (s * caX + c * caZ)

        // Post-fit RMS residual (metres).
        var sse = 0.0
        for (i in 0 until n) {
            val ex = (c * ax[i] - s * az[i] + tx) - bx[i]
            val ez = (s * ax[i] + c * az[i] + tz) - bz[i]
            sse += (ex * ex + ez * ez).toDouble()
        }
        val rms = sqrt(sse / n).toFloat()
        if (rms > MAX_RMS_M || !rms.isFinite()) return null

        return GeoTransform(theta, tx, tz, rms, anchor.latitude, anchor.longitude)
    }
}
