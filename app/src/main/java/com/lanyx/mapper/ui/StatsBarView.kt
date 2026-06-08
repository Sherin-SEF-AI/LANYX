package com.lanyx.mapper.ui

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.pose.TrackState
import java.util.Locale

/** Immutable bundle of everything the stats bar shows; assembled on the UI tick. */
data class StatsSnapshot(
    val trackState: TrackState,
    val groundReady: Boolean,
    val renderFps: Float,
    val inferenceFps: Float,
    val inferenceLatencyMs: Float,
    val detectorName: String,
    val speedMps: Float,
    val mountHeightM: Float,
    val cellCount: Int,
    val segCoveragePct: Float,
    val segForegroundCount: Int,
    val gps: GpsFix?,
    val rejectSummary: String,
)

/** Dense, monospace operational readout. */
class StatsBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : AppCompatTextView(context, attrs, defStyle) {

    fun render(s: StatsSnapshot) {
        val trk = when (s.trackState) {
            TrackState.TRACKING -> "TRACKING"
            TrackState.PAUSED -> "PAUSED"
            TrackState.STOPPED -> "STOPPED"
        }
        val gnd = if (s.groundReady) "OK" else "PENDING"
        val gps = s.gps?.let {
            val quality = if (it.hasGoodAccuracy) "OK" else "POOR"
            String.format(
                Locale.US, "%.5f,%.5f ±%.0fm %s",
                it.latitude, it.longitude, it.accuracyM, quality,
            )
        } ?: "no fix"

        text = buildString {
            append(String.format(Locale.US, "TRK %-8s GND %-7s DET %s\n", trk, gnd, s.detectorName))
            append(String.format(Locale.US, "FPS r%4.1f i%4.1f  LAT %4.0fms\n", s.renderFps, s.inferenceFps, s.inferenceLatencyMs))
            append(String.format(Locale.US, "SEG %4.1f%% (%d px)\n", s.segCoveragePct, s.segForegroundCount))
            append(String.format(Locale.US, "SPD %5.1f m/s  MNT %4.2f m  CELLS %d\n", s.speedMps, s.mountHeightM, s.cellCount))
            append("GPS ").append(gps).append('\n')
            append(s.rejectSummary)
        }
    }
}
