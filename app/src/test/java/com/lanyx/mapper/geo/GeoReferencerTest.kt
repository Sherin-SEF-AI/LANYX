package com.lanyx.mapper.geo

import com.lanyx.mapper.location.GpsFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GeoReferencerTest {

    private val anchor = GpsFix(37.0, -122.0, 0.0, 5f, 0f, 0L)
    private val mPerDegLat = PI * 6_378_137.0 / 180.0
    private val mPerDegLon = mPerDegLat * cos(37.0 * PI / 180.0)

    /** Build correspondences for a known rotation θ: local point p maps to ENU = R(θ)·p, → lat/lon. */
    private fun corrFor(thetaRad: Double, locals: List<Pair<Float, Float>>): List<GeoCorrespondence> {
        val c = cos(thetaRad); val s = sin(thetaRad)
        return locals.mapIndexed { i, (x, z) ->
            val east = c * x - s * z
            val north = s * x + c * z
            val lon = -122.0 + east / mPerDegLon
            val lat = 37.0 + north / mPerDegLat
            GeoCorrespondence(x, z, GpsFix(lat, lon, 0.0, 5f, 0f, (i + 1).toLong()))
        }
    }

    @Test
    fun recoversKnownRotation() {
        // 10 points along a 90 m diagonal, rotated by 30°.
        val theta = 30.0 * PI / 180.0
        val locals = (0..9).map { (it * 10f) to (it * 4f) } // baseline > 30 m
        val t = GeoReferencer.fit(corrFor(theta, locals), anchor)
        assertNotNull("fit should succeed", t)
        assertEquals(30f, t!!.thetaDeg, 1.0f)
        assertTrue("rms small, got ${t.rmsM}", t.rmsM < 1.0f)
    }

    @Test
    fun rejectsTooFewCorrespondences() {
        val locals = (0..3).map { (it * 10f) to 0f }
        assertNull(GeoReferencer.fit(corrFor(0.0, locals), anchor))
    }

    @Test
    fun rejectsTinyBaseline() {
        // 10 points but clustered within ~1 m → heading unobservable → reject.
        val locals = (0..9).map { (it * 0.1f) to 0f }
        assertNull(GeoReferencer.fit(corrFor(0.0, locals), anchor))
    }

    @Test
    fun straightLineDriveIsAccepted() {
        // Pure straight-line motion along local +x, 100 m — heading observable.
        val locals = (0..9).map { (it * 11f) to 0f }
        val t = GeoReferencer.fit(corrFor(0.0, locals), anchor)
        assertNotNull(t)
        assertEquals(0f, t!!.thetaDeg, 1.0f)
    }
}
