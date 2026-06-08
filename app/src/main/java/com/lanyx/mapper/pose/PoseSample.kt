package com.lanyx.mapper.pose

import com.lanyx.mapper.geometry.Vec

/** Decoupled mirror of ARCore's TrackingState so the pipeline/geometry don't depend on ARCore. */
enum class TrackState { TRACKING, PAUSED, STOPPED }

/**
 * An immutable snapshot of the physical camera pose in the ARCore world frame, captured from the
 * same Frame as the camera image. ARCore world frame: +Y up (gravity-aligned), right-handed.
 * Camera frame: OpenGL convention (+X right, +Y up, −Z forward). Quaternion is [x,y,z,w].
 *
 * Pure data + pure-Kotlin rotation so the lifting math is unit-testable off-device.
 */
data class PoseSample(
    val tx: Float,
    val ty: Float,
    val tz: Float,
    val qx: Float,
    val qy: Float,
    val qz: Float,
    val qw: Float,
) {
    /** Rotate a direction by this pose's rotation (no translation), writing into [out] (size >= 3). */
    fun rotate(vx: Float, vy: Float, vz: Float, out: FloatArray) {
        Vec.rotateByQuaternion(qx, qy, qz, qw, vx, vy, vz, out)
    }

    /** Camera forward in world coordinates (the camera looks down its local −Z). */
    fun forwardWorld(out: FloatArray) = rotate(0f, 0f, -1f, out)

    companion object {
        val IDENTITY = PoseSample(0f, 0f, 0f, 0f, 0f, 0f, 1f)
    }
}
