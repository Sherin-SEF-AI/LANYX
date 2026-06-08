package com.lanyx.mapper.pipeline

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.geometry.GroundPlane
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.util.FpsCounter
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.Executors

/**
 * The single live inference worker. Pulls the latest frame from [LatestFrameSlot], runs it through
 * the shared [FrameProcessor] (detect → lift → accumulate), publishes the mask for the overlay, and
 * recycles the buffer. Runs on one dedicated thread; never blocks the GL thread.
 */
class InferenceWorker(
    appContext: Context,
    private val slot: LatestFrameSlot,
    private val pool: BufferPool,
    map: LaneMap,
    groundPlane: GroundPlane,
    counters: RejectCounters,
    private val maskBus: MaskBus,
    private val inferenceFps: FpsCounter,
    private val configProvider: () -> AppConfig,
    private val accumulateEnabled: () -> Boolean,
) {
    private val dispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "lanyx-inference") }.asCoroutineDispatcher()
    private var job: Job? = null

    private val processor = FrameProcessor(appContext, map, groundPlane, counters)

    @Volatile var lastLatencyMs: Float = 0f; private set
    val detectorName: String get() = processor.detectorName
    val tfliteUnavailable: Boolean get() = processor.tfliteUnavailable
    val segForegroundCount: Int get() = processor.lastForegroundCount
    val segCoveragePct: Float get() = processor.lastCoveragePct

    fun start(scope: CoroutineScope) {
        job = scope.launch(dispatcher) { loop() }
    }

    fun markDetectorDirty() = processor.markDetectorDirty()

    private suspend fun loop() {
        Timber.tag(Tags.PIPE).i("Inference worker started")
        while (true) {
            val packet = slot.take() ?: break
            try {
                lastLatencyMs = processor.process(
                    packet, configProvider(), accumulateEnabled(), System.currentTimeMillis(),
                )
                processor.currentMask?.let {
                    maskBus.publish(it, packet.sensorW, packet.sensorH, packet.rotationDeg)
                }
                inferenceFps.tick()
            } catch (e: Exception) {
                Timber.tag(Tags.PIPE).e(e, "Inference frame failed (continuing)")
            } finally {
                pool.recycle(packet.buffer)
            }
        }
        Timber.tag(Tags.PIPE).i("Inference worker stopped")
    }

    /** Shutdown in the safe order: close → join (timeout→cancel) → drain → free → release native. */
    suspend fun stop() {
        slot.close()
        val j = job
        if (j != null) {
            val joined = withTimeoutOrNull(2_000) { j.join(); true }
            if (joined == null) {
                Timber.tag(Tags.PIPE).w("Inference worker join timed out; cancelling")
                j.cancelAndJoin()
            }
        }
        slot.drain()?.let { pool.recycle(it.buffer) }
        processor.close()
        dispatcher.close()
    }
}
