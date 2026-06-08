package com.lanyx.mapper.record

import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.pipeline.FramePacket
import com.lanyx.mapper.pose.PoseSample
import com.lanyx.mapper.pose.TrackState
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer

/** Per-clip constant metadata (camera config). */
data class ClipHeader(
    val sensorW: Int,
    val sensorH: Int,
    val intrinsics: CameraIntrinsicsModel,
)

/**
 * Pure-JVM (Android-free) codec for a recorded capture clip: a header (camera config) followed by a
 * sequence of frame records, each = plane offsets/strides + same-frame pose/track/rotation/speed +
 * the raw YUV bytes. Replaying these through [com.lanyx.mapper.pipeline.FrameProcessor] reproduces the
 * exact live detect→lift→accumulate path. Stream-based so it's unit-testable with in-memory buffers.
 *
 * Not GZIP-compressed: YUV is already dense and capture must stay cheap; clips are large dev artifacts.
 */
object ClipCodec {
    const val MAGIC = 0x4C435031 // "LCP1"
    const val VERSION = 1

    fun writeHeader(out: DataOutputStream, sensorW: Int, sensorH: Int, k: CameraIntrinsicsModel) {
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        out.writeInt(sensorW)
        out.writeInt(sensorH)
        out.writeFloat(k.fx); out.writeFloat(k.fy); out.writeFloat(k.cx); out.writeFloat(k.cy)
        out.writeInt(k.width); out.writeInt(k.height)
    }

    fun readHeader(input: DataInputStream): ClipHeader? {
        return try {
            if (input.readInt() != MAGIC) return null
            if (input.readInt() != VERSION) return null
            val sw = input.readInt()
            val sh = input.readInt()
            val k = CameraIntrinsicsModel(
                fx = input.readFloat(), fy = input.readFloat(),
                cx = input.readFloat(), cy = input.readFloat(),
                width = input.readInt(), height = input.readInt(),
            )
            ClipHeader(sw, sh, k)
        } catch (e: EOFException) {
            null
        }
    }

    /** Writes one frame: metadata + the valid [FramePacket.bufferLen] YUV bytes. */
    fun writeFrame(out: DataOutputStream, packet: FramePacket, scratch: ByteArray) {
        out.writeInt(packet.yOffset); out.writeInt(packet.yRowStride); out.writeInt(packet.yPixelStride)
        out.writeInt(packet.uOffset); out.writeInt(packet.uRowStride); out.writeInt(packet.uPixelStride)
        out.writeInt(packet.vOffset); out.writeInt(packet.vRowStride); out.writeInt(packet.vPixelStride)
        out.writeInt(packet.bufferLen)
        val p = packet.pose
        out.writeFloat(p.tx); out.writeFloat(p.ty); out.writeFloat(p.tz)
        out.writeFloat(p.qx); out.writeFloat(p.qy); out.writeFloat(p.qz); out.writeFloat(p.qw)
        out.writeInt(packet.trackState.ordinal)
        out.writeInt(packet.rotationDeg)
        out.writeFloat(packet.speedMps)
        out.writeLong(packet.timestampNs)

        val n = packet.bufferLen
        val buf = packet.buffer.duplicate()
        buf.position(0)
        buf.get(scratch, 0, n)
        out.write(scratch, 0, n)
    }

    /** Reads one frame into a ready-to-process [FramePacket], or null at end of stream. */
    fun readFrame(input: DataInputStream, header: ClipHeader, frameIndex: Long): FramePacket? {
        val yOffset = try { input.readInt() } catch (e: EOFException) { return null }
        val yRow = input.readInt(); val yPix = input.readInt()
        val uOffset = input.readInt(); val uRow = input.readInt(); val uPix = input.readInt()
        val vOffset = input.readInt(); val vRow = input.readInt(); val vPix = input.readInt()
        val bufferLen = input.readInt()
        val pose = PoseSample(
            input.readFloat(), input.readFloat(), input.readFloat(),
            input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat(),
        )
        val track = TrackState.entries[input.readInt().coerceIn(0, TrackState.entries.size - 1)]
        val rotationDeg = input.readInt()
        val speed = input.readFloat()
        val ts = input.readLong()

        val bytes = ByteArray(bufferLen)
        input.readFully(bytes, 0, bufferLen)
        val buffer = ByteBuffer.wrap(bytes)

        return FramePacket(
            buffer = buffer,
            yOffset = yOffset, yRowStride = yRow, yPixelStride = yPix,
            uOffset = uOffset, uRowStride = uRow, uPixelStride = uPix,
            vOffset = vOffset, vRowStride = vRow, vPixelStride = vPix,
            bufferLen = bufferLen,
            sensorW = header.sensorW, sensorH = header.sensorH,
            intrinsics = header.intrinsics,
            pose = pose,
            trackState = track,
            rotationDeg = rotationDeg,
            speedMps = speed,
            timestampNs = ts,
            frameIndex = frameIndex,
        )
    }
}
