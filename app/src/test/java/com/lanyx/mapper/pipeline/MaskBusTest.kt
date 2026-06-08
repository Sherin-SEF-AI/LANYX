package com.lanyx.mapper.pipeline

import com.lanyx.mapper.detect.BinaryMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class MaskBusTest {

    @Test
    fun publishCopiesMaskAndCarriesMetadata() {
        val bus = MaskBus()
        val mask = BinaryMask(4, 2)
        mask.set(1, 1, 1)        // white at index 1*4 + 1 = 5
        mask.set(2, 1, 2)        // yellow at index 1*4 + 2 = 6

        bus.publish(mask, sensorW = 640, sensorH = 480, rotationDeg = 90)
        val f = bus.latest()!!
        assertEquals(4, f.width)
        assertEquals(2, f.height)
        assertEquals(640, f.sensorW)
        assertEquals(480, f.sensorH)
        assertEquals(90, f.rotationDeg)
        assertEquals(1L, f.generation)
        // Class values preserved (not binarized) so the overlay shader can colour-code.
        assertEquals(1.toByte(), f.buffer.get(5))
        assertEquals(2.toByte(), f.buffer.get(6))
        assertEquals(0.toByte(), f.buffer.get(0))
    }

    @Test
    fun doubleBufferAlternatesAndBumpsGeneration() {
        val bus = MaskBus()
        val mask = BinaryMask(4, 2)
        mask.set(0, 0)

        bus.publish(mask, 100, 100, 0)
        val f1 = bus.latest()!!
        bus.publish(mask, 100, 100, 0)
        val f2 = bus.latest()!!

        assertEquals(2L, f2.generation)
        assertNotSame("second publish uses the other buffer", f1.buffer, f2.buffer)
    }
}
