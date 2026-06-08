package com.lanyx.mapper.gl

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import com.lanyx.mapper.ar.FrameGeometry
import com.lanyx.mapper.pipeline.CaptureCoordinator
import com.lanyx.mapper.util.Tags
import timber.log.Timber
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * The GLSurfaceView renderer that drives ARCore. Each frame, on the GL thread:
 *   setCameraTextureName → (setDisplayGeometry if needed) → session.update() → draw camera
 *   background → draw mask overlay → hand the frame to the capture pipeline.
 *
 * The render mode is RENDERMODE_CONTINUOUSLY and the session uses UpdateMode.BLOCKING, so the loop
 * is paced by the camera frame rate. Never blocks on inference.
 */
class CameraGLRenderer(
    private val context: Context,
    private val sessionProvider: () -> Session?,
    private val coordinator: CaptureCoordinator,
    /** Returns the current display rotation as a Surface.ROTATION_* constant. */
    private val displayRotationProvider: () -> Int,
) : GLSurfaceView.Renderer {

    private var background: BackgroundRenderer? = null
    private var overlay: MaskOverlayRenderer? = null
    private var dim: DimRenderer? = null
    private var viewportW = 0
    private var viewportH = 0

    /** Set true if shader/GL initialisation failed; the UI surfaces this instead of black-screening. */
    @Volatile
    var initFailed: Boolean = false
        private set

    @Volatile
    private var pendingGeometry = true

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.04f, 0.04f, 0.045f, 1f)
        try {
            background = BackgroundRenderer(context)
            overlay = MaskOverlayRenderer(context)
            dim = DimRenderer()
            initFailed = false
        } catch (e: Exception) {
            Timber.tag(Tags.GL).e(e, "Failed to initialise GL renderers")
            initFailed = true
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        viewportW = width
        viewportH = height
        pendingGeometry = true
    }

    /** Called by the Activity when the display rotation may have changed. */
    fun requestDisplayGeometryUpdate() {
        pendingGeometry = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val session = sessionProvider() ?: return
        val bg = background ?: return

        try {
            session.setCameraTextureName(bg.textureId)

            if (pendingGeometry && viewportW > 0 && viewportH > 0) {
                val rotation = displayRotationProvider()
                session.setDisplayGeometry(rotation, viewportW, viewportH)
                coordinator.setDisplayRotation(FrameGeometry.rotationToDegrees(rotation))
                pendingGeometry = false
            }

            val frame = session.update()

            if (frame.hasDisplayGeometryChanged()) bg.updateTexCoords(frame) else bg.ensureTexCoords(frame)
            bg.draw()

            val mode = coordinator.overlayMode
            if (mode != CaptureCoordinator.OverlayMode.HIDDEN) {
                val base = coordinator.overlayOpacity
                if (mode == CaptureCoordinator.OverlayMode.FULLSCREEN) dim?.draw(0f, 0f, 0f, 0.62f)
                val alpha = if (mode == CaptureCoordinator.OverlayMode.FULLSCREEN) minOf(1f, base + 0.13f) else base
                coordinator.maskBus.latest()?.let { mask ->
                    overlay?.draw(mask, frame, COLOR_WHITE, COLOR_YELLOW, alpha)
                }
            }

            // Hand the frame to the capture pipeline (pose, ground, speed, inference handoff).
            coordinator.onArFrame(frame)
        } catch (e: SessionPausedException) {
            // Session paused between the null check and update — ignore this frame.
        } catch (e: CameraNotAvailableException) {
            Timber.tag(Tags.GL).w("Camera not available this frame")
        } catch (e: Exception) {
            Timber.tag(Tags.GL).e(e, "onDrawFrame error")
        }
    }

    private companion object {
        // Vivid, high-contrast segmentation colours: white markings → cyan, yellow markings → amber.
        val COLOR_WHITE = floatArrayOf(0.0f, 0.92f, 1.0f)
        val COLOR_YELLOW = floatArrayOf(1.0f, 0.78f, 0.12f)
    }
}
