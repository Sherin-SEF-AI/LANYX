package com.lanyx.mapper.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.lanyx.mapper.R
import com.lanyx.mapper.ar.ArSessionController
import com.lanyx.mapper.ar.ArStatus
import com.lanyx.mapper.ar.FrameGeometry
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.databinding.ActivityMainBinding
import com.lanyx.mapper.export.MapExporter
import com.lanyx.mapper.gl.CameraGLRenderer
import com.lanyx.mapper.location.GpsManager
import com.lanyx.mapper.persistence.SessionStore
import com.lanyx.mapper.pipeline.CaptureCoordinator
import com.lanyx.mapper.pose.LocalArCorePoseProvider
import com.lanyx.mapper.pose.TrackState
import com.lanyx.mapper.config.SettingsRepository
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Single Activity orchestrating permissions → ARCore session → GL render → capture pipeline → GPS →
 * UI. See [onResume]/[onPause] for the exact lifecycle ordering.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var coordinator: CaptureCoordinator
    private lateinit var arController: ArSessionController
    private lateinit var renderer: CameraGLRenderer
    private lateinit var gpsManager: GpsManager
    private lateinit var thermalMonitor: ThermalMonitor
    private lateinit var exporter: MapExporter
    private lateinit var sessionStore: SessionStore

    @Volatile private var baseConfig: AppConfig = AppConfig.DEFAULT
    @Volatile private var thermalMultiplier: Int = 1
    private var firstConfig = true
    private var running = false
    private var fatalShown = false
    private var permRequestedOnce = false
    private var trackingLostSinceMs = 0L
    private var lastSavedCellCount = -1
    @Volatile private var replaying = false
    private var serviceStarted = false
    private var lastMappingActive = false

    private var statsJob: Job? = null
    private var invalidateJob: Job? = null
    private var cacheJob: Job? = null
    private var autosaveJob: Job? = null

    private val stopReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
            coordinator.setManualMapping(false)
            reconcileMapping()
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* best-effort; the service runs regardless of the notification being visible */ }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        if (PermissionsHelper.hasCamera(this)) {
            arController.resume(this)
        } else {
            handleCameraDenied()
        }
        if (running && gpsManager.hasLocationPermission()) gpsManager.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        settingsRepository = SettingsRepository(applicationContext)
        coordinator = CaptureCoordinator(applicationContext, LocalArCorePoseProvider(), baseConfig)
        coordinator.setSensorOrientation(FrameGeometry.backCameraSensorOrientation(this))
        exporter = MapExporter(applicationContext)
        gpsManager = GpsManager(applicationContext)
        sessionStore = SessionStore(applicationContext)
        thermalMonitor = ThermalMonitor(applicationContext) { mult ->
            thermalMultiplier = mult
            applyEffectiveConfig()
        }
        arController = ArSessionController(
            onStatus = ::onArStatus,
            onNewSession = { coordinator.onSessionReset(clearMap = true) },
        )

        renderer = CameraGLRenderer(
            context = applicationContext,
            sessionProvider = { arController.session },
            coordinator = coordinator,
            displayRotationProvider = { FrameGeometry.currentDisplayRotation(this) },
        )

        binding.glSurfaceView.apply {
            setEGLContextClientVersion(3)
            setPreserveEGLContextOnPause(true)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        binding.mapView.source = coordinator
        binding.mapView.onFollowChanged = { active -> updateFollowButton(active) }

        wireControls()
        observeSettings()
        maybeOfferResume()

        ContextCompat.registerReceiver(
            this, stopReceiver,
            android.content.IntentFilter(com.lanyx.mapper.service.CaptureService.ACTION_BROADCAST_STOP),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun wireControls() {
        binding.btnStart.setOnClickListener {
            coordinator.setManualMapping(!coordinator.mappingActive) // manual latches over auto
            reconcileMapping()
        }
        binding.btnClear.setOnClickListener {
            coordinator.clearMap()
            sessionStore.delete()
            lastSavedCellCount = 0
            binding.mapView.buildCache(force = true)
        }
        binding.btnFollow.setOnClickListener {
            binding.mapView.followMode = true
            updateFollowButton(true)
        }
        binding.btnExport.setOnClickListener { doExport() }
        binding.btnSettings.setOnClickListener {
            runCatching { startActivity(Intent(this, SettingsActivity::class.java)) }
                .onFailure { Timber.tag(Tags.UI).w(it, "Settings launch failed") }
        }
        binding.btnRetry.setOnClickListener { retryTracking() }
        binding.btnRecord.setOnClickListener { toggleRecording() }
        binding.btnReplay.setOnClickListener { showReplayPicker() }
        binding.btnSweep.setOnClickListener { showSweepPicker() }
        binding.btnSeg.setOnClickListener { cycleSegOverlay() }
        updateStartButton()
        updateFollowButton(binding.mapView.followMode)
        updateRecordButton()
        updateSegButton()
    }

    private fun cycleSegOverlay() {
        val mode = coordinator.cycleOverlayMode()
        updateSegButton()
        lifecycleScope.launch { settingsRepository.update { it.copy(overlayMode = mode.name) } }
        toast(
            getString(
                when (mode) {
                    CaptureCoordinator.OverlayMode.HIDDEN -> R.string.seg_hidden
                    CaptureCoordinator.OverlayMode.VISIBLE -> R.string.seg_visible
                    CaptureCoordinator.OverlayMode.FULLSCREEN -> R.string.seg_fullscreen
                },
            ),
        )
    }

    private fun updateSegButton() {
        val on = coordinator.overlayMode != CaptureCoordinator.OverlayMode.HIDDEN
        val color = ContextCompat.getColor(this, if (on) R.color.accent else R.color.text_primary)
        binding.btnSeg.setTextColor(color)
        binding.btnSeg.setStrokeColorResource(if (on) R.color.accent else R.color.hairline)
    }

    /** Reconcile UI + foreground service to the current mappingActive (called on edges + each tick). */
    private fun reconcileMapping() {
        val active = coordinator.mappingActive
        if (active != lastMappingActive) {
            lastMappingActive = active
            updateStartButton()
        }
        if (running) {
            if (active && !serviceStarted) {
                com.lanyx.mapper.service.CaptureService.start(this, coordinator.cellCount, false)
                serviceStarted = true
            } else if (serviceStarted) {
                com.lanyx.mapper.service.CaptureService.update(this, coordinator.cellCount, !active)
            }
        }
    }

    private fun showSweepPicker() {
        if (replaying) { toast(getString(R.string.sweep_busy)); return }
        val clips = coordinator.listClips()
        if (clips.isEmpty()) { toast(getString(R.string.replay_none)); return }
        val names = clips.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.action_sweep)
            .setItems(names) { _, which -> startSweep(clips[which]) }
            .show()
    }

    private fun startSweep(file: File) {
        if (replaying) return
        replaying = true
        coordinator.setAutoSuspended(true)
        coordinator.setManualMapping(false)
        reconcileMapping()
        toast(getString(R.string.sweep_running, 0, 0))
        lifecycleScope.launch {
            val results = withContext(Dispatchers.Default) {
                com.lanyx.mapper.tune.ParameterSweep.run(applicationContext, file, coordinator.config) { _, _ -> }
            }
            replaying = false
            coordinator.setAutoSuspended(false)
            showSweepResults(results)
        }
    }

    private fun showSweepResults(results: List<com.lanyx.mapper.tune.ParameterSweep.SweepEntry>) {
        if (results.isEmpty()) { toast(getString(R.string.replay_none)); return }
        val items = results.map { e ->
            (if (e.disqualified) "✗ " else "") +
                "${e.variant.label()}  score=%.1f cells=%d".format(e.score, e.cellCount)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.sweep_results_title)
            .setItems(items) { _, which -> applySweep(results[which].variant) }
            .show()
    }

    private fun applySweep(v: com.lanyx.mapper.tune.ParameterSweep.Variant) {
        lifecycleScope.launch {
            settingsRepository.update {
                it.copy(
                    segThreshold = v.segThreshold,
                    roiTopFraction = v.roiTopFraction,
                    maxLiftRangeM = v.maxLiftRangeM,
                )
            }
            toast(getString(R.string.sweep_applied, v.label()))
        }
    }

    private fun toggleRecording() {
        if (coordinator.isRecording) {
            lifecycleScope.launch {
                val f = coordinator.stopRecording()
                updateRecordButton()
                toast(
                    if (f != null) getString(R.string.record_saved, f.name, coordinator.recordedFrames)
                    else getString(R.string.record_none),
                )
            }
        } else {
            coordinator.startRecording()
            updateRecordButton()
            toast(getString(R.string.record_started))
        }
    }

    private fun updateRecordButton() {
        val rec = coordinator.isRecording
        binding.btnRecord.text =
            getString(if (rec) R.string.action_record_stop else R.string.action_record)
        val color = ContextCompat.getColor(this, if (rec) R.color.accent else R.color.text_primary)
        binding.btnRecord.setTextColor(color)
        binding.btnRecord.setStrokeColorResource(if (rec) R.color.accent else R.color.hairline)
    }

    private fun showReplayPicker() {
        if (replaying) {
            toast(getString(R.string.replay_busy))
            return
        }
        val clips = coordinator.listClips()
        if (clips.isEmpty()) {
            toast(getString(R.string.replay_none))
            return
        }
        val names = clips.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.replay_pick)
            .setItems(names) { _, which -> startReplay(clips[which]) }
            .show()
    }

    private fun startReplay(file: File) {
        if (replaying) return
        replaying = true
        // Stop live accumulation so replay results aren't mixed with live frames.
        coordinator.setAutoSuspended(true)
        coordinator.setManualMapping(false)
        reconcileMapping()
        toast(getString(R.string.replay_running, 0))
        lifecycleScope.launch {
            val count = withContext(Dispatchers.Default) {
                coordinator.replayClip(file) { /* progress visible via the live cell count */ }
            }
            replaying = false
            coordinator.setAutoSuspended(false)
            binding.mapView.buildCache(force = true)
            toast(getString(R.string.replay_done, count))
        }
    }

    /** On launch, if a saved session exists, offer to resume it. */
    private fun maybeOfferResume() {
        if (!sessionStore.exists()) return
        coordinator.setAutoSuspended(true) // don't auto-start while the dialog is up
        lifecycleScope.launch {
            val header = withContext(Dispatchers.IO) { sessionStore.peek() }
            if (header == null) { coordinator.setAutoSuspended(false); return@launch }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.resume_title)
                .setMessage(getString(R.string.resume_message, header.cellCount))
                .setPositiveButton(R.string.resume_yes) { _, _ -> resumeSavedSession() }
                .setNegativeButton(R.string.resume_no) { _, _ ->
                    sessionStore.delete()
                    lastSavedCellCount = 0
                    coordinator.setAutoSuspended(false)
                }
                .setCancelable(false)
                .show()
        }
    }

    private fun resumeSavedSession() {
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) { sessionStore.load() }
            if (data == null) { coordinator.setAutoSuspended(false); return@launch }
            // Don't accumulate into the map while we're clearing+restoring it.
            coordinator.setManualMapping(false)
            reconcileMapping()
            // Restore is O(cells); run it off the main thread to avoid an ANR on large maps.
            withContext(Dispatchers.Default) {
                coordinator.restoreSession(
                    data.cellIx, data.cellIz, data.cellWhiteWeight, data.cellYellowWeight,
                    data.traj, data.header.gpsAnchor,
                )
            }
            lastSavedCellCount = coordinator.cellCount
            binding.mapView.buildCache(force = true)
            coordinator.setAutoSuspended(false)
            toast("Resumed ${data.header.cellCount} cells")
        }
    }

    private fun retryTracking() {
        if (arController.session == null) {
            toast(getString(R.string.tracking_init))
            return
        }
        Timber.tag(Tags.UI).i("Retrying tracking (session pause/resume)")
        binding.btnRetry.visibility = View.GONE
        trackingLostSinceMs = 0L
        arController.pause()
        arController.resume(this)
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            settingsRepository.configFlow.collect { cfg ->
                baseConfig = cfg
                applyEffectiveConfig()
                if (firstConfig) {
                    firstConfig = false
                    binding.mapView.followMode = cfg.followByDefault
                    updateFollowButton(cfg.followByDefault)
                }
            }
        }
    }

    private fun applyEffectiveConfig() {
        val effective = baseConfig.copy(
            inferenceStride = (baseConfig.inferenceStride * thermalMultiplier).coerceIn(1, 10),
        )
        coordinator.updateConfig(effective)
    }

    // --- Lifecycle ---

    override fun onResume() {
        super.onResume()
        if (!PermissionsHelper.hasCamera(this)) {
            ensurePermissions()
            return
        }
        // Drives onArStatus(Ready) → startRunning(); handles install/availability internally.
        arController.resume(this)
    }

    override fun onPause() {
        super.onPause()
        saveSessionAsync() // best-effort; periodic autosave is the primary safety net
        stopRunning()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(stopReceiver) }
        if (serviceStarted) { com.lanyx.mapper.service.CaptureService.stop(this); serviceStarted = false }
        arController.close()
        // Guarantee the latest map is persisted even on swipe-kill (onPause's async save may be
        // cancelled). Bounded; the worker is already idle. Then tear down the pipeline.
        runBlocking {
            if (coordinator.cellCount > 0) {
                runCatching {
                    sessionStore.save(
                        coordinator.laneMap, coordinator.trajectory, coordinator.config,
                        gpsManager.anchorFix ?: coordinator.restoredAnchor, System.currentTimeMillis(),
                    )
                }
            }
            coordinator.shutdown()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // configChanges keeps the Activity alive on rotation; update display geometry immediately so
        // the camera background and the lifting rotation stay correct.
        val rot = FrameGeometry.currentDisplayRotation(this)
        coordinator.setDisplayRotation(FrameGeometry.rotationToDegrees(rot))
        renderer.requestDisplayGeometryUpdate()
    }

    private fun saveSessionAsync() {
        if (coordinator.cellCount <= 0) return
        val now = System.currentTimeMillis()
        lifecycleScope.launch(Dispatchers.IO) {
            sessionStore.save(
                coordinator.laneMap, coordinator.trajectory, coordinator.config,
                gpsManager.anchorFix ?: coordinator.restoredAnchor, now,
            )
            lastSavedCellCount = coordinator.cellCount
        }
    }

    private fun onArStatus(status: ArStatus) {
        when (status) {
            ArStatus.Ready -> {
                hideStatus()
                startRunning()
            }
            ArStatus.Installing -> showStatus(getString(R.string.ar_not_installed), fatal = false)
            ArStatus.Checking -> showStatus(getString(R.string.tracking_init), fatal = false)
            is ArStatus.Error -> showStatus(getString(status.messageRes), fatal = status.fatal)
        }
    }

    private fun startRunning() {
        if (running) return
        running = true
        Timber.tag(Tags.UI).i("Starting capture (session ready)")
        // session.resume() already happened inside arController.resume(); now resume GL + pipeline.
        binding.glSurfaceView.onResume()
        coordinator.start()
        val rot = FrameGeometry.currentDisplayRotation(this)
        coordinator.setDisplayRotation(FrameGeometry.rotationToDegrees(rot))
        renderer.requestDisplayGeometryUpdate()
        if (gpsManager.hasLocationPermission()) gpsManager.start()
        thermalMonitor.start()
        startTickers()
        reconcileMapping() // start the FGS if a restored/auto session is already active
    }

    private fun stopRunning() {
        if (!running) return
        running = false
        Timber.tag(Tags.UI).i("Stopping capture")
        stopTickers()
        thermalMonitor.stop()
        gpsManager.stop()
        if (serviceStarted) { com.lanyx.mapper.service.CaptureService.stop(this); serviceStarted = false }
        lastMappingActive = false
        // Pause the GL thread FIRST (no more frame submits), then the session. The inference worker
        // stays alive but idles (no frames arrive); it is torn down in onDestroy.
        binding.glSurfaceView.onPause()
        arController.pause()
    }

    private fun startTickers() {
        statsJob = lifecycleScope.launch {
            while (isActive) {
                renderStats()
                delay(200)
            }
        }
        invalidateJob = lifecycleScope.launch {
            while (isActive) {
                binding.mapView.invalidate()
                delay(33) // ~30 fps
            }
        }
        cacheJob = lifecycleScope.launch(Dispatchers.Default) {
            while (isActive) {
                binding.mapView.buildCache()
                delay(250)
            }
        }
        autosaveJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(AUTOSAVE_INTERVAL_MS)
                val count = coordinator.cellCount
                if (coordinator.mappingActive && count > 0 && count != lastSavedCellCount) {
                    sessionStore.save(
                        coordinator.laneMap, coordinator.trajectory, coordinator.config,
                        gpsManager.anchorFix ?: coordinator.restoredAnchor, System.currentTimeMillis(),
                    )
                    lastSavedCellCount = count
                }
            }
        }
    }

    private fun stopTickers() {
        statsJob?.cancel(); statsJob = null
        invalidateJob?.cancel(); invalidateJob = null
        cacheJob?.cancel(); cacheJob = null
        autosaveJob?.cancel(); autosaveJob = null
    }

    // --- UI updates ---

    private fun renderStats() {
        if (renderer.initFailed && !fatalShown) {
            showStatus(getString(R.string.gl_init_failed), fatal = true)
        }
        val detName = coordinator.detectorName +
            if (coordinator.tfliteUnavailable) " (" + getString(R.string.detector_tflite_unavailable) + ")" else ""
        val snapshot = StatsSnapshot(
            trackState = coordinator.trackState,
            groundReady = coordinator.groundReady,
            renderFps = coordinator.renderFps.fps,
            inferenceFps = coordinator.inferenceFps.fps,
            inferenceLatencyMs = coordinator.inferenceLatencyMs,
            detectorName = detName,
            speedMps = coordinator.speedMps,
            mountHeightM = coordinator.config.mountHeightM,
            cellCount = coordinator.cellCount,
            segCoveragePct = coordinator.segCoveragePct,
            segForegroundCount = coordinator.segForegroundCount,
            gps = gpsManager.lastFix,
            rejectSummary = coordinator.counters.summary(),
        )
        binding.statsBar.render(snapshot)
        coordinator.lastGpsFix = gpsManager.lastFix // feed georeferencing correspondence capture
        updateStatusOverlay()
        reconcileMapping() // reflect auto start/stop edges + refresh the service notification count
        binding.recDot.visibility =
            if (coordinator.mappingActive && coordinator.trackState == TrackState.TRACKING) {
                View.VISIBLE
            } else View.GONE
    }

    private fun updateStatusOverlay() {
        if (fatalShown) return
        val tracking = coordinator.trackState == TrackState.TRACKING
        val now = System.currentTimeMillis()

        val text: String
        val colorRes: Int
        val visible: Boolean
        var showRetry = false
        when {
            !tracking -> {
                if (trackingLostSinceMs == 0L) trackingLostSinceMs = now
                text = getString(R.string.tracking_lost)
                colorRes = R.color.status_bad
                visible = true
                showRetry = now - trackingLostSinceMs > TRACKING_LOST_RETRY_MS
            }
            !coordinator.groundReady -> {
                trackingLostSinceMs = 0L
                val needed = coordinator.groundPlane.framesNeeded
                val collected = coordinator.groundPlane.framesCollected.coerceAtMost(needed - 1)
                text = getString(R.string.ground_progress, collected, needed)
                colorRes = R.color.status_warn
                visible = true
            }
            else -> {
                trackingLostSinceMs = 0L
                text = ""; colorRes = R.color.status_warn; visible = false
            }
        }
        binding.statusOverlay.setTextColor(ContextCompat.getColor(this, colorRes))
        binding.statusOverlay.text = text
        binding.btnRetry.visibility = if (showRetry) View.VISIBLE else View.GONE
        binding.statusContainer.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun updateStartButton() {
        val active = coordinator.mappingActive
        binding.btnStart.text = getString(if (active) R.string.action_pause else R.string.action_start)
        val color = ContextCompat.getColor(this, if (active) R.color.accent else R.color.text_primary)
        binding.btnStart.setTextColor(color)
        binding.btnStart.setStrokeColorResource(if (active) R.color.accent else R.color.hairline)
    }

    private fun updateFollowButton(active: Boolean) {
        val color = ContextCompat.getColor(this, if (active) R.color.accent else R.color.text_primary)
        binding.btnFollow.setTextColor(color)
        binding.btnFollow.setStrokeColorResource(if (active) R.color.accent else R.color.hairline)
    }

    private fun showStatus(message: String, fatal: Boolean) {
        if (fatal) fatalShown = true
        binding.statusOverlay.setTextColor(
            ContextCompat.getColor(this, if (fatal) R.color.status_bad else R.color.status_warn),
        )
        binding.statusOverlay.text = message
        binding.btnRetry.visibility = View.GONE
        binding.statusContainer.visibility = View.VISIBLE
        if (fatal) Timber.tag(Tags.UI).e("Fatal AR status: %s", message)
    }

    private fun hideStatus() {
        if (fatalShown) return
        binding.statusContainer.visibility = View.GONE
    }

    // --- Export ---

    private fun doExport() {
        if (coordinator.cellCount == 0) {
            toast(getString(R.string.export_empty))
            return
        }
        val snapshot = binding.mapView.snapshotBitmap()
        val anchor = gpsManager.anchorFix ?: coordinator.restoredAnchor
        val correspondences = coordinator.geoCorrespondences()
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val geo = if (anchor != null) {
                        com.lanyx.mapper.geo.GeoReferencer.fit(correspondences, anchor)
                    } else null
                    exporter.export(
                        map = coordinator.laneMap,
                        trajectory = coordinator.trajectory,
                        config = coordinator.config,
                        intrinsics = coordinator.lastIntrinsics,
                        gpsAnchor = anchor,
                        snapshot = snapshot,
                        nowMs = System.currentTimeMillis(),
                        geoTransform = geo,
                    )
                }
                toast(
                    (if (result.pngFile == null) getString(R.string.export_done_no_png, result.cellCount)
                    else getString(R.string.export_done, result.cellCount)) + ", ${result.laneCount} lanes",
                )
                try {
                    startActivity(
                        Intent.createChooser(
                            exporter.buildShareIntent(result),
                            getString(R.string.export_share),
                        ),
                    )
                } catch (e: ActivityNotFoundException) {
                    Timber.tag(Tags.EXPORT).w(e, "No share app")
                    toast(getString(R.string.no_share_app))
                }
            } catch (e: IOException) {
                Timber.tag(Tags.EXPORT).e(e, "Export write failed")
                toast(getString(R.string.export_failed, "storage write failed"))
            } catch (e: Exception) {
                Timber.tag(Tags.EXPORT).e(e, "Export failed")
                toast(getString(R.string.export_failed, e.message ?: "unknown"))
            }
        }
    }

    // --- Permissions ---

    private fun ensurePermissions() {
        val missing = PermissionsHelper.missing(this)
        if (missing.isEmpty()) {
            arController.resume(this)
            return
        }
        when {
            PermissionsHelper.shouldShowRationale(this) -> {
                AlertDialog.Builder(this)
                    .setTitle(R.string.perm_title)
                    .setMessage(R.string.perm_rationale)
                    .setPositiveButton(R.string.perm_grant) { _, _ -> launchPermissionRequest(missing) }
                    .setCancelable(false)
                    .show()
            }
            permRequestedOnce -> {
                // Already asked once and not rationale → permanently denied: offer settings.
                showPermanentlyDeniedDialog()
            }
            else -> launchPermissionRequest(missing)
        }
    }

    private fun launchPermissionRequest(missing: Array<String>) {
        permRequestedOnce = true
        permissionLauncher.launch(missing)
    }

    private fun handleCameraDenied() {
        if (PermissionsHelper.shouldShowRationale(this)) {
            // Soft denial — let the user retry via the rationale path.
            ensurePermissions()
        } else {
            showPermanentlyDeniedDialog()
        }
    }

    private fun showPermanentlyDeniedDialog() {
        // "Retry" would just re-trigger an instant denial, so offer Open settings / Close instead.
        AlertDialog.Builder(this)
            .setTitle(R.string.perm_permanent_title)
            .setMessage(R.string.perm_permanent_message)
            .setPositiveButton(R.string.perm_settings) { _, _ -> openAppSettings() }
            .setNegativeButton(R.string.action_close) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        } catch (e: ActivityNotFoundException) {
            Timber.tag(Tags.UI).w(e, "Settings activity not available")
            toast(getString(R.string.no_settings_app))
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val AUTOSAVE_INTERVAL_MS = 20_000L
        const val TRACKING_LOST_RETRY_MS = 4_000L
    }
}
