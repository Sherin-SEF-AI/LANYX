package com.lanyx.mapper.detect

import com.lanyx.mapper.util.Tags
import timber.log.Timber

/**
 * Pure-Kotlin lane-marking detector — the day-one default that needs no model file and no OpenCV.
 *
 * Stage 1 (per-pixel): gate white (low saturation, value above an Otsu-adaptive brightness floor) and
 * yellow (high R+G, low B) pixels within the lower ROI.
 *
 * Stage 2 (shape): connected-component analysis keeps only **lane-like** blobs — thin/elongated,
 * within a sane size band — and rejects big bright regions (walls, sky, ceilings, glare) and tiny
 * specks. A whole-frame overexposure guard drops frames that are mostly "bright" (e.g. a white wall).
 * This is what stops the map from accumulating every bright surface; the geometric range gate in the
 * lifter is still the final backstop.
 */
class ClassicalLaneDetector(
    override val inputWidth: Int = 384,
    override val inputHeight: Int = 216,
) : LaneDetector {

    override val name: String = "CLASSICAL"

    private val n = inputWidth * inputHeight
    private val histogram = IntArray(256)

    /** Mean scene brightness (0..255) of the last ROI, set by [otsuOnValue]; drives yellow adaptation. */
    private var sceneMeanValue: Int = 128

    // Connected-component scratch (allocated once; the detector runs on a single worker thread).
    private val labels = IntArray(n)
    private val parent = IntArray(n + 1)
    private val compArea = IntArray(n + 1)
    private val compMinX = IntArray(n + 1)
    private val compMaxX = IntArray(n + 1)
    private val compMinY = IntArray(n + 1)
    private val compMaxY = IntArray(n + 1)
    private val compKeep = BooleanArray(n + 1)

    override fun detect(
        rgb: IntArray,
        mask: BinaryMask,
        roiStartY: Int,
        threshold: Float,
        applyShapeFilter: Boolean,
    ) {
        require(mask.width == inputWidth && mask.height == inputHeight) {
            "mask dims ${mask.width}x${mask.height} != detector ${inputWidth}x$inputHeight"
        }
        mask.clear()
        val w = inputWidth
        val h = inputHeight
        val roi = roiStartY.coerceIn(0, h)

        val otsu = otsuOnValue(rgb, w, roi, h) // also updates sceneMeanValue
        val whiteFloor = maxOf(otsu, ((0.40f + 0.30f * threshold) * 255f).toInt()) // white path: Otsu-adaptive
        // Brightness-adaptive yellow gate (+ mild white-saturation widen) for day/night/rain.
        val adapt = adaptThresholds(sceneMeanValue)
        val sWhiteMax = adapt[0]    // S (0..255) below this is "white/grey"
        val vYellowMin = adapt[1]
        val yellowScoreMin = adapt[2]

        var y = roi
        while (y < h) {
            var x = 0
            val rowBase = y * w
            while (x < w) {
                val p = rgb[rowBase + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF

                val maxc = if (r > g) (if (r > b) r else b) else (if (g > b) g else b)
                val minc = if (r < g) (if (r < b) r else b) else (if (g < b) g else b)
                val delta = maxc - minc
                val sat = if (maxc == 0) 0 else (delta * 255) / maxc // 0..255

                var cls = 0 // 0 = none, 1 = white, 2 = yellow
                if (sat < sWhiteMax && maxc >= whiteFloor) {
                    cls = 1 // white marking
                } else if (maxc >= vYellowMin && sat >= 77 /* ~0.30*255 */) {
                    // Integer yellow test (avoids per-pixel float hue): yellow = high R+G, low B.
                    if ((r + g - 2 * b) >= yellowScoreMin && r >= b && g >= b) {
                        cls = 2 // yellow marking
                    }
                }
                if (cls != 0) mask.set(x, y, cls)
                x++
            }
            y++
        }

        if (applyShapeFilter) filterLaneShapes(mask, roi)
    }

    /** Otsu threshold over the HSV "value" (= max channel) within the ROI. */
    private fun otsuOnValue(rgb: IntArray, w: Int, roiStart: Int, h: Int): Int {
        java.util.Arrays.fill(histogram, 0)
        var total = 0
        var y = roiStart
        while (y < h) {
            var i = y * w
            val end = i + w
            while (i < end) {
                val p = rgb[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val maxc = if (r > g) (if (r > b) r else b) else (if (g > b) g else b)
                histogram[maxc]++
                total++
                i++
            }
            y++
        }
        if (total == 0) { sceneMeanValue = 128; return 128 }

        var sum = 0.0
        for (t in 0..255) sum += t.toDouble() * histogram[t]
        sceneMeanValue = (sum / total).toInt().coerceIn(0, 255)
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var threshold = 128
        for (t in 0..255) {
            wB += histogram[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * histogram[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                threshold = t
            }
        }
        return threshold
    }

    /**
     * Keep only lane-like connected components (8-connectivity, two-pass + union-find). Rejects big
     * bright blobs, blobby (non-elongated) regions, and tiny specks; clears the whole frame if it's
     * mostly bright (overexposed / facing a wall).
     */
    private fun filterLaneShapes(mask: BinaryMask, roi: Int) {
        val fg = mask.foregroundCount
        if (fg == 0) return
        val w = mask.width
        val h = mask.height
        val data = mask.data
        val roiPixels = (h - roi) * w

        if (fg > (roiPixels * MAX_FG_FRACTION).toInt()) {
            mask.clear() // overexposed / dominated by a bright surface → not lanes
            return
        }
        val maxArea = (roiPixels * MAX_AREA_FRACTION).toInt().coerceAtLeast(MIN_COMPONENT_AREA + 1)

        // Pass 1: provisional labels + unions.
        var next = 1
        var y = roi
        while (y < h) {
            var x = 0
            val rowBase = y * w
            while (x < w) {
                val idx = rowBase + x
                if (data[idx].toInt() == 0) {
                    labels[idx] = 0
                } else {
                    var lbl = 0
                    if (x > 0) lbl = consider(lbl, labels[idx - 1])
                    if (y > roi) {
                        if (x > 0) lbl = consider(lbl, labels[idx - w - 1])
                        lbl = consider(lbl, labels[idx - w])
                        if (x < w - 1) lbl = consider(lbl, labels[idx - w + 1])
                    }
                    if (lbl == 0) {
                        lbl = next
                        parent[next] = next
                        next++
                    }
                    labels[idx] = lbl
                }
                x++
            }
            y++
        }

        // Pass 2: per-root stats.
        java.util.Arrays.fill(compArea, 1, next, 0)
        y = roi
        while (y < h) {
            var x = 0
            val rowBase = y * w
            while (x < w) {
                val idx = rowBase + x
                if (data[idx].toInt() != 0) {
                    val root = find(labels[idx])
                    if (compArea[root] == 0) {
                        compMinX[root] = x; compMaxX[root] = x
                        compMinY[root] = y; compMaxY[root] = y
                        compArea[root] = 1
                    } else {
                        if (x < compMinX[root]) compMinX[root] = x else if (x > compMaxX[root]) compMaxX[root] = x
                        if (y < compMinY[root]) compMinY[root] = y else if (y > compMaxY[root]) compMaxY[root] = y
                        compArea[root]++
                    }
                }
                x++
            }
            y++
        }

        // Decide keep per root.
        var i = 1
        while (i < next) {
            compKeep[i] = parent[i] == i &&
                isLaneShape(compArea[i], compMaxX[i] - compMinX[i] + 1, compMaxY[i] - compMinY[i] + 1, maxArea)
            i++
        }

        // Pass 3: clear pixels in rejected components.
        y = roi
        while (y < h) {
            var x = 0
            val rowBase = y * w
            while (x < w) {
                val idx = rowBase + x
                if (data[idx].toInt() != 0 && !compKeep[find(labels[idx])]) data[idx] = 0
                x++
            }
            y++
        }
        mask.recount()
    }

    private fun isLaneShape(area: Int, bw: Int, bh: Int, maxArea: Int): Boolean {
        if (area < MIN_COMPONENT_AREA) return false
        val longer = maxOf(bw, bh).toFloat()
        val shorter = minOf(bw, bh).coerceAtLeast(1).toFloat()
        val elong = longer / shorter
        if (elong < MIN_ELONGATION) return false
        // Big regions are only kept when strongly elongated (a long line), not blobby (a wall).
        if (area > maxArea && elong < STRONG_ELONGATION) return false
        return true
    }

    private fun consider(current: Int, neighbor: Int): Int {
        if (neighbor == 0) return current
        if (current == 0) return neighbor
        union(current, neighbor)
        return current
    }

    private fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) r = parent[r]
        var c = x
        while (parent[c] != c) {
            val nextC = parent[c]
            parent[c] = r
            c = nextC
        }
        return r
    }

    private fun union(a: Int, b: Int) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[rb] = ra
    }

    override fun close() {
        Timber.tag(Tags.DETECT).d("ClassicalLaneDetector closed")
    }

    companion object {
        /** Component shape gating. */
        const val MIN_COMPONENT_AREA = 6
        const val MAX_AREA_FRACTION = 0.06f      // a single component over 6% of ROI = blob, not a line
        const val MIN_ELONGATION = 2.2f          // bbox longer/shorter must be at least this
        const val STRONG_ELONGATION = 4.0f       // large components allowed only if very line-like
        const val MAX_FG_FRACTION = 0.55f        // >55% of ROI "bright" → overexposed, drop frame

        /**
         * Brightness-adaptive thresholds → [sWhiteMax, vYellowMin, yellowScoreMin]. Monotonic in scene
         * mean value: darker scenes (night/rain) lower the yellow floors and widen white saturation so
         * dim markings still register; bright scenes tighten them to reject glare/false yellows.
         */
        fun adaptThresholds(meanValue: Int): IntArray {
            val t = (meanValue / 255f).coerceIn(0f, 1f)
            return intArrayOf(
                lerp(60f, 45f, t).toInt(),               // sWhiteMax (S floor for "white/grey")
                (lerp(0.22f, 0.45f, t) * 255f).toInt(),  // vYellowMin (value floor for yellow)
                lerp(95f, 140f, t).toInt(),              // yellowScoreMin (r+g−2b bar)
            )
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
