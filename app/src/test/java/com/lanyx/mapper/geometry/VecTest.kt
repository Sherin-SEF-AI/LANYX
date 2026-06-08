package com.lanyx.mapper.geometry

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sqrt

class VecTest {

    private val eps = 1e-4f

    @Test
    fun identityQuaternionLeavesVectorUnchanged() {
        val out = FloatArray(3)
        Vec.rotateByQuaternion(0f, 0f, 0f, 1f, 1f, 2f, 3f, out)
        assertEquals(1f, out[0], eps)
        assertEquals(2f, out[1], eps)
        assertEquals(3f, out[2], eps)
    }

    @Test
    fun rotate90AboutYMapsXtoMinusZ() {
        // +90° about +Y: +X -> -Z (right-handed).
        val h = sqrt(0.5f)
        val out = FloatArray(3)
        Vec.rotateByQuaternion(0f, h, 0f, h, 1f, 0f, 0f, out)
        assertEquals(0f, out[0], eps)
        assertEquals(0f, out[1], eps)
        assertEquals(-1f, out[2], eps)
    }

    @Test
    fun rotate180AboutYFlipsXandZ() {
        val out = FloatArray(3)
        Vec.rotateByQuaternion(0f, 1f, 0f, 0f, 1f, 5f, 2f, out)
        assertEquals(-1f, out[0], eps)
        assertEquals(5f, out[1], eps)
        assertEquals(-2f, out[2], eps)
    }

    @Test
    fun medianOddAndEven() {
        assertEquals(2f, medianOf(listOf(1f, 3f, 2f)), 0f)
        assertEquals(2.5f, medianOf(listOf(1f, 2f, 3f, 4f)), 0f)
    }
}
