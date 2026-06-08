package com.lanyx.mapper.map

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Top-down density grid in the world X–Z plane. Repeated observations of the same ground location
 * reinforce one cell (implicit aggregation that also bounds memory).
 *
 * Thread-safety: the single inference worker writes via [addHit]/[clear]; UI/render/export read via
 * [forEachCell]/[size]. The backing [ConcurrentHashMap] supports weakly-consistent iteration, and
 * [GridCell] fields are volatile, so readers never see torn values. Per-key updates are atomic via
 * [ConcurrentHashMap.compute].
 *
 * Bounds are maintained by the writer only and exposed volatile for auto-fit.
 */
class LaneMap(
    @Volatile var cellSizeM: Float,
    @Volatile var maxCells: Int,
) {
    private val cells = ConcurrentHashMap<Long, GridCell>()

    val size: Int get() = cells.size

    @Volatile var minX: Float = Float.NaN; private set
    @Volatile var maxX: Float = Float.NaN; private set
    @Volatile var minZ: Float = Float.NaN; private set
    @Volatile var maxZ: Float = Float.NaN; private set

    /** Add one weighted observation of class [cls] (1=white, 2=yellow) at world (x,z). Writer only. */
    fun addHit(x: Float, z: Float, nowMs: Long, cls: Int, weight: Float = 1f) {
        val cs = cellSizeM
        val ix = floor(x / cs).toInt()
        val iz = floor(z / cs).toInt()
        val key = CellKey.pack(ix, iz)
        cells.compute(key) { _, existing ->
            if (existing == null) {
                val w = weight.coerceAtMost(MAX_WEIGHT)
                if (cls == 2) GridCell(0f, w, nowMs) else GridCell(w, 0f, nowMs)
            } else {
                if (cls == 2) existing.yellowWeight += weight else existing.whiteWeight += weight
                clampSum(existing)
                existing.lastSeen = nowMs
                existing
            }
        }
        updateBounds(x, z)
        if (cells.size > maxCells) evictOldest()
    }

    /** Directly insert a cell by grid index (used to restore a saved session). Writer thread only. */
    fun restoreCell(ix: Int, iz: Int, whiteWeight: Float, yellowWeight: Float, lastSeen: Long) {
        val cell = GridCell(whiteWeight.coerceAtLeast(0f), yellowWeight.coerceAtLeast(0f), lastSeen)
        clampSum(cell)
        cells[CellKey.pack(ix, iz)] = cell
        val cs = cellSizeM
        updateBounds((ix + 0.5f) * cs, (iz + 0.5f) * cs)
    }

    /** Clamp the cell's total weight to [MAX_WEIGHT], scaling both components to preserve the ratio. */
    @PublishedApi
    internal fun clampSum(cell: GridCell) {
        val sum = cell.whiteWeight + cell.yellowWeight
        if (sum > MAX_WEIGHT) {
            val s = MAX_WEIGHT / sum
            cell.whiteWeight *= s
            cell.yellowWeight *= s
        }
    }

    private fun updateBounds(x: Float, z: Float) {
        if (minX.isNaN()) {
            minX = x; maxX = x; minZ = z; maxZ = z
        } else {
            if (x < minX) minX = x else if (x > maxX) maxX = x
            if (z < minZ) minZ = z else if (z > maxZ) maxZ = z
        }
    }

    /** Evict the oldest cells (by lastSeen) down to ~90% of [maxCells]. Writer thread only. */
    private fun evictOldest() {
        val target = (maxCells * 0.9f).toInt()
        val toRemove = cells.size - target
        if (toRemove <= 0) return
        val times = LongArray(cells.size)
        var i = 0
        for (c in cells.values) {
            if (i < times.size) times[i++] = c.lastSeen
        }
        times.sort()
        val cutoff = times[toRemove.coerceIn(0, times.size - 1)]
        var removed = 0
        val it = cells.entries.iterator()
        while (it.hasNext() && removed < toRemove) {
            val e = it.next()
            if (e.value.lastSeen <= cutoff) {
                it.remove()
                removed++
            }
        }
    }

    fun clear() {
        cells.clear()
        minX = Float.NaN; maxX = Float.NaN; minZ = Float.NaN; maxZ = Float.NaN
    }

    /**
     * Iterate occupied cells. [action] receives the cell-center world coords and the cell's
     * weight/lastSeen. Safe to call concurrently with writes (weakly consistent).
     */
    inline fun forEachCell(action: (cx: Float, cz: Float, weight: Float, lastSeen: Long) -> Unit) {
        val cs = cellSizeM
        forEachEntry { key, weight, lastSeen ->
            val cx = (CellKey.ix(key) + 0.5f) * cs
            val cz = (CellKey.iz(key) + 0.5f) * cs
            action(cx, cz, weight, lastSeen)
        }
    }

    /** Lower-level entry iteration (used by [forEachCell] and export). */
    inline fun forEachEntry(action: (key: Long, weight: Float, lastSeen: Long) -> Unit) {
        for (e in entriesView()) {
            val v = e.value
            action(e.key, v.weight, v.lastSeen)
        }
    }

    /** Class-aware entry iteration (white/yellow weights) — used by the vectorizer and persistence. */
    inline fun forEachEntryClassed(
        action: (key: Long, whiteWeight: Float, yellowWeight: Float, lastSeen: Long) -> Unit,
    ) {
        for (e in entriesView()) {
            val v = e.value
            action(e.key, v.whiteWeight, v.yellowWeight, v.lastSeen)
        }
    }

    @PublishedApi
    internal fun entriesView(): Set<Map.Entry<Long, GridCell>> = cells.entries

    companion object {
        /** Upper bound on a single cell's weight (keeps the shading ramp meaningful). */
        const val MAX_WEIGHT = 64f
    }
}
