package com.lanyx.mapper.export

import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.vector.LanePolyline
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFormatsTest {

    private val whiteSolid = LanePolyline(
        listOf(floatArrayOf(0f, 0f), floatArrayOf(5f, 0f)), colorClass = 1, widthM = 0.12f, dashed = 0,
    )
    private val yellowDashed = LanePolyline(
        listOf(floatArrayOf(0f, 1f), floatArrayOf(5f, 1f)), colorClass = 2, widthM = 0.15f, dashed = 1,
    )
    private val lanes = listOf(whiteSolid, yellowDashed)
    private val anchor = GpsFix(37.0, -122.0, 0.0, 5f, 0f, 0L)

    @Test
    fun openDriveStructure() {
        val s = OpenDriveExporter.build(lanes)
        assertTrue(s.contains("<OpenDRIVE>"))
        assertTrue(s.contains("revMinor=\"7\""))
        assertTrue(s.contains("<line/>"))
        assertTrue("yellow roadMark", s.contains("color=\"yellow\""))
        assertTrue("broken (dashed) mark", s.contains("type=\"broken\""))
        assertTrue("solid mark", s.contains("type=\"solid\""))
        assertTrue("two roads", Regex("<road ").findAll(s).count() == 2)
    }

    @Test
    fun kmlStructure() {
        val s = KmlExporter.build(lanes, anchor)
        assertTrue(s.contains("<kml"))
        assertTrue(s.contains("<LineString>"))
        assertTrue(s.contains("#white"))
        assertTrue(s.contains("#yellow"))
        assertTrue(s.contains("<coordinates>"))
    }

    @Test
    fun lanelet2Structure() {
        val s = Lanelet2Exporter.build(lanes, anchor)
        assertTrue(s.contains("<osm"))
        assertTrue(s.contains("<node "))
        assertTrue(s.contains("<way "))
        assertTrue(s.contains("v=\"line_thin\""))
        assertTrue(s.contains("v=\"dashed\""))
        assertTrue(s.contains("v=\"yellow\""))
        assertTrue(s.contains("v=\"white\""))
    }
}
