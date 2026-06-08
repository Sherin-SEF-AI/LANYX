package com.lanyx.mapper.detect

/**
 * A reusable foreground mask in the display-up PROCESSING frame (row-major, `y*width + x`).
 * Cell values: `0` = background, `1` = white marking, `2` = yellow marking (any non-zero is foreground
 * for lifting/accumulation). [foregroundCount] tracks set pixels so callers can early-out cheaply.
 */
class BinaryMask(val width: Int, val height: Int) {

    val data: ByteArray = ByteArray(width * height)

    var foregroundCount: Int = 0
        private set

    fun clear() {
        if (foregroundCount != 0) {
            java.util.Arrays.fill(data, 0)
            foregroundCount = 0
        }
    }

    fun set(x: Int, y: Int) = set(x, y, 1)

    /** Set a foreground class value (1 = white, 2 = yellow). */
    fun set(x: Int, y: Int, value: Int) {
        val i = y * width + x
        if (data[i].toInt() == 0) {
            data[i] = value.toByte()
            foregroundCount++
        }
    }

    fun isSet(x: Int, y: Int): Boolean = data[y * width + x].toInt() != 0

    /** Recount foreground after an in-place edit (e.g. morphology that wrote [data] directly). */
    fun recount() {
        var c = 0
        for (b in data) if (b.toInt() != 0) c++
        foregroundCount = c
    }
}
