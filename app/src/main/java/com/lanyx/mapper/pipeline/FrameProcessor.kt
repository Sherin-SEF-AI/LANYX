package com.lanyx.mapper.pipeline

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.config.DetectorMode
import com.lanyx.mapper.detect.BinaryMask
import com.lanyx.mapper.detect.LaneDetector
import com.lanyx.mapper.detect.LaneDetectorFactory
import com.lanyx.mapper.detect.YuvToRgb
import com.lanyx.mapper.geometry.GroundPlane
import com.lanyx.mapper.geometry.ImageTransform
import com.lanyx.mapper.geometry.LiftReject
import com.lanyx.mapper.geometry.Lifter
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.pose.TrackState
import com.lanyx.mapper.util.Tags
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The single per-frame processing pipeline: YUV→RGB (display-up) → [LaneDetector] → subsample
 * foreground → lift to ground → accumulate into the [LaneMap]. Extracted so that **live capture**
 * (via [InferenceWorker]) and **offline replay** (via [ClipReplayer]) run the EXACT same code path —
 * so tuning on a recorded clip matches reality.
 *
 * Not thread-safe; each user (the worker, a replay) owns its own instance bound to a target map.
 */
class FrameProcessor(
    private val appContext: Context,
    private val map: LaneMap,
    private val groundPlane: GroundPlane,
    private val counters: RejectCounters,
) {
    private val lifter = Lifter()
    private val detectorDirty = AtomicBoolean(true)
    private var detector: LaneDetector? = null

    private var rgb = IntArray(0)
    private var mask: BinaryMask? = null      // raw full-frame segmentation (for the overlay)
    private var accMask: BinaryMask? = null   // shape-filtered ROI segmentation (for accumulation)
    private val outXZ = FloatArray(2)

    @Volatile var detectorName: String = "—"; private set
    @Volatile var tfliteUnavailable: Boolean = false; private set

    /** Detected foreground pixels and their % of the ROI on the last processed frame (for the HUD). */
    @Volatile var lastForegroundCount: Int = 0; private set
    @Volatile var lastCoveragePct: Float = 0f; private set

    /** The mask from the most recent [process] (for the live overlay). */
    val currentMask: BinaryMask? get() = mask

    fun markDetectorDirty() = detectorDirty.set(true)

    /**
     * Process one frame. Accumulates into the map only when [accumulate] is true, the frame is
     * TRACKING, the ground plane is ready, and the speed gate passes. Returns the processing latency
     * in ms.
     */
    fun process(packet: FramePacket, cfg: AppConfig, accumulate: Boolean, nowMs: Long): Float {
        val det = ensureDetector(cfg)
        val procW = det.inputWidth
        val procH = det.inputHeight
        ensureBuffers(procW, procH)
        val m = mask!!

        val transform = ImageTransform(packet.sensorW, packet.sensorH, procW, procH, packet.rotationDeg)

        val t0 = System.nanoTime()
        YuvToRgb.convert(
            packet.buffer,
            packet.yOffset, packet.yRowStride, packet.yPixelStride,
            packet.uOffset, packet.uRowStride, packet.uPixelStride,
            packet.vOffset, packet.vRowStride, packet.vPixelStride,
            packet.sensorW, packet.sensorH,
            transform, rgb,
        )

        // Display pass: RAW full-frame classification (no shape filter) → a complete overlay covering
        // every detected white/yellow pixel across the whole frame.
        det.detect(rgb, m, 0, cfg.segThreshold, applyShapeFilter = false)

        val totalPixels = procW * procH
        lastForegroundCount = m.foregroundCount
        lastCoveragePct = if (totalPixels > 0) 100f * m.foregroundCount / totalPixels else 0f

        val accumRoi = (cfg.roiTopFraction * procH).toInt().coerceIn(0, procH)
        val canAccumulate = accumulate &&
            packet.trackState == TrackState.TRACKING &&
            groundPlane.isReady
        if (canAccumulate && m.foregroundCount > 0) {
            if (packet.speedMps > cfg.maxSpeedMps) {
                counters.tooFast.incrementAndGet()
            } else {
                val yGround = groundPlane.groundY(cfg.mountHeightM)
                if (!yGround.isNaN()) {
                    // Accumulation pass: shape-filtered, ROI-limited → clean lanes for the map.
                    val acc = accMask!!
                    det.detect(rgb, acc, accumRoi, cfg.segThreshold, applyShapeFilter = true)
                    accumulateHits(acc, transform, packet, yGround, cfg, accumRoi, nowMs)
                }
            }
        }
        return (System.nanoTime() - t0) / 1_000_000f
    }

    private fun accumulateHits(
        m: BinaryMask,
        transform: ImageTransform,
        packet: FramePacket,
        yGround: Float,
        cfg: AppConfig,
        roiStartY: Int,
        nowMs: Long,
    ) {
        val w = m.width
        val h = m.height
        var y = roiStartY
        while (y < h) {
            var x = 0
            while (x < w) {
                val cls = m.data[y * w + x].toInt()
                if (cls != 0) {
                    val reject = lifter.lift(
                        x, y, transform, packet.intrinsics, packet.pose,
                        yGround, cfg.minLiftRangeM, cfg.maxLiftRangeM, outXZ,
                    )
                    counters.record(reject)
                    if (reject == LiftReject.NONE) {
                        map.addHit(outXZ[0], outXZ[1], nowMs, cls)
                    }
                }
                x += LIFT_SUBSAMPLE
            }
            y += LIFT_SUBSAMPLE
        }
    }

    private fun ensureDetector(cfg: AppConfig): LaneDetector {
        if (detector == null || detectorDirty.getAndSet(false)) {
            detector?.close()
            val d = LaneDetectorFactory.create(appContext, cfg)
            detector = d
            detectorName = d.name
            tfliteUnavailable = cfg.detectorMode == DetectorMode.TFLITE && !d.name.startsWith("TFLITE")
            mask = null // force resize
            Timber.tag(Tags.PIPE).i("Detector active: ${d.name} (${d.inputWidth}x${d.inputHeight})")
        }
        return detector!!
    }

    private fun ensureBuffers(w: Int, h: Int) {
        val needed = w * h
        if (rgb.size != needed) rgb = IntArray(needed)
        val cur = mask
        if (cur == null || cur.width != w || cur.height != h) {
            mask = BinaryMask(w, h)
            accMask = BinaryMask(w, h)
        }
    }

    fun close() {
        detector?.close()
        detector = null
    }

    companion object {
        /** Subsample stride over the mask when lifting — bounds lifts/frame without losing structure. */
        const val LIFT_SUBSAMPLE = 2
    }
}
