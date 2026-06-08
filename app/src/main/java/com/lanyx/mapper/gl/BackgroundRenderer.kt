package com.lanyx.mapper.gl

import android.content.Context
import android.opengl.GLES30
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Canonical ARCore camera background: draws the GL_TEXTURE_EXTERNAL_OES camera texture on a
 * full-screen NDC quad. Texture coordinates are produced by ARCore via
 * `Frame.transformCoordinates2d(OPENGL_NDC → TEXTURE_NORMALIZED)`, recomputed only when the display
 * geometry changes. Must be constructed on the GL thread (creates GL objects).
 */
class BackgroundRenderer(context: Context) {

    val textureId: Int = GlUtil.createExternalOesTexture()

    private val program: Int = GlUtil.buildProgram(
        GlUtil.loadAsset(context, "shaders/camera_bg.vert"),
        GlUtil.loadAsset(context, "shaders/camera_bg.frag"),
    )
    private val aPosition = GLES30.glGetAttribLocation(program, "a_Position")
    private val aTexCoord = GLES30.glGetAttribLocation(program, "a_TexCoord")
    private val uTexture = GLES30.glGetUniformLocation(program, "u_Texture")

    private val ndcBuffer: FloatBuffer = directFloatBuffer(NDC_QUAD)
    private val texBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(NDC_QUAD.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var hasTexCoords = false

    fun updateTexCoords(frame: Frame) {
        ndcBuffer.rewind()
        texBuffer.rewind()
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, ndcBuffer,
            Coordinates2d.TEXTURE_NORMALIZED, texBuffer,
        )
        hasTexCoords = true
    }

    fun ensureTexCoords(frame: Frame) {
        if (!hasTexCoords) updateTexCoords(frame)
    }

    fun draw() {
        if (!hasTexCoords) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GlUtil.EXTERNAL_OES, textureId)
        GLES30.glUniform1i(uTexture, 0)

        ndcBuffer.rewind()
        GLES30.glVertexAttribPointer(aPosition, 2, GLES30.GL_FLOAT, false, 0, ndcBuffer)
        GLES30.glEnableVertexAttribArray(aPosition)

        texBuffer.rewind()
        GLES30.glVertexAttribPointer(aTexCoord, 2, GLES30.GL_FLOAT, false, 0, texBuffer)
        GLES30.glEnableVertexAttribArray(aTexCoord)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(aPosition)
        GLES30.glDisableVertexAttribArray(aTexCoord)
        GLES30.glDepthMask(true)
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            rewind()
        }

    companion object {
        // Full-screen quad as a triangle strip.
        private val NDC_QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    }
}
