package com.lanyx.mapper.location

/** A single GPS reading. [accuracyM] is horizontal accuracy (1σ) in metres. */
data class GpsFix(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val accuracyM: Float,
    val speedMps: Float,
    val timestampMs: Long,
) {
    val hasGoodAccuracy: Boolean get() = accuracyM in 0f..GOOD_ACCURACY_M

    companion object {
        /** Threshold for accepting a fix as the map geo-anchor. */
        const val GOOD_ACCURACY_M = 20f
    }
}
