package com.lanyx.mapper.pipeline

import com.lanyx.mapper.geometry.LiftReject
import java.util.concurrent.atomic.AtomicLong

/**
 * Per-gate counters — the cheapest debugging investment when the map looks empty. Tells you whether
 * pixels are being rejected for being above the horizon, out of range, etc., vs. never produced.
 * Lock-free for cross-thread reads from the stats bar.
 */
class RejectCounters {
    val accepted = AtomicLong()
    val aboveHorizon = AtomicLong()
    val tooFar = AtomicLong()
    val tooNear = AtomicLong()
    val degenerate = AtomicLong()

    /** Frames dropped by the latest-wins handoff because the worker was busy. */
    val droppedBusy = AtomicLong()

    /** Frames not submitted because tracking was not TRACKING. */
    val notTracking = AtomicLong()

    /** Frames not accumulated because speed exceeded the gate. */
    val tooFast = AtomicLong()

    fun record(reject: LiftReject) {
        when (reject) {
            LiftReject.NONE -> accepted
            LiftReject.ABOVE_HORIZON -> aboveHorizon
            LiftReject.TOO_FAR -> tooFar
            LiftReject.TOO_NEAR -> tooNear
            LiftReject.DEGENERATE -> degenerate
        }.incrementAndGet()
    }

    fun reset() {
        accepted.set(0); aboveHorizon.set(0); tooFar.set(0); tooNear.set(0)
        degenerate.set(0); droppedBusy.set(0); notTracking.set(0); tooFast.set(0)
    }

    /** Compact one-line summary for the stats bar. */
    fun summary(): String =
        "ok=${accepted.get()} hz=${aboveHorizon.get()} far=${tooFar.get()} " +
            "near=${tooNear.get()} drop=${droppedBusy.get()} fast=${tooFast.get()}"
}
