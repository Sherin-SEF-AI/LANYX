package com.lanyx.mapper.record

import android.content.Context
import com.lanyx.mapper.pipeline.FramePacket
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors

/**
 * Records the raw capture stream (YUV + same-frame pose/intrinsics/track/rotation/speed) to a
 * `.lanyxrec` clip for offline replay/tuning. Called from the GL thread via [recordFrame], which
 * copies the YUV bytes (into a small pool) and hands them to a dedicated writer coroutine through a
 * bounded channel (drop-on-full so the GL thread never blocks). Clips can be large; capped by
 * [MAX_CLIP_BYTES]/[MAX_FRAMES].
 */
class ClipRecorder(context: Context) {

    private val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "clips")
    private val dispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "lanyx-recorder") }.asCoroutineDispatcher()
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var channel: Channel<FramePacket>? = null

    private val bytePool = ArrayBlockingQueue<ByteArray>(POOL_CAP)
    private var writerScratch = ByteArray(0)

    @Volatile var isRecording: Boolean = false; private set
    @Volatile var recordedFrames: Long = 0; private set
    @Volatile var droppedFrames: Long = 0; private set
    @Volatile var currentFile: File? = null; private set

    fun start(): File? {
        if (isRecording) return currentFile
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "clip_$stamp.lanyxrec")
        val ch = Channel<FramePacket>(RECORD_QUEUE)
        val s = CoroutineScope(SupervisorJob() + dispatcher)
        channel = ch
        scope = s
        currentFile = file
        recordedFrames = 0
        droppedFrames = 0
        isRecording = true
        job = s.launch { writerLoop(file, ch) }
        Timber.tag(Tags.APP).i("Recording started: ${file.name}")
        return file
    }

    /** GL thread: copy this frame's bytes and enqueue for writing (drop if the writer is behind). */
    fun recordFrame(packet: FramePacket) {
        val ch = channel ?: return
        if (!isRecording) return
        val n = packet.bufferLen
        val bytes = obtain(n)
        val dup = packet.buffer.duplicate()
        dup.position(0)
        dup.get(bytes, 0, n)
        val copy = packet.copy(buffer = ByteBuffer.wrap(bytes))
        if (ch.trySend(copy).isFailure) {
            droppedFrames++
            recycle(bytes)
        }
    }

    private suspend fun writerLoop(file: File, ch: Channel<FramePacket>) {
        var out: DataOutputStream? = null
        var bytesWritten = 0L
        var headerWritten = false
        try {
            out = DataOutputStream(BufferedOutputStream(FileOutputStream(file)))
            for (packet in ch) {
                if (!headerWritten) {
                    ClipCodec.writeHeader(out, packet.sensorW, packet.sensorH, packet.intrinsics)
                    headerWritten = true
                }
                if (writerScratch.size < packet.bufferLen) writerScratch = ByteArray(packet.bufferLen)
                ClipCodec.writeFrame(out, packet, writerScratch)
                recordedFrames++
                bytesWritten += packet.bufferLen + FRAME_OVERHEAD_BYTES
                if (packet.buffer.hasArray()) recycle(packet.buffer.array())
                if (bytesWritten > MAX_CLIP_BYTES || recordedFrames > MAX_FRAMES) {
                    Timber.tag(Tags.APP).w("Recording cap reached; stopping")
                    isRecording = false
                    break
                }
            }
        } catch (e: Exception) {
            Timber.tag(Tags.APP).e(e, "Recorder writer failed")
        } finally {
            try { out?.flush(); out?.close() } catch (_: Exception) {}
            Timber.tag(Tags.APP).i("Recording finished: ${file.name} ($recordedFrames frames, $droppedFrames dropped)")
        }
    }

    /** Stops recording and flushes the file. Returns the written file (if any). */
    suspend fun stop(): File? {
        if (!isRecording && channel == null) return currentFile
        isRecording = false
        channel?.close()
        job?.join()
        channel = null
        scope?.cancel()
        scope = null
        return currentFile
    }

    fun listClips(): List<File> =
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".lanyxrec") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    /** Delete a clip. Refuses to delete the clip currently being recorded. */
    fun deleteClip(file: File): Boolean {
        if (isRecording && file == currentFile) return false
        return file.delete()
    }

    fun release() {
        dispatcher.close()
    }

    private fun obtain(n: Int): ByteArray {
        val b = bytePool.poll()
        return if (b != null && b.size >= n) b else ByteArray(n)
    }

    private fun recycle(b: ByteArray) {
        bytePool.offer(b)
    }

    private companion object {
        const val RECORD_QUEUE = 6
        const val POOL_CAP = 8
        const val FRAME_OVERHEAD_BYTES = 64
        const val MAX_CLIP_BYTES = 1_500_000_000L // ~1.5 GB safety cap
        const val MAX_FRAMES = 20_000L
    }
}
