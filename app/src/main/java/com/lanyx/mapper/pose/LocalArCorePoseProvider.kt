package com.lanyx.mapper.pose

import com.google.ar.core.Frame
import com.google.ar.core.TrackingState

/**
 * Default pose source: ARCore motion tracking (VIO) in the session-local world frame (metres).
 * Reads the PHYSICAL camera pose (`camera.pose`, not `getDisplayOrientedPose`) so it stays
 * consistent with `getImageIntrinsics()` for the lifting math.
 */
class LocalArCorePoseProvider : PoseProvider {

    private val t = FloatArray(3)
    private val q = FloatArray(4)

    override fun acquire(frame: Frame): PoseSnapshot {
        val camera = frame.camera
        val state = when (camera.trackingState) {
            TrackingState.TRACKING -> TrackState.TRACKING
            TrackingState.PAUSED -> TrackState.PAUSED
            TrackingState.STOPPED -> TrackState.STOPPED
        }
        val pose = camera.pose
        pose.getTranslation(t, 0)
        pose.getRotationQuaternion(q, 0) // ARCore order: [x, y, z, w]
        val sample = PoseSample(t[0], t[1], t[2], q[0], q[1], q[2], q[3])
        return PoseSnapshot(sample, state, frame.timestamp)
    }

    override fun reset() {
        // No anchoring state to reset for local VIO.
    }
}
