package com.lanyx.mapper.tune

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.config.DetectorMode
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.map.Trajectory
import com.lanyx.mapper.pipeline.RejectCounters
import com.lanyx.mapper.record.ClipReplayer
import com.lanyx.mapper.util.Tags
import com.lanyx.mapper.vector.LaneVectorizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber
import java.io.File

/**
 * Offline tuning: replay one recorded clip across a small grid of detector/lift settings (CLASSICAL,
 * v1), score each by how "lane-like" the resulting map is, and rank them. Each variant runs in a fully
 * isolated temp map; replay is deterministic (frame-index clock) and frame-strided to cut time. The
 * caller applies the winning config; nothing is auto-applied.
 */
object ParameterSweep {

    data class Variant(val segThreshold: Float, val roiTopFraction: Float, val maxLiftRangeM: Float) {
        fun label(): String = "seg=%.2f roi=%.2f range=%.0f".format(segThreshold, roiTopFraction, maxLiftRangeM)
    }

    data class SweepEntry(
        val variant: Variant,
        val cellCount: Int,
        val laneLengthM: Float,
        val explainedCells: Int,
        val score: Float,
        val disqualified: Boolean,
    )

    suspend fun run(
        context: Context,
        clip: File,
        base: AppConfig,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<SweepEntry> {
        val variants = buildList {
            for (s in SEG) for (r in ROI) for (rng in RANGE) add(Variant(s, r, rng))
        }
        data class Raw(val v: Variant, val cellCount: Int, val length: Float, val explained: Int)
        val raw = ArrayList<Raw>(variants.size)

        variants.forEachIndexed { idx, v ->
            currentCoroutineContext().ensureActive()
            val cfg = base.copy(
                detectorMode = DetectorMode.CLASSICAL, // v1: sweep only classical params
                segThreshold = v.segThreshold,
                roiTopFraction = v.roiTopFraction,
                maxLiftRangeM = v.maxLiftRangeM,
            )
            val map = LaneMap(cfg.gridCellSizeM, cfg.maxCells)
            ClipReplayer.replay(
                context, clip, map, Trajectory(), RejectCounters(), cfg,
                frameStride = FRAME_STRIDE, nowProvider = { it }, onProgress = {},
            )
            val vr = LaneVectorizer().vectorize(map)
            raw.add(Raw(v, map.size, vr.totalLengthM, vr.explainedCells))
            onProgress(idx + 1, variants.size)
        }

        // Coverage floor: a variant that maps almost nothing can't win even if perfectly linear.
        val counts = raw.map { it.cellCount }.sorted()
        val median = if (counts.isEmpty()) 0 else counts[counts.size / 2]
        val floor = maxOf(ABS_CELL_FLOOR, (median * MEDIAN_ALPHA).toInt())

        val entries = raw.map { r ->
            SweepEntry(
                variant = r.v,
                cellCount = r.cellCount,
                laneLengthM = r.length,
                explainedCells = r.explained,
                score = scoreOf(r.cellCount, r.length, r.explained),
                disqualified = r.cellCount < floor,
            )
        }
        val ranked = entries.sortedWith(compareBy({ it.disqualified }, { -it.score }))
        Timber.tag(Tags.APP).i("Sweep done: ${ranked.size} variants, best=${ranked.firstOrNull()?.variant?.label()}")
        return ranked
    }

    /** Reward organized line length, penalize stray (unexplained) cells via a ratio (not subtraction). */
    fun scoreOf(cellCount: Int, laneLengthM: Float, explainedCells: Int): Float {
        val unexplained = (cellCount - explainedCells).coerceAtLeast(0)
        return laneLengthM / (1f + unexplained)
    }

    private val SEG = floatArrayOf(0.40f, 0.55f, 0.70f)
    private val ROI = floatArrayOf(0.45f, 0.60f)
    private val RANGE = floatArrayOf(15f, 25f) // → 12 variants
    private const val FRAME_STRIDE = 2
    private const val ABS_CELL_FLOOR = 200
    private const val MEDIAN_ALPHA = 0.25f
}
