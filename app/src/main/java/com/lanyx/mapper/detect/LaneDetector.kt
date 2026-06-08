package com.lanyx.mapper.detect

/**
 * Pluggable lane-marking detector. Implementations consume an ARGB buffer in the display-up
 * PROCESSING frame and emit a binary marking [BinaryMask] of the same dimensions.
 *
 * The detector declares the processing resolution it wants ([inputWidth]/[inputHeight]); the
 * pipeline builds the RGB buffer and the [com.lanyx.mapper.geometry.ImageTransform] at exactly those
 * dimensions, so detection and lifting share one consistent coordinate frame.
 */
interface LaneDetector {

    /** Human-readable mode label for the stats bar (e.g. "CLASSICAL", "TFLITE/GPU"). */
    val name: String

    val inputWidth: Int
    val inputHeight: Int

    /**
     * @param rgb ARGB int pixels, row-major, size >= [inputWidth]*[inputHeight].
     * @param mask output (cleared + filled by the detector); dims must equal input dims.
     * @param roiStartY rows `< roiStartY` are skipped (sky/horizon).
     * @param threshold binary threshold / sensitivity in [0,1].
     * @param applyShapeFilter when false, emit the raw per-pixel classification without lane-shape
     *   filtering — used for a complete display overlay. Accumulation passes true for clean lanes.
     */
    fun detect(rgb: IntArray, mask: BinaryMask, roiStartY: Int, threshold: Float, applyShapeFilter: Boolean = true)

    /** Release native resources (interpreter, delegates). Safe to call repeatedly. */
    fun close()
}
