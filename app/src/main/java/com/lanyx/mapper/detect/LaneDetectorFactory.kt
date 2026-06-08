package com.lanyx.mapper.detect

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.config.DetectorMode
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/** Builds the configured [LaneDetector], always falling back to classical so the app runs day one. */
object LaneDetectorFactory {

    fun create(context: Context, config: AppConfig): LaneDetector {
        if (config.detectorMode == DetectorMode.TFLITE) {
            val tflite = TFLiteLaneDetector.tryCreate(context, config)
            if (tflite != null) return tflite
            Timber.tag(Tags.DETECT)
                .w("TFLITE mode selected but model unavailable — falling back to CLASSICAL")
        }
        return ClassicalLaneDetector()
    }
}
