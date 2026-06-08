package com.lanyx.mapper.pose

import com.google.ar.core.Frame

/** One pose reading bound to a specific ARCore frame. */
data class PoseSnapshot(
    val pose: PoseSample,
    val trackState: TrackState,
    val timestampNs: Long,
)

/**
 * Source of camera pose. The prototype uses [LocalArCorePoseProvider] (ARCore VIO, local metres).
 *
 * Upgrade seam: an `ArCoreGeospatialPoseProvider` could implement this interface using the ARCore
 * Geospatial API (`Earth.getCameraGeospatialPose`) to yield globally-anchored poses and fix
 * georeferencing. See README — enabling it needs a Google Cloud project with the ARCore API enabled
 * plus `Config.GeospatialMode.ENABLED`. Not implemented in the prototype.
 */
interface PoseProvider {
    /** Extract pose + tracking state from the current frame. Must be called on the GL thread. */
    fun acquire(frame: Frame): PoseSnapshot

    /** Reset any provider-internal anchoring (e.g. on session recreation). */
    fun reset()
}
