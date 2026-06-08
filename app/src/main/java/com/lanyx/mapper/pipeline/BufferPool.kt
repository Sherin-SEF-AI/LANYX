package com.lanyx.mapper.pipeline

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Tiny fixed-capacity pool of direct [ByteBuffer]s for the YUV frame copies, sized to avoid GC churn
 * on the GL thread. With the latest-frame-wins handoff at most two packets are live at once (one in
 * the slot, one in the worker), so [capacity] = 2 is sufficient; the pool tolerates a changing frame
 * size by reallocating when a recycled buffer is too small.
 *
 * Thread-safe (GL thread obtains/recycles displaced; worker recycles taken).
 */
class BufferPool(private val capacity: Int = 2) {

    private val pool = ArrayDeque<ByteBuffer>(capacity)

    @Synchronized
    fun obtain(bytes: Int): ByteBuffer {
        val reused = pool.removeFirstOrNull()
        if (reused != null && reused.capacity() >= bytes) {
            reused.clear()
            return reused
        }
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    }

    @Synchronized
    fun recycle(buffer: ByteBuffer) {
        if (pool.size < capacity) {
            buffer.clear()
            pool.addLast(buffer)
        }
        // else: let it be GC'd (size grew; keep the pool bounded).
    }

    @Synchronized
    fun clear() = pool.clear()
}
