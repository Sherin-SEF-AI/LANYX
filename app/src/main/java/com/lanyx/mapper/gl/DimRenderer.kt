package com.lanyx.mapper.gl

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws a fullscreen solid colour quad with alpha — used to dim the camera background in the
 * fullscreen segmentation view so the mask overlay reads boldly. Tiny inline-shader program.
 */
class DimRenderer {

    private val program = GlUtil.buildProgram(VERT, FRAG)
    private val aPosition = GLES30.glGetAttribLocation(program, "a_Position")
    private val uColor = GLES30.glGetUniformLocation(program, "u_Color")

    // Fullscreen triangle strip in NDC.
    private val quad = directFloatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))

    fun draw(r: Float, g: Float, b: Float, a: Float) {
        GLES30.glUseProgram(program)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUniform4f(uColor, r, g, b, a)
        quad.rewind()
        GLES30.glVertexAttribPointer(aPosition, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glEnableVertexAttribArray(aPosition)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPosition)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values); rewind()
        }

    private companion object {
        const val VERT = "#version 300 es\n" +
            "in vec2 a_Position;\n" +
            "void main() { gl_Position = vec4(a_Position, 0.0, 1.0); }\n"
        const val FRAG = "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform vec4 u_Color;\n" +
            "out vec4 o_FragColor;\n" +
            "void main() { o_FragColor = u_Color; }\n"
    }
}
