package com.lanyx.mapper.ui

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.lanyx.mapper.util.Tags
import timber.log.Timber

/**
 * Watches device thermal status (API 29+) and reports a recommended inference-stride multiplier so a
 * dash phone in the sun running camera + GL + inference can shed load before it throttles hard.
 * No-op below API 29.
 */
class ThermalMonitor(
    private val context: Context,
    private val onMultiplier: (Int) -> Unit,
) {
    private val powerManager =
        context.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val listener: PowerManager.OnThermalStatusChangedListener? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager.OnThermalStatusChangedListener { status ->
                val mult = multiplierFor(status)
                Timber.tag(Tags.APP).i("Thermal status=$status -> stride x$mult")
                onMultiplier(mult)
            }
        } else null

    fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && listener != null) {
            powerManager.addThermalStatusListener(ContextCompat.getMainExecutor(context), listener)
            onMultiplier(multiplierFor(powerManager.currentThermalStatus))
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && listener != null) {
            powerManager.removeThermalStatusListener(listener)
        }
    }

    private fun multiplierFor(status: Int): Int = when {
        status >= PowerManager.THERMAL_STATUS_SEVERE -> 3
        status >= PowerManager.THERMAL_STATUS_MODERATE -> 2
        else -> 1
    }
}
