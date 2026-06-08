package com.lanyx.mapper.map

/**
 * One occupied cell of the top-down density grid. Mutated atomically inside
 * `ConcurrentHashMap.compute` by the inference worker; fields are volatile so UI/render reads see a
 * consistent (never torn) value.
 *
 * Class is tracked as two independent weight accumulators ([whiteWeight]/[yellowWeight]); the cell's
 * total [weight] is their sum and [dominantClass] is whichever is larger (1 = white, 2 = yellow).
 */
class GridCell(
    @Volatile var whiteWeight: Float,
    @Volatile var yellowWeight: Float,
    @Volatile var lastSeen: Long,
) {
    /** Total reinforcement weight (drives the shading ramp). */
    val weight: Float get() = whiteWeight + yellowWeight

    /** 1 = white, 2 = yellow (ties → white). */
    val dominantClass: Int get() = if (yellowWeight > whiteWeight) 2 else 1
}
