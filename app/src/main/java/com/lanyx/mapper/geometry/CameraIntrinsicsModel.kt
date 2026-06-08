package com.lanyx.mapper.geometry

/**
 * Pinhole intrinsics in the SENSOR IMAGE_PIXELS frame — i.e. the coordinate frame of the buffer
 * returned by `Frame.acquireCameraImage()`, which is exactly what `Camera.getImageIntrinsics()`
 * describes. [width]/[height] therefore match the acquired YUV image dimensions.
 *
 * Never mix these with `getTextureIntrinsics()` (the GPU texture frame) — that is a different
 * resolution and a classic silent-error source.
 */
data class CameraIntrinsicsModel(
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float,
    val width: Int,
    val height: Int,
)
