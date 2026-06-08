package com.lanyx.mapper.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageTransformTest {

    private val eps = 1e-2f

    @Test
    fun forwardInverseRoundTripForAllRotations() {
        val srcW = 640
        val srcH = 480
        val dstW = 512
        val dstH = 256
        val probes = listOf(
            0f to 0f,
            (dstW - 1).toFloat() to (dstH - 1).toFloat(),
            (dstW / 2).toFloat() to (dstH / 2).toFloat(),
            10f to 200f,
            500f to 30f,
        )
        for (rot in intArrayOf(0, 90, 180, 270)) {
            val t = ImageTransform(srcW, srcH, dstW, dstH, rot)
            val sensor = FloatArray(2)
            val back = FloatArray(2)
            for ((pu, pv) in probes) {
                t.toSensor(pu, pv, sensor)
                // Sensor coords must be inside the sensor image.
                assertTrue("rot=$rot su=${sensor[0]}", sensor[0] in -0.001f..srcW + 0.001f)
                assertTrue("rot=$rot sv=${sensor[1]}", sensor[1] in -0.001f..srcH + 0.001f)
                t.forward(sensor[0], sensor[1], back)
                assertEquals("rot=$rot pu", pu, back[0], eps)
                assertEquals("rot=$rot pv", pv, back[1], eps)
            }
        }
    }

    @Test
    fun rotation90SwapsExtents() {
        // For a 90° rotation, the processing X axis maps to the sensor Y axis.
        val t = ImageTransform(640, 480, 480, 640, 90)
        val out = FloatArray(2)
        t.toSensor(0.5f, 0.5f, out)
        // top-left of processing maps somewhere valid in sensor frame
        assertTrue(out[0] in 0f..640f)
        assertTrue(out[1] in 0f..480f)
    }

    @Test
    fun rotationForUsesOverrideWhenValid() {
        assertEquals(270, ImageTransform.rotationFor(90, 0, 270))
        // Auto: (sensorOrientation - displayRotation) mod 360
        assertEquals(90, ImageTransform.rotationFor(90, 0, -1))
        assertEquals(0, ImageTransform.rotationFor(90, 90, -1))
        assertEquals(180, ImageTransform.rotationFor(90, 270, -1))
    }
}
