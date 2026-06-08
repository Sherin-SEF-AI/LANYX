package com.lanyx.mapper.vector

import com.lanyx.mapper.map.LaneMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneVectorizerTest {

    @Test
    fun straightLineYieldsOnePolyline() {
        val cs = 0.1f
        val map = LaneMap(cs, 100_000)
        // Horizontal line at z = 5 m, x from 0..5 m (51 cells), weight above threshold.
        for (i in 0..50) map.addHit(i * cs, 5.0f, 1L, cls = 1, weight = 3f)

        val result = LaneVectorizer(minWeight = 2f).vectorize(map)
        assertTrue("expected a polyline", result.polylines.isNotEmpty())
        assertTrue("length ~5 m, got ${result.totalLengthM}", result.totalLengthM in 3.5f..6.5f)
        assertTrue("most cells explained", result.explainedCells >= result.totalCells / 2)
    }

    @Test
    fun emptyMapYieldsNothing() {
        val result = LaneVectorizer().vectorize(LaneMap(0.1f, 1000))
        assertTrue(result.polylines.isEmpty())
        assertEquals(0, result.totalCells)
    }

    @Test
    fun yellowLineGetsYellowColorAndSolid() {
        val cs = 0.1f
        val map = LaneMap(cs, 100_000)
        for (i in 0..50) map.addHit(i * cs, 5.0f, 1L, cls = 2, weight = 3f) // yellow
        val r = LaneVectorizer(minWeight = 2f).vectorize(map)
        assertTrue(r.polylines.isNotEmpty())
        assertEquals(2, r.polylines[0].colorClass)
        assertEquals(0, r.polylines[0].dashed) // single long line → solid
    }

    @Test
    fun thickLineWidthInBand() {
        val cs = 0.1f
        val map = LaneMap(cs, 100_000)
        // 3-cell-thick band at iz = 20,21,22.
        for (i in 0..40) for (dz in 0..2) map.addHit(i * cs, (20 + dz) * cs, 1L, cls = 1, weight = 3f)
        val r = LaneVectorizer(minWeight = 2f).vectorize(map)
        assertTrue(r.polylines.isNotEmpty())
        assertTrue("width ~0.3 m, got ${r.polylines[0].widthM}", r.polylines[0].widthM in 0.2f..0.45f)
    }

    @Test
    fun dashedLaneGroupsToDashed() {
        val cs = 0.1f
        val map = LaneMap(cs, 100_000)
        // Four 1 m dashes at z=5, starting every 3 m (gap ~2.1 m → separate components).
        for (seg in 0..3) {
            val base = seg * 30
            for (c in 0..9) map.addHit((base + c) * cs, 5.0f, 1L, cls = 1, weight = 3f)
        }
        val r = LaneVectorizer(minWeight = 2f).vectorize(map)
        assertTrue("expected ~4 dash segments, got ${r.polylines.size}", r.polylines.size >= 3)
        assertTrue("all segments dashed", r.polylines.all { it.dashed == 1 })
    }

    @Test
    fun twoSeparateLinesYieldTwoPolylines() {
        val cs = 0.1f
        val map = LaneMap(cs, 100_000)
        for (i in 0..40) map.addHit(i * cs, 2.0f, 1L, cls = 1, weight = 3f)   // line A
        for (i in 0..40) map.addHit(i * cs, 6.0f, 1L, cls = 1, weight = 3f)   // line B (4 m apart → separate)
        val result = LaneVectorizer(minWeight = 2f).vectorize(map)
        assertTrue("expected >= 2 polylines, got ${result.polylines.size}", result.polylines.size >= 2)
    }
}
