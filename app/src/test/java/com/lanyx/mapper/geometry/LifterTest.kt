package com.lanyx.mapper.geometry

import com.lanyx.mapper.pose.PoseSample
import org.junit.Assert.assertEquals
import org.junit.Test

class LifterTest {

    // Camera 1.2 m above ground, identity orientation: looks along world -Z, +Y up.
    private val pose = PoseSample(0f, 1.2f, 0f, 0f, 0f, 0f, 1f)
    private val k = CameraIntrinsicsModel(fx = 500f, fy = 500f, cx = 320f, cy = 240f, width = 640, height = 480)
    private val yGround = 0f
    // rot=0, src==dst → toSensor(pu+0.5, pv+0.5).
    private val transform = ImageTransform(640, 480, 640, 480, 0)
    private val lifter = Lifter()

    /** Independent reimplementation of the lift for an identity pose, for cross-checking. */
    private fun expected(pu: Int, pv: Int): Pair<Float, Float> {
        val u = pu + 0.5f
        val v = pv + 0.5f
        val xc = (u - k.cx) / k.fx
        val yc = -(v - k.cy) / k.fy
        val zc = -1f
        val lambda = (yGround - pose.ty) / yc
        return (pose.tx + lambda * xc) to (pose.tz + lambda * zc)
    }

    @Test
    fun liftsPixelBelowHorizonToGround() {
        val out = FloatArray(2)
        val r = lifter.lift(320, 360, transform, k, pose, yGround, 2f, 20f, out)
        assertEquals(LiftReject.NONE, r)
        val (ex, ez) = expected(320, 360)
        assertEquals(ex, out[0], 1e-2f)
        assertEquals(ez, out[1], 1e-2f)
        // Ground point is in front of the camera (−Z).
        assert(out[1] < 0f)
    }

    @Test
    fun rejectsAboveHorizon() {
        val out = FloatArray(2)
        // Pixel above the principal point → ray points up → no ground intersection ahead.
        val r = lifter.lift(320, 100, transform, k, pose, yGround, 2f, 20f, out)
        assertEquals(LiftReject.ABOVE_HORIZON, r)
    }

    @Test
    fun rejectsTooFarNearHorizon() {
        val out = FloatArray(2)
        // Just below the horizon → enormous range.
        val r = lifter.lift(320, 245, transform, k, pose, yGround, 2f, 20f, out)
        assertEquals(LiftReject.TOO_FAR, r)
    }

    @Test
    fun rejectsTooNearWithRaisedMinRange() {
        val out = FloatArray(2)
        // ~5 m away; with minRange 8 m it is rejected as too near.
        val r = lifter.lift(320, 360, transform, k, pose, yGround, 8f, 20f, out)
        assertEquals(LiftReject.TOO_NEAR, r)
    }

    @Test
    fun rejectsNonFiniteFromDegenerateIntrinsics() {
        // fx = 0 makes the camera-space x ray component non-finite → must not place a garbage cell.
        val degenerate = CameraIntrinsicsModel(fx = 0f, fy = 500f, cx = 320f, cy = 240f, width = 640, height = 480)
        val out = FloatArray(2)
        val r = lifter.lift(321, 360, transform, degenerate, pose, yGround, 2f, 20f, out)
        assertEquals(LiftReject.DEGENERATE, r)
    }
}
