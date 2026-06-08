package com.lanyx.mapper.util

/**
 * Thread-safe sliding-window rate counter. [tick] is called once per event (frame / inference);
 * [fps] reports the number of events in the trailing [windowNanos] scaled to per-second.
 *
 * Designed for one writer (the thread emitting events) and many readers (UI), so [fps] is volatile
 * and [tick] is synchronized on the internal deque.
 */
class FpsCounter(private val windowNanos: Long = 1_000_000_000L) {

    private val timestamps = ArrayDeque<Long>()

    @Volatile
    var fps: Float = 0f
        private set

    @Synchronized
    fun tick(nowNanos: Long = System.nanoTime()) {
        timestamps.addLast(nowNanos)
        val cutoff = nowNanos - windowNanos
        while (timestamps.isNotEmpty() && timestamps.first() < cutoff) {
            timestamps.removeFirst()
        }
        fps = timestamps.size.toFloat() * 1_000_000_000f / windowNanos
    }

    @Synchronized
    fun reset() {
        timestamps.clear()
        fps = 0f
    }
}
