package com.lanyx.mapper.record

import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.pipeline.FramePacket
import com.lanyx.mapper.pose.PoseSample
import com.lanyx.mapper.pose.TrackState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

class ClipCodecTest {

    private val intrinsics = CameraIntrinsicsModel(500f, 500f, 320f, 240f, 640, 480)

    private fun packet(yuv: ByteArray): FramePacket = FramePacket(
        buffer = ByteBuffer.wrap(yuv),
        yOffset = 0, yRowStride = 8, yPixelStride = 1,
        uOffset = 4, uRowStride = 4, uPixelStride = 2,
        vOffset = 5, vRowStride = 4, vPixelStride = 2,
        bufferLen = yuv.size,
        sensorW = 640, sensorH = 480,
        intrinsics = intrinsics,
        pose = PoseSample(1f, 2f, 3f, 0f, 0f, 0f, 1f),
        trackState = TrackState.TRACKING,
        rotationDeg = 90,
        speedMps = 5f,
        timestampNs = 12345L,
        frameIndex = 0,
    )

    @Test
    fun headerAndFrameRoundTrip() {
        val yuv = byteArrayOf(10, 20, 30, 40, 50, 60)
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { dout ->
            ClipCodec.writeHeader(dout, 640, 480, intrinsics)
            ClipCodec.writeFrame(dout, packet(yuv), ByteArray(16))
            ClipCodec.writeFrame(dout, packet(byteArrayOf(7, 7, 7, 7, 7, 7)), ByteArray(16))
        }

        val din = DataInputStream(ByteArrayInputStream(bos.toByteArray()))
        val header = ClipCodec.readHeader(din)!!
        assertEquals(640, header.sensorW)
        assertEquals(480, header.sensorH)
        assertEquals(320f, header.intrinsics.cx, 0f)

        val p = ClipCodec.readFrame(din, header, 7)!!
        assertEquals(90, p.rotationDeg)
        assertEquals(5f, p.speedMps, 0f)
        assertEquals(12345L, p.timestampNs)
        assertEquals(TrackState.TRACKING, p.trackState)
        assertEquals(6, p.bufferLen)
        assertEquals(2f, p.pose.ty, 0f)
        assertEquals(7L, p.frameIndex)
        assertEquals(640, p.sensorW)
        val out = ByteArray(6)
        p.buffer.duplicate().apply { position(0) }.get(out, 0, 6)
        assertArrayEquals(yuv, out)

        // Second frame, then EOF → null.
        assertEquals(7.toByte(), ClipCodec.readFrame(din, header, 8)!!.buffer.get(0))
        assertNull(ClipCodec.readFrame(din, header, 9))
    }

    @Test
    fun rejectsWrongMagic() {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { it.writeInt(0x12345678); it.writeInt(ClipCodec.VERSION) }
        assertNull(ClipCodec.readHeader(DataInputStream(ByteArrayInputStream(bos.toByteArray()))))
    }
}
