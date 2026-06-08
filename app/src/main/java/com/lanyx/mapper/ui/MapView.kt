package com.lanyx.mapper.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.core.content.ContextCompat
import com.lanyx.mapper.R
import com.lanyx.mapper.map.MapSource
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom top-down lane map. Cells are rendered into an offscreen world-space [Bitmap] rebuilt off the
 * UI thread (via [buildCache]) and blitted with the current pan/zoom matrix in [onDraw] — so per-frame
 * cost stays O(viewport), not O(cells). The ego trajectory and pose marker are drawn live on top.
 *
 * Gestures: pinch-zoom and pan (panning drops "follow vehicle"). Coordinates: world X → screen right,
 * world Z → screen down.
 */
class MapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    @Volatile
    var source: MapSource? = null

    var followMode: Boolean = true
        set(value) {
            if (!value && field) syncManualToCenter()
            field = value
            invalidate()
        }

    /** Notified when follow mode is disabled by a user pan, so the UI can update its toggle. */
    var onFollowChanged: ((Boolean) -> Unit)? = null

    private var userScale = BASE_SCALE
    private var manualCx = 0f
    private var manualCz = 0f

    // Cached world-space cell bitmap + its placement. Reused across rebuilds when dims are unchanged.
    @Volatile private var cacheBitmap: Bitmap? = null
    @Volatile private var cacheWx0 = 0f
    @Volatile private var cacheWz0 = 0f
    @Volatile private var cacheScale = 1f
    @Volatile private var cacheCellCount = -1
    private var cachePixels = IntArray(0) // scratch reused by buildCache (off-UI-thread)
    // Two bitmaps double-buffered: the worker writes the inactive one, then publishes it via
    // cacheBitmap; the UI thread always reads a complete bitmap (no write-during-draw tear).
    private val cacheBitmaps = arrayOfNulls<Bitmap>(2)
    private var cacheBmpIdx = 0

    private val bgColor = ContextCompat.getColor(context, R.color.surface_black)
    private val gridColor = ContextCompat.getColor(context, R.color.map_grid)
    private val cellLow = ContextCompat.getColor(context, R.color.map_cell_low)
    private val cellHigh = ContextCompat.getColor(context, R.color.map_cell_high)
    private val trajColor = ContextCompat.getColor(context, R.color.trajectory)
    private val accentColor = ContextCompat.getColor(context, R.color.accent)
    private val textColor = ContextCompat.getColor(context, R.color.text_secondary)

    private val cellPaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val gridPaint = Paint().apply { color = gridColor; strokeWidth = 1f; isAntiAlias = false }
    private val trajPaint = Paint().apply {
        color = trajColor; style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true
    }
    private val poseFill = Paint().apply { color = accentColor; style = Paint.Style.FILL; isAntiAlias = true }
    private val scaleTextPaint = Paint().apply {
        color = textColor; textSize = 22f; isAntiAlias = true
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val scaleBarPaint = Paint().apply { color = textColor; strokeWidth = 2f }
    private val hintPaint = Paint().apply {
        color = textColor; textSize = 28f; isAntiAlias = true
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val tmpPath = Path()
    private val tmpMatrix = Matrix()

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            userScale = (userScale * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (followMode) {
                syncManualToCenter()
                followMode = false
                onFollowChanged?.invoke(false)
            }
            manualCx += distanceX / userScale
            manualCz += distanceY / userScale
            invalidate()
            return true
        }
    })

    private fun syncManualToCenter() {
        manualCx = centerX()
        manualCz = centerZ()
    }

    private fun centerX(): Float {
        val s = source
        return if (followMode && s != null && s.hasPose) s.poseX else manualCx
    }

    private fun centerZ(): Float {
        val s = source
        return if (followMode && s != null && s.hasPose) s.poseZ else manualCz
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
        return true
    }

    /**
     * Rebuilds the cached cell bitmap. Safe to call off the UI thread (creates a Bitmap and posts an
     * invalidate). No-op if the cell count is unchanged.
     */
    fun buildCache(force: Boolean = false) {
        val src = source ?: return
        val map = src.laneMap
        val count = map.size
        if (!force && count == cacheCellCount) return
        cacheCellCount = count

        if (count == 0 || map.minX.isNaN()) {
            cacheBitmap = null
            postInvalidate()
            return
        }

        val margin = 1f
        val wx0 = map.minX - margin
        val wz0 = map.minZ - margin
        val extentX = (map.maxX - map.minX + 2 * margin).coerceAtLeast(0.5f)
        val extentZ = (map.maxZ - map.minZ + 2 * margin).coerceAtLeast(0.5f)

        var bmScale = 2f / map.cellSizeM // ~2 px per cell
        var w = (extentX * bmScale).toInt()
        var h = (extentZ * bmScale).toInt()
        if (w > CACHE_MAX_DIM || h > CACHE_MAX_DIM) {
            bmScale = minOf(CACHE_MAX_DIM / extentX, CACHE_MAX_DIM / extentZ)
            w = (extentX * bmScale).toInt()
            h = (extentZ * bmScale).toInt()
        }
        w = w.coerceIn(1, CACHE_MAX_DIM)
        h = h.coerceIn(1, CACHE_MAX_DIM)

        val n = w * h
        val pixels = if (cachePixels.size == n) cachePixels.also { it.fill(0) } else IntArray(n)
        cachePixels = pixels
        map.forEachCell { cx, cz, weight, _ ->
            val px = ((cx - wx0) * bmScale).toInt()
            val py = ((cz - wz0) * bmScale).toInt()
            val color = rampColor(weight)
            stampBlock(pixels, w, h, px, py, color)
        }

        // Write into the inactive double-buffer (reallocate both if dims changed), then publish it.
        var target = cacheBitmaps[cacheBmpIdx]
        if (target == null || target.width != w || target.height != h) {
            cacheBitmaps[0] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            cacheBitmaps[1] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            cacheBmpIdx = 0
            target = cacheBitmaps[0]
        }
        val bmp = target!!
        cacheBmpIdx = cacheBmpIdx xor 1
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        // Publish placement BEFORE the bitmap reference, so onDraw never pairs the new bitmap with
        // stale scale/origin.
        cacheWx0 = wx0
        cacheWz0 = wz0
        cacheScale = bmScale
        cacheBitmap = bmp
        postInvalidate()
    }

    private fun stampBlock(pixels: IntArray, w: Int, h: Int, px: Int, py: Int, color: Int) {
        var yy = py
        while (yy <= py + 1) {
            var xx = px
            while (xx <= px + 1) {
                if (xx in 0 until w && yy in 0 until h) pixels[yy * w + xx] = color
                xx++
            }
            yy++
        }
    }

    private fun rampColor(weight: Float): Int {
        val t = (weight / WEIGHT_REF).coerceIn(0f, 1f)
        val r = lerp(Color.red(cellLow), Color.red(cellHigh), t)
        val g = lerp(Color.green(cellLow), Color.green(cellHigh), t)
        val b = lerp(Color.blue(cellLow), Color.blue(cellHigh), t)
        return Color.argb(255, r, g, b)
    }

    private fun lerp(a: Int, b: Int, t: Float): Int = (a + (b - a) * t).toInt().coerceIn(0, 255)

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(bgColor)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val scale = userScale
        val cx = centerX()
        val cz = centerZ()

        drawGrid(canvas, cx, cz, scale, w, h)

        val bmp = cacheBitmap
        if (bmp != null) {
            val s = scale / cacheScale
            tmpMatrix.reset()
            tmpMatrix.setScale(s, s)
            tmpMatrix.postTranslate(w / 2f + (cacheWx0 - cx) * scale, h / 2f + (cacheWz0 - cz) * scale)
            canvas.drawBitmap(bmp, tmpMatrix, cellPaint)
        }

        drawTrajectory(canvas, cx, cz, scale, w, h)
        drawPose(canvas, cx, cz, scale, w, h)
        drawScaleBar(canvas, scale, w, h)

        // Empty-state guidance until the map starts accumulating.
        val src = source
        if (bmp == null && (src == null || !src.hasPose || src.laneMap.size == 0)) {
            canvas.drawText(EMPTY_HINT, w / 2f, h / 2f, hintPaint)
        }
    }

    private fun drawGrid(canvas: Canvas, cx: Float, cz: Float, scale: Float, w: Float, h: Float) {
        val step = niceStep(TARGET_GRID_PX / scale)
        val halfWMeters = (w / 2f) / scale
        val halfHMeters = (h / 2f) / scale
        var gx = kotlin.math.floor((cx - halfWMeters) / step) * step
        while (gx <= cx + halfWMeters) {
            val sx = w / 2f + (gx - cx) * scale
            canvas.drawLine(sx, 0f, sx, h, gridPaint)
            gx += step
        }
        var gz = kotlin.math.floor((cz - halfHMeters) / step) * step
        while (gz <= cz + halfHMeters) {
            val sy = h / 2f + (gz - cz) * scale
            canvas.drawLine(0f, sy, w, sy, gridPaint)
            gz += step
        }
    }

    private fun drawTrajectory(canvas: Canvas, cx: Float, cz: Float, scale: Float, w: Float, h: Float) {
        val src = source ?: return
        val pts = src.trajectory.snapshot()
        val n = pts.size / 2
        if (n < 2) return
        val step = if (n > MAX_TRAJ_DRAW) n / MAX_TRAJ_DRAW else 1
        tmpPath.reset()
        var i = 0
        var firstDone = false
        while (i < n) {
            val wx = pts[i * 2]
            val wz = pts[i * 2 + 1]
            val sx = w / 2f + (wx - cx) * scale
            val sy = h / 2f + (wz - cz) * scale
            if (!firstDone) {
                tmpPath.moveTo(sx, sy); firstDone = true
            } else {
                tmpPath.lineTo(sx, sy)
            }
            i += step
        }
        canvas.drawPath(tmpPath, trajPaint)
    }

    private fun drawPose(canvas: Canvas, cx: Float, cz: Float, scale: Float, w: Float, h: Float) {
        val src = source ?: return
        if (!src.hasPose) return
        val sx = w / 2f + (src.poseX - cx) * scale
        val sy = h / 2f + (src.poseZ - cz) * scale
        val angle = atan2(src.forwardZ, src.forwardX) // screen: x right, y(=z) down
        val len = 22f
        val wid = 13f
        val ca = cos(angle)
        val sa = sin(angle)
        // Triangle: tip ahead, two tail corners.
        val tipX = sx + ca * len; val tipY = sy + sa * len
        val leftX = sx - ca * (len * 0.5f) - sa * wid
        val leftY = sy - sa * (len * 0.5f) + ca * wid
        val rightX = sx - ca * (len * 0.5f) + sa * wid
        val rightY = sy - sa * (len * 0.5f) - ca * wid
        tmpPath.reset()
        tmpPath.moveTo(tipX, tipY)
        tmpPath.lineTo(leftX, leftY)
        tmpPath.lineTo(rightX, rightY)
        tmpPath.close()
        canvas.drawPath(tmpPath, poseFill)
        canvas.drawCircle(sx, sy, 3f, poseFill)
    }

    private fun drawScaleBar(canvas: Canvas, scale: Float, w: Float, h: Float) {
        val meters = niceStep(80f / scale)
        val px = meters * scale
        val x0 = 24f
        val y0 = h - 28f
        canvas.drawLine(x0, y0, x0 + px, y0, scaleBarPaint)
        canvas.drawLine(x0, y0 - 6f, x0, y0 + 6f, scaleBarPaint)
        canvas.drawLine(x0 + px, y0 - 6f, x0 + px, y0 + 6f, scaleBarPaint)
        val label = if (meters >= 1f) "${meters.toInt()} m" else "${meters} m"
        canvas.drawText(label, x0, y0 - 10f, scaleTextPaint)
    }

    private fun niceStep(target: Float): Float {
        if (target <= 0f) return 1f
        val steps = floatArrayOf(0.2f, 0.5f, 1f, 2f, 5f, 10f, 20f, 50f, 100f, 200f, 500f)
        for (s in steps) if (s >= target) return s
        return 1000f
    }

    /** Render the current view to a bitmap for export (call on the UI thread). */
    fun snapshotBitmap(): Bitmap {
        val b = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        draw(Canvas(b))
        return b
    }

    companion object {
        private const val BASE_SCALE = 24f      // px per metre
        private const val MIN_SCALE = 3f
        private const val MAX_SCALE = 160f
        private const val CACHE_MAX_DIM = 2048
        private const val WEIGHT_REF = 8f       // weight at which a cell reaches full brightness
        private const val TARGET_GRID_PX = 64f
        private const val EMPTY_HINT = "Press START to begin mapping"
        private const val MAX_TRAJ_DRAW = 2000
    }
}
