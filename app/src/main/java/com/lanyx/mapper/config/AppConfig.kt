package com.lanyx.mapper.config

/**
 * Immutable snapshot of all user-tunable parameters. The capture pipeline reads a single
 * `@Volatile` reference to one of these, so a config change is an atomic reference swap and a frame
 * never observes a half-updated configuration.
 *
 * Defaults match the product spec.
 */
data class AppConfig(
    // --- Geometry / lifting ---
    /** Height of the camera above the ground plane, metres. */
    val mountHeightM: Float = 1.2f,
    /** Reject lifts whose horizontal ground distance exceeds this (error explodes with range). */
    val maxLiftRangeM: Float = 20f,
    /** Reject very near lifts (hood reflections, pitch-dominated noise). */
    val minLiftRangeM: Float = 2f,
    /**
     * Manual override for the sensor→display-up rotation, degrees in {0,90,180,270}.
     * `-1` = derive automatically from camera sensor orientation + display rotation.
     */
    val rotationOverrideDeg: Int = -1,

    // --- Detector ---
    val detectorMode: DetectorMode = DetectorMode.CLASSICAL,
    /** Fraction of the image height (from the top) to ignore — sky/horizon. */
    val roiTopFraction: Float = 0.5f,
    /** Binary threshold applied to sigmoid masks / classical score. */
    val segThreshold: Float = 0.5f,
    /** Process every Nth camera frame through inference. */
    val inferenceStride: Int = 2,

    // --- TFLite model params (model-agnostic via the LaneDetector interface) ---
    val tfliteModelAsset: String = "lane_seg.tflite",
    val tfliteInputWidth: Int = 512,
    val tfliteInputHeight: Int = 256,
    /** Per-channel normalisation: out = (pixel - mean) / std. DeepLab default = [-1,1]. */
    val normMean: Float = 127.5f,
    val normStd: Float = 127.5f,

    // --- Map ---
    val gridCellSizeM: Float = 0.10f,
    /** Hard cap on stored cells; oldest (by lastSeen) are evicted past this. Bounds memory. */
    val maxCells: Int = 400_000,

    // --- Motion gating ---
    /** Reject frames whose instantaneous speed exceeds this (teleport / extreme rolling shutter). */
    val maxSpeedMps: Float = 40f,

    // --- Auto start/stop by speed ---
    val autoStartStopEnabled: Boolean = false,
    val autoStartSpeedMps: Float = 2.0f,
    val autoStopSpeedMps: Float = 0.5f,
    val autoStopDelayMs: Long = 10_000,

    // --- UI ---
    val followByDefault: Boolean = true,
    /** Segmentation overlay: "HIDDEN" | "VISIBLE" | "FULLSCREEN" (seeds the live mode on launch). */
    val overlayMode: String = "VISIBLE",
    val overlayOpacity: Float = 0.82f,
) {
    /** Clamp all fields to sane ranges (defensive against bad persisted values). */
    fun sanitized(): AppConfig = copy(
        mountHeightM = mountHeightM.coerceIn(0.2f, 3.0f),
        maxLiftRangeM = maxLiftRangeM.coerceIn(3f, 80f),
        minLiftRangeM = minLiftRangeM.coerceIn(0f, maxLiftRangeM - 1f),
        rotationOverrideDeg = if (rotationOverrideDeg in intArrayOf(0, 90, 180, 270)) rotationOverrideDeg else -1,
        roiTopFraction = roiTopFraction.coerceIn(0f, 0.9f),
        segThreshold = segThreshold.coerceIn(0.05f, 0.95f),
        inferenceStride = inferenceStride.coerceIn(1, 10),
        tfliteInputWidth = tfliteInputWidth.coerceIn(64, 1024),
        tfliteInputHeight = tfliteInputHeight.coerceIn(64, 1024),
        normStd = if (normStd == 0f) 1f else normStd,
        gridCellSizeM = gridCellSizeM.coerceIn(0.02f, 1.0f),
        maxCells = maxCells.coerceIn(10_000, 5_000_000),
        maxSpeedMps = maxSpeedMps.coerceIn(1f, 120f),
        autoStartSpeedMps = autoStartSpeedMps.coerceIn(0.5f, 30f),
        autoStopSpeedMps = autoStopSpeedMps.coerceIn(0f, autoStartSpeedMps - 0.1f),
        autoStopDelayMs = autoStopDelayMs.coerceIn(1_000, 60_000),
        overlayMode = if (overlayMode in OVERLAY_MODES) overlayMode else "VISIBLE",
        overlayOpacity = overlayOpacity.coerceIn(0.1f, 1.0f),
    )

    companion object {
        val DEFAULT = AppConfig()
        val OVERLAY_MODES = setOf("HIDDEN", "VISIBLE", "FULLSCREEN")
    }
}
