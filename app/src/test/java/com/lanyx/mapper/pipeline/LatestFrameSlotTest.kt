package com.lanyx.mapper.pipeline

import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.pose.PoseSample
import com.lanyx.mapper.pose.TrackState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.ByteBuffer

class LatestFrameSlotTest {

    private fun packet(idx: Long): FramePacket = FramePacket(
        buffer = ByteBuffer.allocate(4),
        yOffset = 0, yRowStride = 0, yPixelStride = 0,
        uOffset = 0, uRowStride = 0, uPixelStride = 0,
        vOffset = 0, vRowStride = 0, vPixelStride = 0,
        bufferLen = 4,
        sensorW = 1, sensorH = 1,
        intrinsics = CameraIntrinsicsModel(1f, 1f, 0f, 0f, 1, 1),
        pose = PoseSample.IDENTITY,
        trackState = TrackState.TRACKING,
        rotationDeg = 0,
        speedMps = 0f,
        timestampNs = idx,
        frameIndex = idx,
    )

    @Test
    fun publishThenTakeReturnsSamePacket() = runTest {
        val slot = LatestFrameSlot()
        val p = packet(1)
        assertNull("nothing displaced on first publish", slot.publish(p))
        assertSame(p, slot.take())
    }

    @Test
    fun secondPublishDisplacesFirst() = runTest {
        val slot = LatestFrameSlot()
        val p1 = packet(1)
        val p2 = packet(2)
        assertNull(slot.publish(p1))
        // Latest wins: p1 is displaced (its buffer would be recycled by the producer).
        assertSame(p1, slot.publish(p2))
        // The worker takes the latest.
        assertSame(p2, slot.take())
    }

    @Test
    fun closeMakesTakeReturnNull() = runTest {
        val slot = LatestFrameSlot()
        slot.close()
        assertNull(slot.take())
    }

    @Test
    fun drainRemovesInSlotPacket() = runTest {
        val slot = LatestFrameSlot()
        val p = packet(1)
        slot.publish(p)
        assertSame(p, slot.drain())
        assertNull(slot.drain())
    }
}
