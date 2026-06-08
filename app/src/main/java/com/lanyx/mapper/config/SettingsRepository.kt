package com.lanyx.mapper.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import timber.log.Timber

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "lanyx_settings")

/**
 * DataStore-backed persistence for [AppConfig]. Exposes a [configFlow] (always emitting sanitized
 * values) and a transactional [update]. The pipeline collects [configFlow] into a single volatile
 * reference; Settings UI calls [update].
 */
class SettingsRepository(context: Context) {

    private val dataStore = context.applicationContext.appDataStore

    val configFlow: Flow<AppConfig> = dataStore.data
        .catch { e ->
            // Any read/parse failure (IO or corrupted prefs) → fall back to defaults rather than crash.
            Timber.tag(Tags.CONFIG).w(e, "Failed to read settings, using defaults")
            emit(emptyPreferences())
        }
        .map { it.toAppConfig().sanitized() }

    suspend fun update(transform: (AppConfig) -> AppConfig) {
        dataStore.edit { prefs ->
            val next = transform(prefs.toAppConfig()).sanitized()
            next.writeTo(prefs)
        }
    }

    suspend fun resetToDefaults() = update { AppConfig.DEFAULT }

    private object Keys {
        val MOUNT_HEIGHT = floatPreferencesKey("mount_height_m")
        val MAX_LIFT = floatPreferencesKey("max_lift_range_m")
        val MIN_LIFT = floatPreferencesKey("min_lift_range_m")
        val ROT_OVERRIDE = intPreferencesKey("rotation_override_deg")
        val DETECTOR = stringPreferencesKey("detector_mode")
        val ROI_TOP = floatPreferencesKey("roi_top_fraction")
        val SEG_THRESHOLD = floatPreferencesKey("seg_threshold")
        val STRIDE = intPreferencesKey("inference_stride")
        val MODEL_ASSET = stringPreferencesKey("tflite_model_asset")
        val IN_W = intPreferencesKey("tflite_input_w")
        val IN_H = intPreferencesKey("tflite_input_h")
        val NORM_MEAN = floatPreferencesKey("norm_mean")
        val NORM_STD = floatPreferencesKey("norm_std")
        val CELL_SIZE = floatPreferencesKey("grid_cell_size_m")
        val MAX_CELLS = intPreferencesKey("max_cells")
        val MAX_SPEED = floatPreferencesKey("max_speed_mps")
        val FOLLOW = booleanPreferencesKey("follow_by_default")
        val AUTO_ENABLED = booleanPreferencesKey("auto_startstop_enabled")
        val AUTO_START_SPEED = floatPreferencesKey("auto_start_speed_mps")
        val AUTO_STOP_SPEED = floatPreferencesKey("auto_stop_speed_mps")
        val AUTO_STOP_DELAY = androidx.datastore.preferences.core.longPreferencesKey("auto_stop_delay_ms")
        val OVERLAY_MODE = stringPreferencesKey("overlay_mode")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
    }

    private fun Preferences.toAppConfig(): AppConfig {
        val d = AppConfig.DEFAULT
        return AppConfig(
            mountHeightM = this[Keys.MOUNT_HEIGHT] ?: d.mountHeightM,
            maxLiftRangeM = this[Keys.MAX_LIFT] ?: d.maxLiftRangeM,
            minLiftRangeM = this[Keys.MIN_LIFT] ?: d.minLiftRangeM,
            rotationOverrideDeg = this[Keys.ROT_OVERRIDE] ?: d.rotationOverrideDeg,
            detectorMode = DetectorMode.fromName(this[Keys.DETECTOR]),
            roiTopFraction = this[Keys.ROI_TOP] ?: d.roiTopFraction,
            segThreshold = this[Keys.SEG_THRESHOLD] ?: d.segThreshold,
            inferenceStride = this[Keys.STRIDE] ?: d.inferenceStride,
            tfliteModelAsset = this[Keys.MODEL_ASSET] ?: d.tfliteModelAsset,
            tfliteInputWidth = this[Keys.IN_W] ?: d.tfliteInputWidth,
            tfliteInputHeight = this[Keys.IN_H] ?: d.tfliteInputHeight,
            normMean = this[Keys.NORM_MEAN] ?: d.normMean,
            normStd = this[Keys.NORM_STD] ?: d.normStd,
            gridCellSizeM = this[Keys.CELL_SIZE] ?: d.gridCellSizeM,
            maxCells = this[Keys.MAX_CELLS] ?: d.maxCells,
            maxSpeedMps = this[Keys.MAX_SPEED] ?: d.maxSpeedMps,
            autoStartStopEnabled = this[Keys.AUTO_ENABLED] ?: d.autoStartStopEnabled,
            autoStartSpeedMps = this[Keys.AUTO_START_SPEED] ?: d.autoStartSpeedMps,
            autoStopSpeedMps = this[Keys.AUTO_STOP_SPEED] ?: d.autoStopSpeedMps,
            autoStopDelayMs = this[Keys.AUTO_STOP_DELAY] ?: d.autoStopDelayMs,
            followByDefault = this[Keys.FOLLOW] ?: d.followByDefault,
            overlayMode = this[Keys.OVERLAY_MODE] ?: d.overlayMode,
            overlayOpacity = this[Keys.OVERLAY_OPACITY] ?: d.overlayOpacity,
        )
    }

    private fun AppConfig.writeTo(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs[Keys.MOUNT_HEIGHT] = mountHeightM
        prefs[Keys.MAX_LIFT] = maxLiftRangeM
        prefs[Keys.MIN_LIFT] = minLiftRangeM
        prefs[Keys.ROT_OVERRIDE] = rotationOverrideDeg
        prefs[Keys.DETECTOR] = detectorMode.name
        prefs[Keys.ROI_TOP] = roiTopFraction
        prefs[Keys.SEG_THRESHOLD] = segThreshold
        prefs[Keys.STRIDE] = inferenceStride
        prefs[Keys.MODEL_ASSET] = tfliteModelAsset
        prefs[Keys.IN_W] = tfliteInputWidth
        prefs[Keys.IN_H] = tfliteInputHeight
        prefs[Keys.NORM_MEAN] = normMean
        prefs[Keys.NORM_STD] = normStd
        prefs[Keys.CELL_SIZE] = gridCellSizeM
        prefs[Keys.MAX_CELLS] = maxCells
        prefs[Keys.MAX_SPEED] = maxSpeedMps
        prefs[Keys.AUTO_ENABLED] = autoStartStopEnabled
        prefs[Keys.AUTO_START_SPEED] = autoStartSpeedMps
        prefs[Keys.AUTO_STOP_SPEED] = autoStopSpeedMps
        prefs[Keys.AUTO_STOP_DELAY] = autoStopDelayMs
        prefs[Keys.FOLLOW] = followByDefault
        prefs[Keys.OVERLAY_MODE] = overlayMode
        prefs[Keys.OVERLAY_OPACITY] = overlayOpacity
    }
}
