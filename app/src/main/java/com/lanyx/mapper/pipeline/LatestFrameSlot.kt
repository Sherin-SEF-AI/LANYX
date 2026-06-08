package com.lanyx.mapper.pipeline

import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicReference

/**
 * Single-slot, latest-frame-wins handoff between the GL producer and the inference worker.
 *
 * Correctness invariant: every non-null [FramePacket] is observed by **exactly one** `getAndSet` —
 * either the producer's [publish] (which returns the displaced packet) or the worker's [take]. So
 * each packet's pooled buffer is recycled exactly once: the producer recycles what it displaced, the
 * worker recycles what it took. No double-free, no use-after-recycle.
 *
 * The [Channel] is only a wakeup; conflation means a burst of publishes still wakes the worker once.
 */
class LatestFrameSlot {

    private val slot = AtomicReference<FramePacket?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Producer (GL thread). Returns the displaced packet, if any — caller must recycle its buffer. */
    fun publish(packet: FramePacket): FramePacket? {
        val displaced = slot.getAndSet(packet)
        wake.trySend(Unit)
        return displaced
    }

    /** Worker. Suspends until a packet is available; returns null once [close] is called. */
    suspend fun take(): FramePacket? {
        while (true) {
            slot.getAndSet(null)?.let { return it }
            val result = wake.receiveCatching()
            if (result.isClosed) {
                // Drain any packet that arrived between the last take and close.
                return slot.getAndSet(null)
            }
        }
    }

    /** Remove and return the in-slot packet without blocking (used during shutdown drain). */
    fun drain(): FramePacket? = slot.getAndSet(null)

    /** Signals the worker to finish; [take] returns null afterwards. */
    fun close() {
        wake.close()
    }
}
