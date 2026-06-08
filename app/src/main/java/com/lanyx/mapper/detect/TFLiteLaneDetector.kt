package com.lanyx.mapper.detect

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.util.Tags
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.nnapi.NnApiDelegate
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp

/**
 * LiteRT (TensorFlow Lite, V1 artifact — classes still in `org.tensorflow.lite.*`) semantic
 * segmentation detector. Model is memory-mapped from `assets/`. The acceleration chain is
 * GPU (gated by [CompatibilityList]) → NNAPI (deprecated, flag-gated) → CPU/XNNPACK.
 *
 * Output is interpreted automatically:
 *   - 1 channel  → per-pixel sigmoid, foreground where `sigmoid(logit) > threshold`;
 *   - ≥2 channels → per-pixel argmax, foreground where the winning class is not background (0).
 *
 * Construct via [tryCreate]; it returns null (and the pipeline falls back to the classical detector)
 * when no model is present or the model is incompatible, so the app always runs.
 */
class TFLiteLaneDetector private constructor(
    private val interpreter: Interpreter,
    private val gpuDelegate: GpuDelegate?,
    private val nnApiDelegate: NnApiDelegate?,
    private val accelerator: String,
    override val inputWidth: Int,
    override val inputHeight: Int,
    private val outW: Int,
    private val outH: Int,
    private val outC: Int,
    private val normMean: Float,
    private val normStd: Float,
) : LaneDetector {

    override val name: String = "TFLITE/$accelerator"

    private val inputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4).order(ByteOrder.nativeOrder())
    private val outputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(outW * outH * outC * 4).order(ByteOrder.nativeOrder())
    private val outFloats = outputBuffer.asFloatBuffer()

    @Volatile
    private var closed = false

    override fun detect(
        rgb: IntArray,
        mask: BinaryMask,
        roiStartY: Int,
        threshold: Float,
        applyShapeFilter: Boolean,
    ) {
        require(mask.width == inputWidth && mask.height == inputHeight) {
            "mask dims ${mask.width}x${mask.height} != model ${inputWidth}x$inputHeight"
        }
        if (closed) return
        mask.clear()

        // Fill input tensor: NHWC float RGB, normalised (pixel - mean) / std.
        inputBuffer.rewind()
        val n = inputWidth * inputHeight
        var i = 0
        while (i < n) {
            val p = rgb[i]
            val r = ((p ushr 16) and 0xFF).toFloat()
            val g = ((p ushr 8) and 0xFF).toFloat()
            val b = (p and 0xFF).toFloat()
            inputBuffer.putFloat((r - normMean) / normStd)
            inputBuffer.putFloat((g - normMean) / normStd)
            inputBuffer.putFloat((b - normMean) / normStd)
            i++
        }
        inputBuffer.rewind()
        outputBuffer.rewind()
        interpreter.run(inputBuffer, outputBuffer)

        val roi = roiStartY.coerceIn(0, inputHeight)
        val sxOut = outW.toFloat() / inputWidth
        val syOut = outH.toFloat() / inputHeight

        var y = roi
        while (y < inputHeight) {
            val oy = (y * syOut).toInt().coerceIn(0, outH - 1)
            var x = 0
            while (x < inputWidth) {
                val ox = (x * sxOut).toInt().coerceIn(0, outW - 1)
                val base = (oy * outW + ox) * outC
                val fg: Boolean = if (outC == 1) {
                    val s = 1f / (1f + exp(-outFloats.get(base)))
                    s > threshold
                } else {
                    var bestC = 0
                    var bestV = outFloats.get(base)
                    var c = 1
                    while (c < outC) {
                        val v = outFloats.get(base + c)
                        if (v > bestV) { bestV = v; bestC = c }
                        c++
                    }
                    bestC != 0
                }
                if (fg) mask.set(x, y)
                x++
            }
            y++
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { interpreter.close() } catch (e: Exception) { Timber.tag(Tags.DETECT).w(e, "interpreter.close") }
        try { gpuDelegate?.close() } catch (e: Exception) { Timber.tag(Tags.DETECT).w(e, "gpu.close") }
        try { nnApiDelegate?.close() } catch (e: Exception) { Timber.tag(Tags.DETECT).w(e, "nnapi.close") }
        Timber.tag(Tags.DETECT).i("TFLiteLaneDetector ($name) closed")
    }

    companion object {
        /** Whether NNAPI is offered as a middle fallback. NNAPI is deprecated on Android 15+. */
        private const val ALLOW_NNAPI = true

        /**
         * Attempts to build a detector from `config.tfliteModelAsset`. Returns null on any failure
         * (missing asset, unsupported tensor types, load error), logging the reason.
         */
        fun tryCreate(context: Context, config: AppConfig): TFLiteLaneDetector? {
            val model: MappedByteBuffer = try {
                loadModel(context, config.tfliteModelAsset)
            } catch (e: Exception) {
                Timber.tag(Tags.DETECT).w("No TFLite model '${config.tfliteModelAsset}': ${e.message}")
                return null
            }

            var gpu: GpuDelegate? = null
            var nnapi: NnApiDelegate? = null
            try {
                val (interpreter, accel, g, n) = buildInterpreter(model, config)
                gpu = g; nnapi = n

                val inT = interpreter.getInputTensor(0)
                if (inT.dataType() != DataType.FLOAT32) {
                    Timber.tag(Tags.DETECT)
                        .w("Model input dtype ${inT.dataType()} unsupported (need FLOAT32); using classical")
                    interpreter.close(); g?.close(); n?.close()
                    return null
                }

                // Resolve input dims (NHWC). Resize if the model has a dynamic input.
                var shape = inT.shape() // [1,H,W,3]
                var inH = shape.getOrElse(1) { -1 }
                var inW = shape.getOrElse(2) { -1 }
                if (inH <= 0 || inW <= 0) {
                    inH = config.tfliteInputHeight
                    inW = config.tfliteInputWidth
                    interpreter.resizeInput(0, intArrayOf(1, inH, inW, 3))
                    interpreter.allocateTensors()
                }

                val outT = interpreter.getOutputTensor(0)
                val outShape = outT.shape() // [1,outH,outW,outC]
                val outH = outShape.getOrElse(1) { inH }
                val outW = outShape.getOrElse(2) { inW }
                val outC = outShape.getOrElse(3) { 1 }
                if (outT.dataType() != DataType.FLOAT32) {
                    Timber.tag(Tags.DETECT)
                        .w("Model output dtype ${outT.dataType()} unsupported (need FLOAT32); using classical")
                    interpreter.close(); g?.close(); n?.close()
                    return null
                }

                Timber.tag(Tags.DETECT).i(
                    "TFLite model loaded: in=${inW}x$inH out=${outW}x${outH}x$outC accel=$accel"
                )
                return TFLiteLaneDetector(
                    interpreter, gpu, nnapi, accel,
                    inputWidth = inW, inputHeight = inH,
                    outW = outW, outH = outH, outC = outC,
                    normMean = config.normMean, normStd = config.normStd,
                )
            } catch (e: Exception) {
                Timber.tag(Tags.DETECT).e(e, "Failed to initialise TFLite; falling back to classical")
                try { gpu?.close() } catch (_: Exception) {}
                try { nnapi?.close() } catch (_: Exception) {}
                return null
            }
        }

        /**
         * Loads the model, preferring an on-device file (so a model can be `adb push`ed without
         * rebuilding): external files dir → internal filesDir → bundled asset.
         */
        private fun loadModel(context: Context, name: String): MappedByteBuffer {
            context.getExternalFilesDir(null)?.let { dir ->
                val f = File(dir, name)
                if (f.isFile && f.length() > 0) {
                    Timber.tag(Tags.DETECT).i("Loading model from external files: ${f.absolutePath}")
                    return mapFile(f)
                }
            }
            File(context.filesDir, name).let { f ->
                if (f.isFile && f.length() > 0) {
                    Timber.tag(Tags.DETECT).i("Loading model from internal files: ${f.absolutePath}")
                    return mapFile(f)
                }
            }
            Timber.tag(Tags.DETECT).i("Loading model from assets: $name")
            context.assets.openFd(name).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    return fis.channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        afd.startOffset,
                        afd.declaredLength,
                    )
                }
            }
        }

        private fun mapFile(f: File): MappedByteBuffer =
            FileInputStream(f).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()) }

        private data class Built(
            val interpreter: Interpreter,
            val accel: String,
            val gpu: GpuDelegate?,
            val nnapi: NnApiDelegate?,
        )

        /** GPU → NNAPI → CPU, returning the first that constructs successfully. */
        private fun buildInterpreter(model: MappedByteBuffer, config: AppConfig): Built {
            // 1. GPU, gated by the runtime compatibility list.
            try {
                val compat = CompatibilityList()
                if (compat.isDelegateSupportedOnThisDevice) {
                    val delegate = GpuDelegate(compat.bestOptionsForThisDevice)
                    val itp = Interpreter(model, Interpreter.Options().addDelegate(delegate))
                    return Built(itp, "GPU", delegate, null)
                }
            } catch (e: Exception) {
                Timber.tag(Tags.DETECT).w(e, "GPU delegate unavailable; trying NNAPI/CPU")
            }
            // 2. NNAPI (deprecated; flag-gated middle fallback).
            if (ALLOW_NNAPI) {
                try {
                    val delegate = NnApiDelegate()
                    val itp = Interpreter(model, Interpreter.Options().addDelegate(delegate))
                    return Built(itp, "NNAPI", null, delegate)
                } catch (e: Exception) {
                    Timber.tag(Tags.DETECT).w(e, "NNAPI delegate unavailable; using CPU")
                }
            }
            // 3. CPU (XNNPACK on by default for float models).
            val itp = Interpreter(model, Interpreter.Options().setNumThreads(4))
            return Built(itp, "CPU", null, null)
        }
    }
}
