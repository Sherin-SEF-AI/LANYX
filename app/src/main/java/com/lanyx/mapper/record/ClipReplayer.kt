package com.lanyx.mapper.record

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.geometry.GroundPlane
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.map.Trajectory
import com.lanyx.mapper.pipeline.FrameProcessor
import com.lanyx.mapper.pipeline.RejectCounters
import com.lanyx.mapper.pose.TrackState
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Replays a recorded clip through the SAME [FrameProcessor] used live, accumulating into [map] (and
 * rebuilding [trajectory]) using the current [config]. This is the offline tuning loop: change
 * settings → replay → compare, without re-driving. Call from a background dispatcher; it is
 * cooperatively cancellable.
 */
object ClipReplayer {

    /**
     * @param frameStride process every Nth frame (1 = all). All frames are still read (the stream
     *   can't seek) but inference runs only on selected frames — used by the sweep to cut time.
     * @param nowProvider supplies the `lastSeen` clock per frame index. Default = wall-clock (live
     *   replay); the sweep passes a deterministic `{ it }` so results don't depend on real time.
     * @return number of frames processed (not just read).
     */
    suspend fun replay(
        context: Context,
        file: File,
        map: LaneMap,
        trajectory: Trajectory,
        counters: RejectCounters,
        config: AppConfig,
        frameStride: Int = 1,
        nowProvider: (Long) -> Long = { System.currentTimeMillis() },
        onProgress: (done: Int) -> Unit,
    ): Int {
        val ground = GroundPlane()
        val processor = FrameProcessor(context, map, ground, counters)
        val stride = frameStride.coerceAtLeast(1)
        var processed = 0
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            val header = ClipCodec.readHeader(input)
            if (header == null) {
                Timber.tag(Tags.APP).w("Replay: not a valid clip: ${file.name}")
                return 0
            }
            var i = 0L
            while (true) {
                currentCoroutineContext().ensureActive() // cancellable
                val packet = ClipCodec.readFrame(input, header, i) ?: break
                if (packet.trackState == TrackState.TRACKING) {
                    ground.onTrackingFrame(packet.pose.ty)
                    trajectory.add(packet.pose.tx, packet.pose.tz)
                }
                if (i % stride == 0L) {
                    processor.process(packet, config, accumulate = true, nowMs = nowProvider(i))
                    processed++
                    if (processed % PROGRESS_EVERY == 0) onProgress(processed)
                }
                i++
            }
        }
        processor.close()
        onProgress(processed)
        Timber.tag(Tags.APP).i("Replay finished: ${file.name} ($processed processed)")
        return processed
    }

    private const val PROGRESS_EVERY = 15
}
