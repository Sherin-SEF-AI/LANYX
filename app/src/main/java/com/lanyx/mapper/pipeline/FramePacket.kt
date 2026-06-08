package com.lanyx.mapper.pipeline

import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.pose.PoseSample
import com.lanyx.mapper.pose.TrackState
import java.nio.ByteBuffer

/**
 * One camera frame handed from the GL thread to the inference worker. Carries a COPY of the YUV
 * planes (the original `android.media.Image` is closed immediately after copying) plus everything the
 * worker needs — intrinsics, the same-frame pose, the sensor→display rotation, and the speed/tracking
 * context — so the worker never touches ARCore.
 *
 * [buffer] is owned by the [BufferPool]; whoever observes this packet as "dropped" or "taken"
 * recycles it exactly once (see [LatestFrameSlot]).
 */
data class FramePacket(
    @JvmField val buffer: ByteBuffer,
    @JvmField val yOffset: Int,
    @JvmField val yRowStride: Int,
    @JvmField val yPixelStride: Int,
    @JvmField val uOffset: Int,
    @JvmField val uRowStride: Int,
    @JvmField val uPixelStride: Int,
    @JvmField val vOffset: Int,
    @JvmField val vRowStride: Int,
    @JvmField val vPixelStride: Int,
    /** Number of valid bytes in [buffer] (the pooled buffer may be larger). */
    @JvmField val bufferLen: Int,
    @JvmField val sensorW: Int,
    @JvmField val sensorH: Int,
    @JvmField val intrinsics: CameraIntrinsicsModel,
    @JvmField val pose: PoseSample,
    @JvmField val trackState: TrackState,
    /** Clockwise rotation (deg) to bring the sensor image display-up; computed on the GL thread. */
    @JvmField val rotationDeg: Int,
    /** Instantaneous ego speed (m/s) from pose deltas, for the accumulation speed gate. */
    @JvmField val speedMps: Float,
    @JvmField val timestampNs: Long,
    @JvmField val frameIndex: Long,
)
