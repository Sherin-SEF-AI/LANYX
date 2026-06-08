package com.lanyx.mapper.export

import com.lanyx.mapper.geo.GeoTransform
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.vector.LanePolyline
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoJsonExporterTest {

    private val line = LanePolyline(
        listOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f), floatArrayOf(1f, 1f)),
    )

    @Test
    fun localMetresWhenNoAnchor() {
        val s = GeoJsonExporter.build(listOf(line), null)
        assertTrue(s.contains("\"type\":\"FeatureCollection\""))
        assertTrue(s.contains("\"type\":\"LineString\""))
        assertTrue(s.contains("ARCore local metres"))
        assertTrue(s.contains("\"headingKnown\":false"))
    }

    @Test
    fun approxWgs84WhenAnchored() {
        val anchor = GpsFix(37.0, -122.0, 0.0, 5f, 0f, 0L)
        val s = GeoJsonExporter.build(listOf(line), anchor)
        assertTrue(s.contains("WGS84"))
        assertTrue(s.contains("\"anchorLat\":37.0"))
        assertTrue(s.contains("\"headingKnown\":false"))
    }

    @Test
    fun headingKnownWithTransform() {
        val t = GeoTransform(thetaRad = 0f, txM = 0f, tzM = 0f, rmsM = 0.5f, anchorLat = 37.0, anchorLon = -122.0)
        val s = GeoJsonExporter.build(listOf(line), GpsFix(37.0, -122.0, 0.0, 5f, 0f, 0L), t)
        assertTrue(s.contains("\"headingKnown\":true"))
        assertTrue(s.contains("thetaDeg"))
        assertTrue(s.contains("GPS-track fit"))
    }

    @Test
    fun perFeatureAttributesPresent() {
        val pl = LanePolyline(
            listOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)), colorClass = 2, widthM = 0.15f, dashed = 1,
        )
        val s = GeoJsonExporter.build(listOf(pl), null)
        assertTrue(s.contains("\"color\":\"yellow\""))
        assertTrue(s.contains("\"widthM\":0.15"))
        assertTrue(s.contains("\"dashed\":true"))
        assertTrue(s.contains("\"markingCount\":1"))
    }

    @Test
    fun skipsDegeneratePolylines() {
        val s = GeoJsonExporter.build(listOf(LanePolyline(listOf(floatArrayOf(0f, 0f)))), null)
        assertTrue(s.contains("\"features\":[]"))
    }
}
