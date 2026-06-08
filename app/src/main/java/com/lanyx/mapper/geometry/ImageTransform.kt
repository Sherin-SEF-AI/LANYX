package com.lanyx.mapper.geometry

/**
 * Invertible mapping between the SENSOR image frame (the `acquireCameraImage` buffer, dims
 * [srcW]×[srcH]) and a display-up PROCESSING frame (dims [dstW]×[dstH]) that the detector + ROI
 * operate in.
 *
 * The processing frame is the sensor image rotated **clockwise** by [rotDeg] ∈ {0,90,180,270} and
 * then scaled to ([dstW],[dstH]). Detecting/applying-ROI in this display-up frame makes
 * "skip the top of the image = skip the sky" intuitive; the lift then inverts the transform exactly
 * to recover sensor pixels before applying K⁻¹ (which is only valid in the sensor frame).
 *
 * All math is in **continuous** image coordinates (origin at the top-left corner, a pixel center is
 * at index+0.5) so that [forward] and [toSensor] are exact inverses — see the round-trip unit test.
 *
 * Not thread-safe for the scratch-array overloads; intended for use from the single inference worker.
 */
class ImageTransform(
    val srcW: Int,
    val srcH: Int,
    val dstW: Int,
    val dstH: Int,
    val rotDeg: Int,
) {
    init {
        require(rotDeg == 0 || rotDeg == 90 || rotDeg == 180 || rotDeg == 270) {
            "rotDeg must be one of {0,90,180,270}, was $rotDeg"
        }
        require(srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0) { "dims must be > 0" }
    }

    /** Dimensions of the rotated (pre-scale) image. */
    private val rotW: Int = if (rotDeg == 90 || rotDeg == 270) srcH else srcW
    private val rotH: Int = if (rotDeg == 90 || rotDeg == 270) srcW else srcH

    /** Scale from rotated image to processing image. */
    val sx: Float = dstW.toFloat() / rotW
    val sy: Float = dstH.toFloat() / rotH

    /**
     * Sensor (continuous) → processing (continuous). Writes [out0]=pu, [out1]=pv into [out].
     * Used by the round-trip test and any forward sampling.
     */
    fun forward(su: Float, sv: Float, out: FloatArray) {
        val ru: Float
        val rv: Float
        when (rotDeg) {
            0 -> { ru = su; rv = sv }
            90 -> { ru = srcH - sv; rv = su }
            180 -> { ru = srcW - su; rv = srcH - sv }
            else -> { ru = sv; rv = srcW - su } // 270
        }
        out[0] = ru * sx
        out[1] = rv * sy
    }

    /**
     * Processing (continuous) → sensor (continuous). Writes [out0]=su, [out1]=sv into [out].
     * This is the mapping the lifter and the YUV sampler use.
     */
    fun toSensor(pu: Float, pv: Float, out: FloatArray) {
        val ru = pu / sx
        val rv = pv / sy
        when (rotDeg) {
            0 -> { out[0] = ru; out[1] = rv }
            90 -> { out[0] = rv; out[1] = srcH - ru }
            180 -> { out[0] = srcW - ru; out[1] = srcH - rv }
            else -> { out[0] = srcW - rv; out[1] = ru } // 270
        }
    }

    companion object {
        /**
         * Rotation (clockwise, degrees) to turn the back-camera sensor image display-up.
         * If [overrideDeg] is one of {0,90,180,270} it wins (useful for a fixed dash mount).
         */
        fun rotationFor(sensorOrientationDeg: Int, displayRotationDeg: Int, overrideDeg: Int): Int {
            if (overrideDeg == 0 || overrideDeg == 90 || overrideDeg == 180 || overrideDeg == 270) {
                return overrideDeg
            }
            return ((sensorOrientationDeg - displayRotationDeg) % 360 + 360) % 360
        }
    }
}
