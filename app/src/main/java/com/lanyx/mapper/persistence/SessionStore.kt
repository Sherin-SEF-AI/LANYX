package com.lanyx.mapper.persistence

import android.content.Context
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.map.CellKey
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.map.Trajectory
import com.lanyx.mapper.util.Tags
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Persists the in-progress map to a compact, GZIP-compressed file in the app's `filesDir` so a
 * session survives an app restart/crash. Writes go to a temp file then atomic-rename, so a crash
 * mid-write never corrupts the previous good file. Binary format lives in [SessionCodec].
 */
class SessionStore(context: Context) {

    private val file = File(context.filesDir, FILE_NAME)
    private val tmp = File(context.filesDir, "$FILE_NAME.tmp")

    /** Serializes saves so the autosave timer, onPause, and onDestroy can't write [tmp] concurrently. */
    private val saveMutex = Mutex()

    fun exists(): Boolean = file.exists() && file.length() > 0L

    fun delete() {
        file.delete()
        tmp.delete()
    }

    /** Reads only the header (for the resume prompt). Returns null if absent/unreadable/incompatible. */
    fun peek(): SessionHeader? = try {
        FileInputStream(file).use { SessionCodec.decodeHeader(it) }
    } catch (e: Exception) {
        Timber.tag(Tags.APP).w(e, "Session peek failed")
        null
    }

    /** Loads the full session. Returns null on any error (caller falls back to a fresh session). */
    fun load(): SessionData? = try {
        FileInputStream(file).use { SessionCodec.decode(it) }
    } catch (e: Exception) {
        Timber.tag(Tags.APP).w(e, "Session load failed")
        null
    }

    /**
     * Saves a snapshot of [map] + [trajectory]. Safe to call off the main thread while the worker
     * mutates the map (the snapshot is weakly consistent — count is fixed before writing cells).
     */
    suspend fun save(map: LaneMap, trajectory: Trajectory, config: AppConfig, anchor: GpsFix?, nowMs: Long) {
        // Snapshot OUTSIDE the lock so we don't hold it during the (cheap) array copy; the encode +
        // rename is what must be serialized.
        val cap = map.size
        val ix = IntArray(cap)
        val iz = IntArray(cap)
        val white = FloatArray(cap)
        val yellow = FloatArray(cap)
        var n = 0
        map.forEachEntryClassed { key, whiteW, yellowW, _ ->
            if (n < cap) {
                ix[n] = CellKey.ix(key)
                iz[n] = CellKey.iz(key)
                white[n] = whiteW
                yellow[n] = yellowW
                n++
            }
        }
        val traj = trajectory.snapshot()

        saveMutex.withLock {
            try {
                FileOutputStream(tmp).use { fos ->
                    SessionCodec.encode(
                        fos, config.gridCellSizeM, config.mountHeightM, nowMs, anchor,
                        ix, iz, white, yellow, n, traj,
                    )
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                Timber.tag(Tags.APP).i("Session saved: $n cells, ${traj.size / 2} traj pts")
            } catch (e: Exception) {
                Timber.tag(Tags.APP).w(e, "Session save failed")
                tmp.delete()
            }
        }
    }

    private companion object {
        const val FILE_NAME = "session.lanyx"
    }
}
