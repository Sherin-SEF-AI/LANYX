package com.lanyx.mapper.config

/** Which [com.lanyx.mapper.detect.LaneDetector] implementation the pipeline uses. */
enum class DetectorMode {
    /** Pure-Kotlin HSV white/yellow gate. Works day one with no model file. */
    CLASSICAL,

    /** LiteRT semantic-segmentation model from assets. Falls back to CLASSICAL if no model. */
    TFLITE;

    companion object {
        fun fromName(name: String?): DetectorMode =
            entries.firstOrNull { it.name == name } ?: CLASSICAL
    }
}
