package com.lanyx.mapper.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class TrajectoryTest {

    @Test
    fun snapshotIsCachedUntilChanged() {
        val t = Trajectory(minSpacingM = 0.1f)
        t.add(0f, 0f)
        t.add(1f, 0f)
        val s1 = t.snapshot()
        val s2 = t.snapshot()
        assertSame("snapshot reused when unchanged", s1, s2)

        t.add(2f, 0f)
        val s3 = t.snapshot()
        assertNotSame("snapshot rebuilt after add", s1, s3)
        assertEquals(6, s3.size)
    }

    @Test
    fun spacingDecimatesNearbyPoints() {
        val t = Trajectory(minSpacingM = 1.0f)
        t.add(0f, 0f)
        t.add(0.1f, 0f) // within spacing → dropped
        t.add(2f, 0f)
        assertEquals(2, t.size)
    }

    @Test
    fun restoreReplacesAndInvalidatesCache() {
        val t = Trajectory()
        t.add(9f, 9f)
        val before = t.snapshot()
        t.restore(floatArrayOf(0f, 0f, 1f, 1f, 2f, 2f))
        assertEquals(3, t.size)
        val after = t.snapshot()
        assertNotSame(before, after)
        assertEquals(6, after.size)
        assertEquals(2f, after[4], 0f)
    }

    @Test
    fun clearEmpties() {
        val t = Trajectory(minSpacingM = 0.1f)
        t.add(0f, 0f); t.add(1f, 1f)
        t.clear()
        assertEquals(0, t.size)
        assertEquals(0, t.snapshot().size)
    }
}
