package com.lanyx.mapper.map

/**
 * Read-only view of the live model the [com.lanyx.mapper.ui.MapView] renders. Implemented by the
 * capture coordinator; all members are safe to read from the UI thread (thread-safe collections /
 * volatile fields).
 */
interface MapSource {
    val laneMap: LaneMap
    val trajectory: Trajectory
    val hasPose: Boolean
    val poseX: Float
    val poseZ: Float
    val forwardX: Float
    val forwardZ: Float
}
