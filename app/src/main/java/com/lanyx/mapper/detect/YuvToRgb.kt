package com.lanyx.mapper.detect

import com.lanyx.mapper.geometry.ImageTransform
import java.nio.ByteBuffer

/**
 * Converts a copied YUV_420_888 frame straight into the display-up PROCESSING ARGB buffer in a
 * single pass: for each processing pixel it inverse-maps through the [ImageTransform] to a sensor
 * pixel, samples Y/U/V honouring per-plane row/pixel strides, and applies the video-range BT.601
 * transform. Fusing rotate+resize+colour-convert avoids ever materialising a full-resolution sensor
 * RGB buffer.
 *
 * The notorious YUV_420_888 trap is the chroma **pixelStride** (often 2 for semi-planar NV12/NV21
 * exposed as separate planes) and **rowStride** (>= width). Both are honoured below.
 */
object YuvToRgb {

    @Suppress("LongParameterList")
    fun convert(
        yuv: ByteBuffer,
        yOffset: Int, yRowStride: Int, yPixelStride: Int,
        uOffset: Int, uRowStride: Int, uPixelStride: Int,
        vOffset: Int, vRowStride: Int, vPixelStride: Int,
        sensorW: Int, sensorH: Int,
        transform: ImageTransform,
        outRgb: IntArray,
    ) {
        val dstW = transform.dstW
        val dstH = transform.dstH
        val sensorPt = FloatArray(2)
        val maxX = sensorW - 1
        val maxY = sensorH - 1

        var dstIndex = 0
        for (pv in 0 until dstH) {
            for (pu in 0 until dstW) {
                transform.toSensor(pu + 0.5f, pv + 0.5f, sensorPt)
                var us = sensorPt[0].toInt()
                var vs = sensorPt[1].toInt()
                if (us < 0) us = 0 else if (us > maxX) us = maxX
                if (vs < 0) vs = 0 else if (vs > maxY) vs = maxY

                val y = (yuv.get(yOffset + vs * yRowStride + us * yPixelStride).toInt() and 0xFF)
                val uvRow = vs shr 1
                val uvCol = us shr 1
                val u = (yuv.get(uOffset + uvRow * uRowStride + uvCol * uPixelStride).toInt() and 0xFF)
                val v = (yuv.get(vOffset + uvRow * vRowStride + uvCol * vPixelStride).toInt() and 0xFF)

                // Video-range BT.601 (integer, fixed-point).
                val c = y - 16
                val d = u - 128
                val e = v - 128
                var r = (298 * c + 409 * e + 128) shr 8
                var g = (298 * c - 100 * d - 208 * e + 128) shr 8
                var b = (298 * c + 516 * d + 128) shr 8
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255

                outRgb[dstIndex++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
}
