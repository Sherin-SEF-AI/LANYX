package com.lanyx.mapper.export

import android.content.Context
import android.graphics.Bitmap
import com.lanyx.mapper.detect.BinaryMask
import com.lanyx.mapper.detect.ClassicalLaneDetector
import com.lanyx.mapper.detect.YuvToRgb
import com.lanyx.mapper.geometry.ImageTransform
import com.lanyx.mapper.record.ClipCodec
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Turns a recorded clip into an ML training dataset folder:
 *  - `frames/NNNNNN.jpg` — RGB at the detector's processing resolution.
 *  - `labels/NNNNNN.png` — per-pixel class index (0=bg, 1=white, 2=yellow) from the classical
 *    detector (a WEAK auto-label, to be refined/relabelled).
 *  - `manifest.jsonl` — one JSON object per frame: pose, intrinsics, rotation, speed, timestamp.
 *
 * Runs off the main thread; cancellable. Frame-strided to bound size.
 */
object DatasetExporter {

    suspend fun export(
        context: Context,
        clip: File,
        frameStride: Int = 3,
        onProgress: (done: Int) -> Unit = {},
    ): File? {
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        val base = clip.nameWithoutExtension
        val dir = File(File(root, "exports"), "dataset_$base").apply { mkdirs() }
        val framesDir = File(dir, "frames").apply { mkdirs() }
        val labelsDir = File(dir, "labels").apply { mkdirs() }
        val manifest = File(dir, "manifest.jsonl")

        val detector = ClassicalLaneDetector()
        val procW = detector.inputWidth
        val procH = detector.inputHeight
        val rgb = IntArray(procW * procH)
        val mask = BinaryMask(procW, procH)
        val labelArgb = IntArray(procW * procH)
        val stride = frameStride.coerceAtLeast(1)
        var written = 0

        try {
            manifest.bufferedWriter().use { mw ->
                DataInputStream(BufferedInputStream(FileInputStream(clip))).use { input ->
                    val header = ClipCodec.readHeader(input) ?: run {
                        Timber.tag(Tags.EXPORT).w("Dataset: not a valid clip")
                        return null
                    }
                    var i = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val packet = ClipCodec.readFrame(input, header, i) ?: break
                        if (i % stride == 0L) {
                            val transform = ImageTransform(packet.sensorW, packet.sensorH, procW, procH, packet.rotationDeg)
                            YuvToRgb.convert(
                                packet.buffer,
                                packet.yOffset, packet.yRowStride, packet.yPixelStride,
                                packet.uOffset, packet.uRowStride, packet.uPixelStride,
                                packet.vOffset, packet.vRowStride, packet.vPixelStride,
                                packet.sensorW, packet.sensorH, transform, rgb,
                            )
                            detector.detect(rgb, mask, roiStartY = 0, threshold = 0.5f, applyShapeFilter = false)

                            val name = "%06d".format(written)
                            writeJpeg(rgb, procW, procH, File(framesDir, "$name.jpg"))
                            writeLabelPng(mask, labelArgb, procW, procH, File(labelsDir, "$name.png"))
                            mw.write(manifestLine(name, packet))
                            mw.write("\n")

                            written++
                            if (written % 20 == 0) onProgress(written)
                        }
                        i++
                    }
                }
            }
        } catch (e: Exception) {
            Timber.tag(Tags.EXPORT).e(e, "Dataset export failed")
            return null
        }
        onProgress(written)
        Timber.tag(Tags.EXPORT).i("Dataset exported: ${dir.name} ($written frames)")
        return dir
    }

    private fun writeJpeg(rgb: IntArray, w: Int, h: Int, file: File) {
        val bmp = Bitmap.createBitmap(rgb, w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle()
    }

    private fun writeLabelPng(mask: BinaryMask, scratch: IntArray, w: Int, h: Int, file: File) {
        // Encode class index (0/1/2) into all channels so a reader can take any channel as the label.
        val data = mask.data
        for (idx in 0 until w * h) {
            val v = data[idx].toInt() and 0xFF
            scratch[idx] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = Bitmap.createBitmap(scratch, w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun manifestLine(name: String, p: com.lanyx.mapper.pipeline.FramePacket): String {
        val po = p.pose
        val k = p.intrinsics
        return buildString {
            append("{\"frame\":\"frames/").append(name).append(".jpg\",")
            append("\"label\":\"labels/").append(name).append(".png\",")
            append("\"timestampNs\":").append(p.timestampNs).append(",")
            append("\"rotationDeg\":").append(p.rotationDeg).append(",")
            append("\"speedMps\":").append(p.speedMps).append(",")
            append("\"pose\":{\"tx\":").append(po.tx).append(",\"ty\":").append(po.ty).append(",\"tz\":").append(po.tz)
            append(",\"qx\":").append(po.qx).append(",\"qy\":").append(po.qy).append(",\"qz\":").append(po.qz).append(",\"qw\":").append(po.qw).append("},")
            append("\"intrinsics\":{\"fx\":").append(k.fx).append(",\"fy\":").append(k.fy)
            append(",\"cx\":").append(k.cx).append(",\"cy\":").append(k.cy)
            append(",\"w\":").append(k.width).append(",\"h\":").append(k.height).append("}}")
        }
    }
}
