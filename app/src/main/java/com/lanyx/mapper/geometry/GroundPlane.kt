package com.lanyx.mapper.geometry

/**
 * Establishes the flat ground-plane height from the camera's world Y.
 *
 * The ARCore world origin Y is arbitrary and the very first frames jump while VIO initialises, so we
 * do NOT sample frame 0. Instead we take the **median** of the camera world-Y over [stableFrames]
 * consecutive TRACKING frames, giving a robust [cameraLevelY]. The actual plane height is
 * `cameraLevelY − mountHeight`, computed on demand so a mount-height config change applies instantly.
 *
 * Single-writer (inference worker); [cameraLevelY] is volatile for UI reads.
 */
class GroundPlane(private val stableFrames: Int = 15) {

    private val window = ArrayList<Float>(stableFrames)

    @Volatile
    var cameraLevelY: Float = Float.NaN
        private set

    val isReady: Boolean get() = !cameraLevelY.isNaN()

    /** Frames collected so far toward leveling (for UI progress). */
    @Volatile
    var framesCollected: Int = 0
        private set

    /** Frames required to establish the ground plane (for UI progress). */
    val framesNeeded: Int get() = stableFrames

    /** Feed camera world-Y on a TRACKING frame. Returns true once [cameraLevelY] is established. */
    fun onTrackingFrame(cameraWorldY: Float): Boolean {
        if (isReady) return true
        window.add(cameraWorldY)
        framesCollected = window.size
        if (window.size >= stableFrames) {
            cameraLevelY = medianOf(window)
            window.clear()
            return true
        }
        return false
    }

    /** Called when tracking is lost before capture completes — restart accumulation. */
    fun onTrackingInterrupted() {
        if (!isReady) {
            window.clear()
            framesCollected = 0
        }
    }

    /** Full reset (e.g. session recreated). */
    fun reset() {
        window.clear()
        framesCollected = 0
        cameraLevelY = Float.NaN
    }

    /** Ground-plane world Y for a given mount height. NaN until [isReady]. */
    fun groundY(mountHeightM: Float): Float =
        if (isReady) cameraLevelY - mountHeightM else Float.NaN
}
