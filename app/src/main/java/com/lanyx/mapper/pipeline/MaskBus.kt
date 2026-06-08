package com.lanyx.mapper.pipeline

import com.lanyx.mapper.detect.BinaryMask
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

/**
 * Latest detection mask as an 8-bit texture buffer in the display-up processing frame. Cell values
 * are preserved (0 = bg, 1 = white marking, 2 = yellow marking) so the overlay shader can colour-code
 * by class. Carries the sensor dims + sensor→display rotation so the GL overlay can register the mask
 * to the camera image (see [com.lanyx.mapper.gl.MaskOverlayRenderer]).
 */
class MaskFrame(
    @JvmField val buffer: ByteBuffer,
    @JvmField val width: Int,
    @JvmField val height: Int,
    @JvmField val sensorW: Int,
    @JvmField val sensorH: Int,
    @JvmField val rotationDeg: Int,
    @JvmField val generation: Long,
)

/**
 * One-slot publish of the latest detection mask from the inference worker to the GL overlay.
 *
 * Performance: instead of allocating a direct buffer every inference, two buffers are alternated
 * ([publish] is single-writer — the worker thread). The GL thread reads the latest via [latest] and
 * uploads it within the frame; by the time the worker reuses a buffer (two publishes later) that
 * older frame has already been uploaded. Buffers are reallocated only when the mask size changes.
 */
class MaskBus {
    private val ref = AtomicReference<MaskFrame?>(null)
    private var generation = 0L

    private val buffers = arrayOfNulls<ByteBuffer>(2)
    private var nextIdx = 0
    private var capacity = -1

    /** Worker thread only. Fills the inactive buffer and publishes it as the latest [MaskFrame]. */
    fun publish(mask: BinaryMask, sensorW: Int, sensorH: Int, rotationDeg: Int) {
        val w = mask.width
        val h = mask.height
        val needed = w * h
        if (capacity != needed) {
            buffers[0] = ByteBuffer.allocateDirect(needed)
            buffers[1] = ByteBuffer.allocateDirect(needed)
            capacity = needed
            nextIdx = 0
        }
        val buf = buffers[nextIdx]!!
        nextIdx = nextIdx xor 1
        buf.clear()
        buf.put(mask.data, 0, needed) // preserve class values (1=white, 2=yellow) for the overlay shader
        buf.rewind()
        ref.set(MaskFrame(buf, w, h, sensorW, sensorH, rotationDeg, ++generation))
    }

    /** GL thread: current mask frame (or null if none yet). */
    fun latest(): MaskFrame? = ref.get()

    fun clear() = ref.set(null)
}
