package com.lanyx.mapper.detect

import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicalLaneDetectorTest {

    @Test
    fun brightnessAdaptationIsMonotonic() {
        val dark = ClassicalLaneDetector.adaptThresholds(20)
        val bright = ClassicalLaneDetector.adaptThresholds(230)
        assertTrue("dark lowers yellow value floor", dark[1] < bright[1])
        assertTrue("dark lowers yellow score bar", dark[2] < bright[2])
        assertTrue("dark widens white saturation", dark[0] > bright[0])
        assertTrue("bounded", dark[0] in 40..65 && bright[0] in 40..65)
    }

    @Test
    fun detectsWhiteStripInRoi() {
        val w = 64
        val h = 32
        val det = ClassicalLaneDetector(w, h)
        // Dark grey background.
        val rgb = IntArray(w * h) { 0xFF202020.toInt() }
        // Bright white horizontal strip in the lower ROI.
        for (y in 20 until 24) for (x in 10 until 54) rgb[y * w + x] = 0xFFFFFFFF.toInt()

        val mask = BinaryMask(w, h)
        det.detect(rgb, mask, roiStartY = 16, threshold = 0.5f)

        assertTrue("strip should be detected", mask.foregroundCount > 0)
        assertTrue("center strip pixel set", mask.isSet(32, 22))
    }

    @Test
    fun rejectsLargeBrightBlob() {
        // A big bright square (e.g. a white wall) is not lane-shaped → must be filtered out.
        val w = 64
        val h = 64
        val det = ClassicalLaneDetector(w, h)
        val rgb = IntArray(w * h) { 0xFF202020.toInt() }
        for (y in 12 until 52) for (x in 12 until 52) rgb[y * w + x] = 0xFFFFFFFF.toInt()
        val mask = BinaryMask(w, h)
        det.detect(rgb, mask, roiStartY = 0, threshold = 0.5f)
        assertTrue("blobby region rejected", mask.foregroundCount == 0)
    }

    @Test
    fun ignoresUniformDarkScene() {
        val w = 64
        val h = 32
        val det = ClassicalLaneDetector(w, h)
        val rgb = IntArray(w * h) { 0xFF101010.toInt() }
        val mask = BinaryMask(w, h)
        det.detect(rgb, mask, roiStartY = 16, threshold = 0.5f)
        assertTrue("no markings in a dark uniform scene", mask.foregroundCount == 0)
    }
}
