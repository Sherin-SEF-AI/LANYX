package com.lanyx.mapper.persistence

import com.lanyx.mapper.location.GpsFix
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream

class SessionCodecTest {

    @Test
    fun roundTripWithAnchor() {
        val ix = intArrayOf(1, -2, 3)
        val iz = intArrayOf(0, 5, -7)
        val white = floatArrayOf(1f, 2.5f, 8f)
        val yellow = floatArrayOf(0f, 4f, 1.5f)
        val traj = floatArrayOf(0f, 0f, 1f, 2f, -3f, 4f)
        val anchor = GpsFix(37.42119, -122.08410, 12.5, 6f, 3.1f, 123_456L)

        val bos = ByteArrayOutputStream()
        SessionCodec.encode(bos, 0.10f, 1.2f, 999L, anchor, ix, iz, white, yellow, 3, traj)
        val bytes = bos.toByteArray()

        val header = SessionCodec.decodeHeader(ByteArrayInputStream(bytes))!!
        assertEquals(2, header.version)
        assertEquals(3, header.cellCount)
        assertEquals(3, header.trajPointCount)
        assertEquals(0.10f, header.gridCellSizeM, 0f)
        assertEquals(1.2f, header.mountHeightM, 0f)
        assertEquals(999L, header.savedAtMs)
        assertEquals(37.42119, header.gpsAnchor!!.latitude, 1e-9)

        val data = SessionCodec.decode(ByteArrayInputStream(bytes))!!
        assertArrayEquals(ix, data.cellIx)
        assertArrayEquals(iz, data.cellIz)
        assertArrayEquals(white, data.cellWhiteWeight, 0f)
        assertArrayEquals(yellow, data.cellYellowWeight, 0f)
        assertArrayEquals(traj, data.traj, 0f)
        assertEquals(-122.08410, data.header.gpsAnchor!!.longitude, 1e-9)
    }

    @Test
    fun decodesLegacyV1AsWhite() {
        // Hand-write a v1 record (per-cell ix,iz,weight) and assert it decodes with yellow=0.
        val bos = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bos)).use { d ->
            d.writeInt(SessionCodec.MAGIC)
            d.writeInt(1) // VERSION 1
            d.writeFloat(0.10f); d.writeFloat(1.2f); d.writeLong(42L)
            d.writeBoolean(false) // no anchor
            d.writeInt(2) // cellCount
            d.writeInt(1) // trajPointCount
            d.writeInt(3); d.writeInt(4); d.writeFloat(5f)   // cell 0
            d.writeInt(-1); d.writeInt(-2); d.writeFloat(7f) // cell 1
            d.writeFloat(9f); d.writeFloat(10f)              // traj point
        }
        val data = SessionCodec.decode(ByteArrayInputStream(bos.toByteArray()))!!
        assertEquals(1, data.header.version)
        assertArrayEquals(intArrayOf(3, -1), data.cellIx)
        assertArrayEquals(floatArrayOf(5f, 7f), data.cellWhiteWeight, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f), data.cellYellowWeight, 0f)
        assertArrayEquals(floatArrayOf(9f, 10f), data.traj, 0f)
    }

    @Test
    fun roundTripNoAnchorEmpty() {
        val bos = ByteArrayOutputStream()
        SessionCodec.encode(
            bos, 0.2f, 1.0f, 1L, null,
            IntArray(0), IntArray(0), FloatArray(0), FloatArray(0), 0, FloatArray(0),
        )
        val data = SessionCodec.decode(ByteArrayInputStream(bos.toByteArray()))!!
        assertEquals(0, data.header.cellCount)
        assertNull(data.header.gpsAnchor)
        assertEquals(0, data.traj.size)
    }

    @Test
    fun concurrentEncodeDecodeStaysIntact() {
        // SessionCodec is stateless; hammer it from several threads and assert every round-trip
        // matches its input (guards against accidental shared mutable state in the codec).
        val ix = intArrayOf(1, 2, 3, 4)
        val iz = intArrayOf(5, 6, 7, 8)
        val white = floatArrayOf(1f, 2f, 3f, 4f)
        val yellow = floatArrayOf(0f, 1f, 0f, 2f)
        val traj = floatArrayOf(0f, 1f, 2f, 3f)
        val errors = java.util.concurrent.atomic.AtomicInteger(0)
        val threads = (0 until 8).map {
            Thread {
                repeat(50) {
                    val bos = ByteArrayOutputStream()
                    SessionCodec.encode(bos, 0.1f, 1.2f, 7L, null, ix, iz, white, yellow, 4, traj)
                    val d = SessionCodec.decode(ByteArrayInputStream(bos.toByteArray()))
                    if (d == null || !d.cellIx.contentEquals(ix) || !d.traj.contentEquals(traj)) {
                        errors.incrementAndGet()
                    }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(0, errors.get())
    }

    @Test
    fun rejectsWrongMagic() {
        // Valid GZIP, but the decompressed magic is wrong → header decode returns null.
        val bos = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bos)).use {
            it.writeInt(0xDEADBEEF.toInt())
            it.writeInt(SessionCodec.VERSION)
        }
        assertNull(SessionCodec.decodeHeader(ByteArrayInputStream(bos.toByteArray())))
    }
}
