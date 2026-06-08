package com.lanyx.mapper.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneMapTest {

    @Test
    fun repeatedHitsInSameCellAggregate() {
        val map = LaneMap(cellSizeM = 1.0f, maxCells = 1_000)
        map.addHit(0.1f, 0.1f, 1L, cls = 1)
        map.addHit(0.2f, 0.2f, 2L, cls = 1)
        assertEquals(1, map.size)
        var weight = 0f
        map.forEachEntry { _, w, _ -> weight = w }
        assertEquals(2f, weight, 0f)
    }

    @Test
    fun classAccumulationPicksDominant() {
        val map = LaneMap(1.0f, 1_000)
        // Same cell: 1 white hit, 3 yellow hits → dominant = yellow, total weight = 4.
        map.addHit(0.1f, 0.1f, 1L, cls = 1)
        map.addHit(0.1f, 0.1f, 1L, cls = 2)
        map.addHit(0.1f, 0.1f, 1L, cls = 2)
        map.addHit(0.1f, 0.1f, 1L, cls = 2)
        var white = -1f; var yellow = -1f
        map.forEachEntryClassed { _, w, y, _ -> white = w; yellow = y }
        assertEquals(1f, white, 0f)
        assertEquals(3f, yellow, 0f)
    }

    @Test
    fun distinctCellsCounted() {
        val map = LaneMap(1.0f, 1_000)
        map.addHit(0.1f, 0.1f, 1L, cls = 1)   // cell (0,0)
        map.addHit(1.5f, 0.1f, 1L, cls = 1)   // cell (1,0)
        map.addHit(-0.5f, 0.1f, 1L, cls = 1)  // cell (-1,0)
        assertEquals(3, map.size)
        assertEquals(-0.5f, map.minX, 1e-4f)
        assertEquals(1.5f, map.maxX, 1e-4f)
    }

    @Test
    fun cellKeyPacksSignedIndices() {
        val key = CellKey.pack(-3, 7)
        assertEquals(-3, CellKey.ix(key))
        assertEquals(7, CellKey.iz(key))
        val key2 = CellKey.pack(123456, -98765)
        assertEquals(123456, CellKey.ix(key2))
        assertEquals(-98765, CellKey.iz(key2))
    }

    @Test
    fun evictionBoundsCellCount() {
        val max = 50
        val map = LaneMap(0.1f, max)
        // Add many distinct cells with increasing lastSeen.
        for (i in 0 until 200) {
            map.addHit(i.toFloat(), 0f, i.toLong(), cls = 1)
        }
        assertTrue("size ${map.size} should be <= $max", map.size <= max)
    }

    @Test
    fun clearResetsEverything() {
        val map = LaneMap(1.0f, 1_000)
        map.addHit(1f, 1f, 1L, cls = 1)
        map.clear()
        assertEquals(0, map.size)
        assertTrue(map.minX.isNaN())
    }
}
