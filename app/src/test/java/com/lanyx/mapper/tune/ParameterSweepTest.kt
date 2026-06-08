package com.lanyx.mapper.tune

import org.junit.Assert.assertTrue
import org.junit.Test

class ParameterSweepTest {

    @Test
    fun fullLaneBeatsSparseLinear() {
        // A full lane: 5 m of line, 50 explained / 55 cells (5 stray).
        val full = ParameterSweep.scoreOf(cellCount = 55, laneLengthM = 5f, explainedCells = 50)
        // A sparse-but-perfectly-linear stub: 0.5 m, 5 explained / 5 cells (0 stray).
        val sparse = ParameterSweep.scoreOf(cellCount = 5, laneLengthM = 0.5f, explainedCells = 5)
        assertTrue("full ($full) should beat sparse ($sparse)", full > sparse)
    }

    @Test
    fun strayCellsLowerScore() {
        val clean = ParameterSweep.scoreOf(100, 10f, 100)
        val noisy = ParameterSweep.scoreOf(200, 10f, 100) // same lanes, 100 stray cells
        assertTrue("noisy ($noisy) penalized vs clean ($clean)", noisy < clean)
    }
}
