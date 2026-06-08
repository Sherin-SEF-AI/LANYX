package com.lanyx.mapper.map

import kotlin.math.hypot

/**
 * Ego path as a polyline of world (x,z) positions. Points are decimated by [minSpacingM] so a long
 * drive stays bounded; if [maxPoints] is reached the path is halved (keep every 2nd point) and the
 * spacing doubled, so it degrades gracefully instead of growing without limit.
 *
 * Writer = inference worker (or coordinator); reader = UI/export. All access is synchronized.
 *
 * Performance: [snapshot] is called every UI frame; its result is cached and only rebuilt when the
 * point count changes, avoiding a per-frame `FloatArray` allocation (a major UI-thread GC source).
 */
class Trajectory(
    minSpacingM: Float = 0.25f,
    private val maxPoints: Int = 40_000,
) {
    private var spacing = minSpacingM
    private val xs = ArrayList<Float>()
    private val zs = ArrayList<Float>()

    private var cachedSnapshot: FloatArray? = null

    @Synchronized
    fun add(x: Float, z: Float) {
        if (xs.isNotEmpty()) {
            val dx = x - xs[xs.size - 1]
            val dz = z - zs[zs.size - 1]
            if (hypot(dx, dz) < spacing) return
        }
        xs.add(x); zs.add(z)
        cachedSnapshot = null
        if (xs.size > maxPoints) decimate()
    }

    private fun decimate() {
        var w = 0
        var r = 0
        while (r < xs.size) {
            if (r % 2 == 0) {
                xs[w] = xs[r]; zs[w] = zs[r]; w++
            }
            r++
        }
        while (xs.size > w) { xs.removeAt(xs.size - 1); zs.removeAt(zs.size - 1) }
        spacing *= 2f
        cachedSnapshot = null
    }

    @get:Synchronized
    val size: Int get() = xs.size

    /**
     * Returns a flat array [x0,z0,x1,z1,…] safe to read off-thread. The returned instance is cached
     * and reused until the trajectory changes — callers must NOT mutate it.
     */
    @Synchronized
    fun snapshot(): FloatArray {
        cachedSnapshot?.let { if (it.size == xs.size * 2) return it }
        val out = FloatArray(xs.size * 2)
        var i = 0
        for (k in xs.indices) {
            out[i++] = xs[k]
            out[i++] = zs[k]
        }
        cachedSnapshot = out
        return out
    }

    @Synchronized
    fun lastPoint(out: FloatArray): Boolean {
        if (xs.isEmpty()) return false
        out[0] = xs[xs.size - 1]
        out[1] = zs[zs.size - 1]
        return true
    }

    /** Replace all points (used when restoring a saved session). [points] is [x0,z0,x1,z1,…]. */
    @Synchronized
    fun restore(points: FloatArray) {
        xs.clear(); zs.clear()
        var i = 0
        while (i + 1 < points.size) {
            xs.add(points[i]); zs.add(points[i + 1])
            i += 2
        }
        cachedSnapshot = null
    }

    @Synchronized
    fun clear() {
        xs.clear(); zs.clear()
        cachedSnapshot = null
    }
}
