package com.lanyx.mapper.geometry

import com.lanyx.mapper.pose.PoseSample
import kotlin.math.abs
import kotlin.math.hypot

/** Why a pixel was not lifted (for diagnostics / stats). [NONE] means success. */
enum class LiftReject { NONE, ABOVE_HORIZON, TOO_FAR, TOO_NEAR, DEGENERATE }

/**
 * Back-projects a detected marking pixel to a point on the flat ground plane.
 *
 * Pipeline for one pixel (given in the display-up PROCESSING frame):
 *   1. invert [ImageTransform] to the SENSOR pixel (the only frame the intrinsics are valid in);
 *   2. build the camera-space ray, honouring ARCore's camera convention (+X right, +Y up, −Z fwd):
 *        x = (u−cx)/fx ;  y = −(v−cy)/fy ;  z = −1
 *      (v is image-down, camera +Y is up → negate; the camera looks down −Z);
 *   3. rotate the ray to world by the pose rotation; origin = pose translation;
 *   4. intersect with the horizontal plane y = yGround;
 *   5. gate by sign (above-horizon) and horizontal range.
 *
 * Ray length / normalisation is irrelevant: scaling the direction scales λ inversely, so the ground
 * point is identical — we skip the sqrt.
 *
 * Not thread-safe (reuses scratch arrays); used only from the single inference worker.
 */
class Lifter {

    private val sensor = FloatArray(2)
    private val dirWorld = FloatArray(3)

    /**
     * @param outXZ on success receives [x, z] (top-down map coordinates, world metres).
     * @return [LiftReject.NONE] on success, else the rejection reason.
     */
    fun lift(
        pu: Int,
        pv: Int,
        transform: ImageTransform,
        k: CameraIntrinsicsModel,
        pose: PoseSample,
        yGround: Float,
        minRangeM: Float,
        maxRangeM: Float,
        outXZ: FloatArray,
    ): LiftReject {
        // 1. processing pixel center → sensor (continuous) pixel.
        transform.toSensor(pu + 0.5f, pv + 0.5f, sensor)
        val u = sensor[0]
        val v = sensor[1]

        // 2. camera-space ray.
        val xc = (u - k.cx) / k.fx
        val yc = -(v - k.cy) / k.fy
        val zc = -1f

        // 3. rotate to world.
        pose.rotate(xc, yc, zc, dirWorld)
        val dy = dirWorld[1]
        if (abs(dy) < 1e-6f) return LiftReject.DEGENERATE

        // 4. ray-plane intersection.
        val lambda = (yGround - pose.ty) / dy
        if (lambda <= 0f) return LiftReject.ABOVE_HORIZON

        val dx = dirWorld[0]
        val dz = dirWorld[2]
        val gx = pose.tx + lambda * dx
        val gz = pose.tz + lambda * dz

        // Defensive: a degenerate transform/intrinsics could yield non-finite coords; never accumulate
        // a garbage cell.
        if (!gx.isFinite() || !gz.isFinite()) return LiftReject.DEGENERATE

        // 5. range gate (horizontal distance from the camera nadir).
        val horiz = hypot(gx - pose.tx, gz - pose.tz)
        if (horiz > maxRangeM) return LiftReject.TOO_FAR
        if (horiz < minRangeM) return LiftReject.TOO_NEAR

        outXZ[0] = gx
        outXZ[1] = gz
        return LiftReject.NONE
    }
}
