package com.lanyx.mapper.pipeline

import android.content.Context
import com.google.ar.core.Frame
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.geometry.GroundPlane
import com.lanyx.mapper.geometry.ImageTransform
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.map.Trajectory
import com.lanyx.mapper.geo.GeoCorrespondence
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.pose.PoseProvider
import com.lanyx.mapper.pose.TrackState
import com.lanyx.mapper.record.ClipRecorder
import com.lanyx.mapper.record.ClipReplayer
import com.lanyx.mapper.util.FpsCounter
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import timber.log.Timber
import java.io.File
import kotlin.math.sqrt

/**
 * Owns the per-frame capture path on the GL thread and the shared model read by the UI.
 *
 * GL thread → [onArFrame]: read same-frame pose/intrinsics, update trajectory + ground plane + speed,
 * and (gated by stride/tracking) acquire the CPU image, copy it, and publish to the worker.
 * Inference + lifting + accumulation happen on the [InferenceWorker]. The UI reads [laneMap],
 * [trajectory], counters and the volatile status fields.
 *
 * Lifecycle: [start] (after the GL thread is running) creates a fresh slot+worker; [stop] (after the
 * GL thread is paused) tears them down in the safe order. [laneMap]/[trajectory] persist across
 * pause/resume; [onSessionReset] clears ground (and may clear the map) when the ARCore world frame
 * is recreated.
 */
class CaptureCoordinator(
    private val appContext: Context,
    private val poseProvider: PoseProvider,
    initialConfig: AppConfig,
) : com.lanyx.mapper.map.MapSource {

    /** Auto start/stop arbitration: AUTO follows speed; a manual press latches MANUAL_* until re-armed. */
    enum class AutoState { AUTO, MANUAL_FORCE_ON, MANUAL_FORCE_OFF }

    /** Segmentation overlay visibility, cycled by the SEG button (read by the GL renderer). */
    enum class OverlayMode {
        HIDDEN, VISIBLE, FULLSCREEN;

        companion object {
            fun fromName(name: String?): OverlayMode = entries.firstOrNull { it.name == name } ?: VISIBLE
        }
    }

    @Volatile var overlayMode: OverlayMode = OverlayMode.VISIBLE

    /** Overlay opacity in VISIBLE mode (FULLSCREEN derives a bolder value); seeded from config. */
    @Volatile var overlayOpacity: Float = 0.82f

    private var overlaySeeded = false

    fun cycleOverlayMode(): OverlayMode {
        overlayMode = when (overlayMode) {
            OverlayMode.HIDDEN -> OverlayMode.VISIBLE
            OverlayMode.VISIBLE -> OverlayMode.FULLSCREEN
            OverlayMode.FULLSCREEN -> OverlayMode.HIDDEN
        }
        return overlayMode
    }

    // --- Shared model (read by UI / export) ---
    override val laneMap = LaneMap(initialConfig.gridCellSizeM, initialConfig.maxCells)
    override val trajectory = Trajectory()
    val counters = RejectCounters()
    val groundPlane = GroundPlane()
    val maskBus = MaskBus()
    val renderFps = FpsCounter()
    val inferenceFps = FpsCounter()
    val recorder = ClipRecorder(appContext)

    @Volatile var config: AppConfig = initialConfig
        private set

    @Volatile var mappingActive: Boolean = false
    @Volatile var trackState: TrackState = TrackState.STOPPED; private set
    @Volatile var speedMps: Float = 0f; private set

    @Volatile override var hasPose: Boolean = false; private set
    @Volatile override var poseX: Float = 0f; private set
    @Volatile override var poseZ: Float = 0f; private set
    @Volatile override var forwardX: Float = 0f; private set
    @Volatile override var forwardZ: Float = -1f; private set

    val groundReady: Boolean get() = groundPlane.isReady
    val cellCount: Int get() = laneMap.size
    val inferenceLatencyMs: Float get() = worker?.lastLatencyMs ?: 0f
    val detectorName: String get() = worker?.detectorName ?: "—"
    val tfliteUnavailable: Boolean get() = worker?.tfliteUnavailable ?: false
    val segForegroundCount: Int get() = worker?.segForegroundCount ?: 0
    val segCoveragePct: Float get() = worker?.segCoveragePct ?: 0f

    /** GPS anchor restored from a saved session; used by export when live GPS has no fix yet. */
    @Volatile var restoredAnchor: com.lanyx.mapper.location.GpsFix? = null
        private set

    /** Most recent CPU-image intrinsics (for export metadata). */
    @Volatile var lastIntrinsics: CameraIntrinsicsModel? = null
        private set

    // --- Orientation inputs (set by the AR/UI layer) ---
    @Volatile private var sensorOrientationDeg: Int = 90
    @Volatile private var displayRotationDeg: Int = 0

    // --- Internals ---
    private val pool = BufferPool(capacity = 2)
    private var slot: LatestFrameSlot? = null
    private var worker: InferenceWorker? = null
    private var scope: CoroutineScope? = null

    private var frameCounter: Long = 0
    private val lastTranslation = FloatArray(3)
    private var lastTimestampNs: Long = -1
    private val fwd = FloatArray(3)

    // Auto start/stop state.
    @Volatile private var autoState = AutoState.AUTO
    @Volatile private var suspendAuto = false
    private var lowSpeedSinceNs = -1L

    // GPS-track georeferencing: latest fix (set by the UI) + a buffer of (localPos, fix) correspondences.
    @Volatile var lastGpsFix: GpsFix? = null
    private val geoCorr = ArrayList<GeoCorrespondence>()
    private var lastCorrFixTs = -1L
    private val lastCorrPos = FloatArray(2)
    private var hasCorr = false

    fun setSensorOrientation(deg: Int) { sensorOrientationDeg = ((deg % 360) + 360) % 360 }
    fun setDisplayRotation(deg: Int) { displayRotationDeg = ((deg % 360) + 360) % 360 }

    fun start() {
        if (worker != null) return
        val newSlot = LatestFrameSlot()
        // Log (don't crash the app on) any unexpected worker-coroutine failure.
        val handler = CoroutineExceptionHandler { _, e ->
            Timber.tag(Tags.PIPE).e(e, "Inference worker coroutine failed")
        }
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val w = InferenceWorker(
            appContext = appContext,
            slot = newSlot,
            pool = pool,
            map = laneMap,
            groundPlane = groundPlane,
            counters = counters,
            maskBus = maskBus,
            inferenceFps = inferenceFps,
            configProvider = { config },
            accumulateEnabled = { mappingActive },
        )
        slot = newSlot
        scope = s
        worker = w
        w.start(s)
        Timber.tag(Tags.PIPE).i("CaptureCoordinator started")
    }

    /**
     * Full teardown — call from Activity.onDestroy, NOT onPause. The worker is kept alive across
     * pause/resume (the GL thread pause already halts frame submission, so the worker just idles),
     * which avoids blocking the main thread on every pause and makes resume instant.
     */
    suspend fun shutdown() {
        recorder.stop()
        recorder.release()
        worker?.stop()
        scope?.cancel()
        pool.clear()
        worker = null
        slot = null
        scope = null
        lastTimestampNs = -1
        trackState = TrackState.STOPPED
        Timber.tag(Tags.PIPE).i("CaptureCoordinator shut down")
    }

    /** Called when the ARCore session (world frame) is recreated. */
    fun onSessionReset(clearMap: Boolean) {
        groundPlane.reset()
        poseProvider.reset()
        lastTimestampNs = -1
        if (clearMap) {
            laneMap.clear()
            trajectory.clear()
            counters.reset()
            clearGeo()
        }
        Timber.tag(Tags.PIPE).i("Session reset (clearMap=$clearMap)")
    }

    fun clearMap() {
        laneMap.clear()
        trajectory.clear()
        counters.reset()
        maskBus.clear()
        clearGeo()
        restoredAnchor = null
        Timber.tag(Tags.MAP).i("Map cleared")
    }

    /** GL thread: capture a (localPos, GPS-fix) correspondence when newer, accurate, and ≥5 m moved. */
    private fun maybeCaptureGeo(poseX: Float, poseZ: Float) {
        val fix = lastGpsFix ?: return
        if (fix.accuracyM > 10f || fix.timestampMs <= lastCorrFixTs) return
        if (hasCorr) {
            val dx = poseX - lastCorrPos[0]; val dz = poseZ - lastCorrPos[1]
            if (sqrt((dx * dx + dz * dz).toDouble()) < 5.0) return
        }
        synchronized(geoCorr) {
            if (geoCorr.size < 2000) geoCorr.add(GeoCorrespondence(poseX, poseZ, fix))
        }
        lastCorrFixTs = fix.timestampMs
        lastCorrPos[0] = poseX; lastCorrPos[1] = poseZ
        hasCorr = true
    }

    private fun clearGeo() {
        synchronized(geoCorr) { geoCorr.clear() }
        lastCorrFixTs = -1
        hasCorr = false
    }

    /** Snapshot of captured georeferencing correspondences (for export). */
    fun geoCorrespondences(): List<GeoCorrespondence> = synchronized(geoCorr) { ArrayList(geoCorr) }

    // --- Record & replay ---
    val isRecording: Boolean get() = recorder.isRecording
    val recordedFrames: Long get() = recorder.recordedFrames
    val droppedRecordFrames: Long get() = recorder.droppedFrames

    fun startRecording(): File? = recorder.start()
    suspend fun stopRecording(): File? = recorder.stop()
    fun listClips(): List<File> = recorder.listClips()

    /**
     * Replay a recorded clip into the live map using the CURRENT config (clears the map first). Runs
     * the same processing path as live capture. Call off the main thread.
     */
    suspend fun replayClip(file: File, onProgress: (Int) -> Unit): Int {
        clearMap()
        groundPlane.reset()
        return ClipReplayer.replay(
            appContext, file, laneMap, trajectory, counters, config, onProgress = onProgress,
        )
    }

    /** Restore a previously saved session into the live model. Call before [start]/mapping. */
    fun restoreSession(
        cellIx: IntArray,
        cellIz: IntArray,
        cellWhiteWeight: FloatArray,
        cellYellowWeight: FloatArray,
        traj: FloatArray,
        anchor: com.lanyx.mapper.location.GpsFix?,
    ) {
        laneMap.clear()
        val now = System.currentTimeMillis()
        val n = minOf(cellIx.size, cellIz.size, cellWhiteWeight.size, cellYellowWeight.size)
        for (i in 0 until n) {
            laneMap.restoreCell(cellIx[i], cellIz[i], cellWhiteWeight[i], cellYellowWeight[i], now)
        }
        trajectory.restore(traj)
        restoredAnchor = anchor
        Timber.tag(Tags.PIPE).i("Session restored: $n cells, ${traj.size / 2} traj pts")
    }

    fun updateConfig(newConfig: AppConfig) {
        val old = config
        config = newConfig
        laneMap.cellSizeM = newConfig.gridCellSizeM
        laneMap.maxCells = newConfig.maxCells
        // Re-arm auto-mode when the user turns it on in Settings (clears any manual latch).
        if (newConfig.autoStartStopEnabled && !old.autoStartStopEnabled) autoState = AutoState.AUTO
        // Opacity updates live; overlay mode is seeded once (the SEG button owns it after that).
        overlayOpacity = newConfig.overlayOpacity
        if (!overlaySeeded) {
            overlayMode = OverlayMode.fromName(newConfig.overlayMode)
            overlaySeeded = true
        }
        val detectorChanged = old.detectorMode != newConfig.detectorMode ||
            old.tfliteModelAsset != newConfig.tfliteModelAsset ||
            old.tfliteInputWidth != newConfig.tfliteInputWidth ||
            old.tfliteInputHeight != newConfig.tfliteInputHeight ||
            old.normMean != newConfig.normMean ||
            old.normStd != newConfig.normStd
        if (detectorChanged) worker?.markDetectorDirty()
    }

    /**
     * Called once per GL frame, on the GL thread, after `session.update()`. [frame] must be the
     * current frame; pose/intrinsics/image are all read from it coherently.
     */
    fun onArFrame(frame: Frame) {
        renderFps.tick()
        val snapshot = poseProvider.acquire(frame)
        trackState = snapshot.trackState

        if (snapshot.trackState != TrackState.TRACKING) {
            groundPlane.onTrackingInterrupted()
            counters.notTracking.incrementAndGet()
            speedMps = 0f
            lastTimestampNs = -1
            return
        }

        val pose = snapshot.pose
        groundPlane.onTrackingFrame(pose.ty)
        trajectory.add(pose.tx, pose.tz)
        maybeCaptureGeo(pose.tx, pose.tz)

        // Ego marker state.
        pose.forwardWorld(fwd)
        poseX = pose.tx; poseZ = pose.tz
        forwardX = fwd[0]; forwardZ = fwd[2]
        hasPose = true

        // Speed from HORIZONTAL pose deltas only (ignore Y so vertical VIO jitter / re-init spikes
        // don't spuriously trip the accumulation speed gate).
        val ts = snapshot.timestampNs
        if (lastTimestampNs > 0) {
            val dt = (ts - lastTimestampNs) / 1_000_000_000.0
            if (dt > 0.0 && dt < 1.0) {
                val dx = pose.tx - lastTranslation[0]
                val dz = pose.tz - lastTranslation[2]
                speedMps = (sqrt((dx * dx + dz * dz).toDouble()) / dt).toFloat()
            }
        }
        lastTranslation[0] = pose.tx; lastTranslation[1] = pose.ty; lastTranslation[2] = pose.tz
        lastTimestampNs = ts

        val cfg = config
        applyAutoStartStop(cfg, ts)

        // Inference stride gate.
        val doInfer = (frameCounter++ % cfg.inferenceStride.toLong()) == 0L
        if (doInfer) submitFrame(frame, snapshot.timestampNs, pose, cfg)
    }

    /**
     * Auto start/stop by speed, with hysteresis on the AR frame clock. Only acts in [AutoState.AUTO]
     * (a manual START/PAUSE latches MANUAL_* until auto is re-enabled in Settings) and never while a
     * modal dialog is up ([suspendAuto]).
     */
    private fun applyAutoStartStop(cfg: AppConfig, ts: Long) {
        if (!cfg.autoStartStopEnabled || autoState != AutoState.AUTO || suspendAuto || !groundPlane.isReady) {
            lowSpeedSinceNs = -1
            return
        }
        if (!mappingActive) {
            if (speedMps > cfg.autoStartSpeedMps) {
                mappingActive = true
                lowSpeedSinceNs = -1
                Timber.tag(Tags.PIPE).i("Auto-start (speed %.1f m/s)".format(speedMps))
            }
        } else {
            if (speedMps < cfg.autoStopSpeedMps) {
                if (lowSpeedSinceNs < 0) {
                    lowSpeedSinceNs = ts
                } else if (ts - lowSpeedSinceNs > cfg.autoStopDelayMs * 1_000_000L) {
                    mappingActive = false
                    lowSpeedSinceNs = -1
                    Timber.tag(Tags.PIPE).i("Auto-pause (stopped)")
                }
            } else {
                lowSpeedSinceNs = -1
            }
        }
    }

    /** Manual START/PAUSE press: set mapping and latch manual override (auto won't fight it). */
    fun setManualMapping(active: Boolean) {
        mappingActive = active
        autoState = if (active) AutoState.MANUAL_FORCE_ON else AutoState.MANUAL_FORCE_OFF
        lowSpeedSinceNs = -1
    }

    /** Block auto transitions while a modal dialog (resume / sweep) is showing. */
    fun setAutoSuspended(suspended: Boolean) { suspendAuto = suspended }

    private fun submitFrame(
        frame: Frame,
        timestampNs: Long,
        pose: com.lanyx.mapper.pose.PoseSample,
        cfg: AppConfig,
    ) {
        val activeSlot = slot ?: return
        val image = try {
            frame.acquireCameraImage()
        } catch (e: NotYetAvailableException) {
            return // image not ready yet — normal during init
        } catch (e: DeadlineExceededException) {
            Timber.tag(Tags.PIPE).w("acquireCameraImage deadline exceeded")
            return
        } catch (e: ResourceExhaustedException) {
            Timber.tag(Tags.PIPE).w("acquireCameraImage resource exhausted")
            return
        } catch (e: Exception) {
            Timber.tag(Tags.PIPE).w(e, "acquireCameraImage failed")
            return
        }

        var dst: java.nio.ByteBuffer? = null
        try {
            val ci = frame.camera.imageIntrinsics
            val f = ci.focalLength
            val pp = ci.principalPoint
            val dim = ci.imageDimensions
            val intrinsics = CameraIntrinsicsModel(f[0], f[1], pp[0], pp[1], dim[0], dim[1])
            lastIntrinsics = intrinsics

            val rotationDeg = ImageTransform.rotationFor(
                sensorOrientationDeg, displayRotationDeg, cfg.rotationOverrideDeg,
            )

            val planes = image.planes
            val yb = planes[0].buffer
            val ub = planes[1].buffer
            val vb = planes[2].buffer
            val yLen = yb.remaining()
            val uLen = ub.remaining()
            val vLen = vb.remaining()
            val total = yLen + uLen + vLen

            val buffer = pool.obtain(total)
            dst = buffer
            buffer.clear()
            buffer.put(yb)
            val uOffset = yLen
            buffer.put(ub)
            val vOffset = yLen + uLen
            buffer.put(vb)

            val packet = FramePacket(
                buffer = buffer,
                yOffset = 0, yRowStride = planes[0].rowStride, yPixelStride = planes[0].pixelStride,
                uOffset = uOffset, uRowStride = planes[1].rowStride, uPixelStride = planes[1].pixelStride,
                vOffset = vOffset, vRowStride = planes[2].rowStride, vPixelStride = planes[2].pixelStride,
                bufferLen = total,
                sensorW = image.width, sensorH = image.height,
                intrinsics = intrinsics,
                pose = pose,
                trackState = TrackState.TRACKING,
                rotationDeg = rotationDeg,
                speedMps = speedMps,
                timestampNs = timestampNs,
                frameIndex = frameCounter,
            )
            // Record (copies bytes immediately) before the buffer is handed off / recycled.
            if (recorder.isRecording) recorder.recordFrame(packet)
            dst = null // ownership transferred to the packet/slot
            val displaced = activeSlot.publish(packet)
            if (displaced != null) {
                counters.droppedBusy.incrementAndGet()
                pool.recycle(displaced.buffer)
            }
        } catch (e: Exception) {
            Timber.tag(Tags.PIPE).e(e, "Frame submit failed")
            dst?.let { pool.recycle(it) }
        } finally {
            image.close()
        }
    }
}
