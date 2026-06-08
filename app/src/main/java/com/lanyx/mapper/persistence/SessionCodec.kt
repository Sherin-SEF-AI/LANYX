package com.lanyx.mapper.persistence

import com.lanyx.mapper.location.GpsFix
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Header metadata of a saved session (cheap to read for the resume prompt). */
data class SessionHeader(
    val gridCellSizeM: Float,
    val mountHeightM: Float,
    val savedAtMs: Long,
    val gpsAnchor: GpsFix?,
    val cellCount: Int,
    val trajPointCount: Int,
    val version: Int,
)

/** A fully decoded session: header + cell index + per-class weight arrays + flat [x,z,…] trajectory. */
class SessionData(
    val header: SessionHeader,
    val cellIx: IntArray,
    val cellIz: IntArray,
    val cellWhiteWeight: FloatArray,
    val cellYellowWeight: FloatArray,
    val traj: FloatArray,
)

/**
 * Pure-JVM (Android-free) binary codec for a session — GZIP-compressed. Separated from
 * [SessionStore] so the format is unit-testable with in-memory streams.
 *
 * Layout (inside GZIP): magic, version, gridCellSize, mountHeight, savedAtMs, anchor?, cellCount,
 * trajPointCount, then per-cell records, then trajPointCount × (x,z:float). Per-cell record:
 *  - v1: ix:int, iz:int, weight:float        (legacy; decoded as whiteWeight=weight, yellowWeight=0)
 *  - v2: ix:int, iz:int, whiteWeight:float, yellowWeight:float
 * [decode] reads either version; [encode] always writes v2.
 */
object SessionCodec {
    const val MAGIC = 0x4C4E5958 // "LNYX"
    const val VERSION = 2

    fun encode(
        out: OutputStream,
        gridCellSizeM: Float,
        mountHeightM: Float,
        savedAtMs: Long,
        anchor: GpsFix?,
        ix: IntArray,
        iz: IntArray,
        whiteWt: FloatArray,
        yellowWt: FloatArray,
        cellCount: Int,
        traj: FloatArray,
    ) {
        DataOutputStream(GZIPOutputStream(BufferedOutputStream(out))).use { d ->
            d.writeInt(MAGIC)
            d.writeInt(VERSION)
            d.writeFloat(gridCellSizeM)
            d.writeFloat(mountHeightM)
            d.writeLong(savedAtMs)
            if (anchor != null) {
                d.writeBoolean(true)
                d.writeDouble(anchor.latitude)
                d.writeDouble(anchor.longitude)
                d.writeDouble(anchor.altitude)
                d.writeFloat(anchor.accuracyM)
                d.writeFloat(anchor.speedMps)
                d.writeLong(anchor.timestampMs)
            } else {
                d.writeBoolean(false)
            }
            d.writeInt(cellCount)
            d.writeInt(traj.size / 2)
            for (i in 0 until cellCount) {
                d.writeInt(ix[i]); d.writeInt(iz[i]); d.writeFloat(whiteWt[i]); d.writeFloat(yellowWt[i])
            }
            for (v in traj) d.writeFloat(v)
        }
    }

    fun decodeHeader(input: InputStream): SessionHeader? =
        DataInputStream(GZIPInputStream(BufferedInputStream(input))).use { readHeader(it) }

    fun decode(input: InputStream): SessionData? =
        DataInputStream(GZIPInputStream(BufferedInputStream(input))).use { d ->
            val header = readHeader(d) ?: return null
            val n = header.cellCount
            val ix = IntArray(n)
            val iz = IntArray(n)
            val white = FloatArray(n)
            val yellow = FloatArray(n)
            for (i in 0 until n) {
                ix[i] = d.readInt(); iz[i] = d.readInt()
                if (header.version >= 2) {
                    white[i] = d.readFloat(); yellow[i] = d.readFloat()
                } else {
                    white[i] = d.readFloat(); yellow[i] = 0f // v1: single weight → white
                }
            }
            val traj = FloatArray(header.trajPointCount * 2)
            for (i in traj.indices) traj[i] = d.readFloat()
            SessionData(header, ix, iz, white, yellow, traj)
        }

    private fun readHeader(d: DataInputStream): SessionHeader? {
        if (d.readInt() != MAGIC) return null
        val version = d.readInt()
        if (version !in 1..VERSION) return null
        val cellSize = d.readFloat()
        val mount = d.readFloat()
        val savedAt = d.readLong()
        val anchor = if (d.readBoolean()) {
            GpsFix(
                latitude = d.readDouble(),
                longitude = d.readDouble(),
                altitude = d.readDouble(),
                accuracyM = d.readFloat(),
                speedMps = d.readFloat(),
                timestampMs = d.readLong(),
            )
        } else null
        val cellCount = d.readInt()
        val trajPointCount = d.readInt()
        return SessionHeader(cellSize, mount, savedAt, anchor, cellCount, trajPointCount, version)
    }
}
