package com.lanyx.mapper.ui

import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.lanyx.mapper.R
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.config.DetectorMode
import com.lanyx.mapper.config.SettingsRepository
import com.lanyx.mapper.databinding.ActivitySettingsBinding
import com.lanyx.mapper.record.ClipRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Edits [AppConfig], persisted via [SettingsRepository] (DataStore). Save applies; back discards. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var repo: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        repo = SettingsRepository(applicationContext)

        lifecycleScope.launch {
            populate(repo.configFlow.first())
        }

        binding.btnSave.setOnClickListener {
            val error = validate()
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (binding.rbTflite.isChecked && !assetExists(binding.etModelAsset.text?.toString()?.trim().orEmpty())) {
                Toast.makeText(this, "Model not found in assets — Classical will be used", Toast.LENGTH_LONG).show()
            }
            lifecycleScope.launch {
                val current = repo.configFlow.first()
                repo.update { readFrom(current) }
                finish()
            }
        }
        binding.btnReset.setOnClickListener {
            lifecycleScope.launch {
                repo.resetToDefaults()
                populate(AppConfig.DEFAULT)
            }
        }
        binding.btnManageClips.setOnClickListener { showClipManager() }
    }

    private val clipRecorder by lazy { ClipRecorder(applicationContext) }

    private fun showClipManager() {
        val clips = clipRecorder.listClips()
        if (clips.isEmpty()) {
            Toast.makeText(this, R.string.clips_none, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = clips.map { "${it.name}  (${it.length() / 1_000_000} MB)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.clips_title)
            .setItems(labels) { _, which -> clipActions(clips[which]) }
            .show()
    }

    private fun clipActions(file: File) {
        val actions = arrayOf(getString(R.string.clip_action_dataset), getString(R.string.clip_action_delete))
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(actions) { _, which ->
                if (which == 0) exportDataset(file) else confirmDeleteClip(file)
            }
            .show()
    }

    private fun exportDataset(file: File) {
        Toast.makeText(this, R.string.dataset_running, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val dir = withContext(Dispatchers.Default) {
                com.lanyx.mapper.export.DatasetExporter.export(applicationContext, file)
            }
            Toast.makeText(
                this@SettingsActivity,
                if (dir != null) getString(R.string.dataset_done, dir.name) else getString(R.string.export_failed, "dataset"),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun confirmDeleteClip(file: File) {
        AlertDialog.Builder(this)
            .setMessage("Delete ${file.name} (${file.length() / 1_000_000} MB)?")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { clipRecorder.deleteClip(file) }
                    Toast.makeText(
                        this@SettingsActivity,
                        if (ok) getString(R.string.clips_deleted, file.name) else getString(R.string.clips_busy),
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (clipRecorder.listClips().isNotEmpty()) showClipManager()
                }
            }
            .show()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun populate(c: AppConfig) {
        binding.etMountHeight.setText(c.mountHeightM.toString())
        binding.etMaxLift.setText(c.maxLiftRangeM.toString())
        binding.etMinLift.setText(c.minLiftRangeM.toString())
        binding.etMaxSpeed.setText(c.maxSpeedMps.toString())
        binding.etSegThreshold.setText(c.segThreshold.toString())
        binding.etStride.setText(c.inferenceStride.toString())
        binding.etRoiTop.setText(c.roiTopFraction.toString())
        binding.etCellSize.setText(c.gridCellSizeM.toString())
        binding.etModelAsset.setText(c.tfliteModelAsset)
        binding.etInputW.setText(c.tfliteInputWidth.toString())
        binding.etInputH.setText(c.tfliteInputHeight.toString())
        if (c.detectorMode == DetectorMode.TFLITE) binding.rbTflite.isChecked = true
        else binding.rbClassical.isChecked = true
        binding.swFollow.isChecked = c.followByDefault
        binding.swAuto.isChecked = c.autoStartStopEnabled
        binding.etAutoStartSpeed.setText(c.autoStartSpeedMps.toString())
        binding.etAutoStopSpeed.setText(c.autoStopSpeedMps.toString())
        binding.etAutoStopDelay.setText((c.autoStopDelayMs / 1000L).toString())
        binding.etOverlayOpacity.setText(c.overlayOpacity.toString())
    }

    private fun readFrom(current: AppConfig): AppConfig = current.copy(
        mountHeightM = binding.etMountHeight.float(current.mountHeightM),
        maxLiftRangeM = binding.etMaxLift.float(current.maxLiftRangeM),
        minLiftRangeM = binding.etMinLift.float(current.minLiftRangeM),
        maxSpeedMps = binding.etMaxSpeed.float(current.maxSpeedMps),
        segThreshold = binding.etSegThreshold.float(current.segThreshold),
        inferenceStride = binding.etStride.int(current.inferenceStride),
        roiTopFraction = binding.etRoiTop.float(current.roiTopFraction),
        gridCellSizeM = binding.etCellSize.float(current.gridCellSizeM),
        tfliteModelAsset = binding.etModelAsset.text?.toString()?.ifBlank { current.tfliteModelAsset }
            ?: current.tfliteModelAsset,
        tfliteInputWidth = binding.etInputW.int(current.tfliteInputWidth),
        tfliteInputHeight = binding.etInputH.int(current.tfliteInputHeight),
        detectorMode = if (binding.rbTflite.isChecked) DetectorMode.TFLITE else DetectorMode.CLASSICAL,
        followByDefault = binding.swFollow.isChecked,
        autoStartStopEnabled = binding.swAuto.isChecked,
        autoStartSpeedMps = binding.etAutoStartSpeed.float(current.autoStartSpeedMps),
        autoStopSpeedMps = binding.etAutoStopSpeed.float(current.autoStopSpeedMps),
        autoStopDelayMs = (binding.etAutoStopDelay.float(current.autoStopDelayMs / 1000f) * 1000f).toLong(),
        overlayOpacity = binding.etOverlayOpacity.float(current.overlayOpacity),
    )

    /** Returns an error message if any field is unparseable / out of range, else null. */
    private fun validate(): String? {
        fun f(et: EditText) = et.text?.toString()?.trim()?.toFloatOrNull()
        fun i(et: EditText) = et.text?.toString()?.trim()?.toIntOrNull()
        if (f(binding.etMountHeight).let { it == null || it !in 0.2f..3.0f }) return "Mount height must be 0.2–3.0 m"
        if (f(binding.etMaxLift).let { it == null || it !in 3f..80f }) return "Max lift range must be 3–80 m"
        if (f(binding.etMinLift).let { it == null || it < 0f }) return "Min lift range must be ≥ 0 m"
        if (f(binding.etMaxSpeed).let { it == null || it !in 1f..120f }) return "Max speed must be 1–120 m/s"
        if (f(binding.etSegThreshold).let { it == null || it !in 0.05f..0.95f }) return "Threshold must be 0.05–0.95"
        if (i(binding.etStride).let { it == null || it !in 1..10 }) return "Inference stride must be 1–10"
        if (f(binding.etRoiTop).let { it == null || it !in 0f..0.9f }) return "ROI top fraction must be 0–0.9"
        if (f(binding.etCellSize).let { it == null || it !in 0.02f..1.0f }) return "Cell size must be 0.02–1.0 m"
        if (i(binding.etInputW).let { it == null || it !in 64..1024 }) return "Input width must be 64–1024"
        if (i(binding.etInputH).let { it == null || it !in 64..1024 }) return "Input height must be 64–1024"
        if (f(binding.etOverlayOpacity).let { it == null || it !in 0.1f..1.0f }) return "Overlay opacity must be 0.1–1.0"
        if (binding.swAuto.isChecked) {
            val start = f(binding.etAutoStartSpeed)
            val stop = f(binding.etAutoStopSpeed)
            val delay = f(binding.etAutoStopDelay)
            if (start == null || start !in 0.5f..30f) return "Auto-start speed must be 0.5–30 m/s"
            if (stop == null || stop < 0f || stop >= start) return "Auto-stop speed must be ≥0 and < start speed"
            if (delay == null || delay !in 1f..60f) return "Auto-stop delay must be 1–60 s"
        }
        return null
    }

    private fun assetExists(name: String): Boolean = try {
        if (name.isBlank()) false else assets.open(name).use { true }
    } catch (e: Exception) {
        false
    }

    private fun EditText.float(fallback: Float): Float =
        text?.toString()?.trim()?.toFloatOrNull() ?: fallback

    private fun EditText.int(fallback: Int): Int =
        text?.toString()?.trim()?.toIntOrNull() ?: fallback
}
