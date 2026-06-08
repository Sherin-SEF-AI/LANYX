package com.lanyx.mapper.gl

import android.content.Context
import android.opengl.GLES30
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.lanyx.mapper.geometry.ImageTransform
import com.lanyx.mapper.pipeline.MaskFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the latest detection mask as a semi-transparent accent overlay, **registered to the camera
 * image** (not stretched). The mask is produced in the display-up processing frame; each of its four
 * corners is mapped back to the sensor IMAGE_PIXELS frame (via [ImageTransform]) and then to screen
 * NDC with `Frame.transformCoordinates2d(IMAGE_PIXELS → OPENGL_NDC)` — the same crop/rotation/FOV
 * ARCore applies to the camera background — so the overlay tracks the camera exactly.
 */
class MaskOverlayRenderer(context: Context) {

    private val program: Int = GlUtil.buildProgram(
        GlUtil.loadAsset(context, "shaders/mask_overlay.vert"),
        GlUtil.loadAsset(context, "shaders/mask_overlay.frag"),
    )
    private val aPosition = GLES30.glGetAttribLocation(program, "a_Position")
    private val aTexCoord = GLES30.glGetAttribLocation(program, "a_TexCoord")
    private val uMask = GLES30.glGetUniformLocation(program, "u_Mask")
    private val uColorWhite = GLES30.glGetUniformLocation(program, "u_ColorWhite")
    private val uColorYellow = GLES30.glGetUniformLocation(program, "u_ColorYellow")
    private val uAlpha = GLES30.glGetUniformLocation(program, "u_Alpha")

    private val textureId = GlUtil.create2dTexture()

    // Triangle-strip corner order: (0,0), (W,0), (0,H), (W,H) in processing pixels.
    // Texcoords pair each corner to the mask texture (row 0 = processing top).
    private val texBuffer = directFloatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    private val cornerImagePixels = directFloatBuffer(FloatArray(8)) // sensor IMAGE_PIXELS corners
    private val cornerNdc = directFloatBuffer(FloatArray(8))         // → OPENGL NDC

    private var lastGeneration = -1L
    private var texW = 0
    private var texH = 0

    // Cached ImageTransform (rebuilt only when mask/sensor dims or rotation change).
    private var transform: ImageTransform? = null
    private val scratch = FloatArray(2)

    fun draw(mask: MaskFrame, frame: Frame, colorWhite: FloatArray, colorYellow: FloatArray, alpha: Float) {
        if (mask.width <= 0 || mask.height <= 0 || mask.sensorW <= 0 || mask.sensorH <= 0) return
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)

        if (mask.generation != lastGeneration) {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            mask.buffer.rewind()
            if (mask.width != texW || mask.height != texH) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, mask.width, mask.height, 0,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, mask.buffer,
                )
                texW = mask.width; texH = mask.height
            } else {
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0, mask.width, mask.height,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, mask.buffer,
                )
            }
            lastGeneration = mask.generation
        }

        // Map the four processing-frame corners → sensor IMAGE_PIXELS → screen NDC.
        val t = transformFor(mask)
        fillCorner(0, t, 0f, 0f)
        fillCorner(1, t, mask.width.toFloat(), 0f)
        fillCorner(2, t, 0f, mask.height.toFloat())
        fillCorner(3, t, mask.width.toFloat(), mask.height.toFloat())
        cornerImagePixels.rewind()
        cornerNdc.rewind()
        frame.transformCoordinates2d(
            Coordinates2d.IMAGE_PIXELS, cornerImagePixels,
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, cornerNdc,
        )

        GLES30.glUniform1i(uMask, 0)
        GLES30.glUniform3f(uColorWhite, colorWhite[0], colorWhite[1], colorWhite[2])
        GLES30.glUniform3f(uColorYellow, colorYellow[0], colorYellow[1], colorYellow[2])
        GLES30.glUniform1f(uAlpha, alpha)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)

        cornerNdc.rewind()
        GLES30.glVertexAttribPointer(aPosition, 2, GLES30.GL_FLOAT, false, 0, cornerNdc)
        GLES30.glEnableVertexAttribArray(aPosition)
        texBuffer.rewind()
        GLES30.glVertexAttribPointer(aTexCoord, 2, GLES30.GL_FLOAT, false, 0, texBuffer)
        GLES30.glEnableVertexAttribArray(aTexCoord)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(aPosition)
        GLES30.glDisableVertexAttribArray(aTexCoord)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
    }

    private fun transformFor(mask: MaskFrame): ImageTransform {
        val t = transform
        if (t != null && t.srcW == mask.sensorW && t.srcH == mask.sensorH &&
            t.dstW == mask.width && t.dstH == mask.height && t.rotDeg == mask.rotationDeg
        ) {
            return t
        }
        return ImageTransform(mask.sensorW, mask.sensorH, mask.width, mask.height, mask.rotationDeg)
            .also { transform = it }
    }

    private fun fillCorner(index: Int, t: ImageTransform, pu: Float, pv: Float) {
        t.toSensor(pu, pv, scratch)
        cornerImagePixels.put(index * 2, scratch[0])
        cornerImagePixels.put(index * 2 + 1, scratch[1])
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            rewind()
        }
}
