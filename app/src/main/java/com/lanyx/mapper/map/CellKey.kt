package com.lanyx.mapper.map

/** Packs a signed (ix, iz) grid cell index into a single Long key for the map's hash table. */
object CellKey {
    fun pack(ix: Int, iz: Int): Long = (ix.toLong() shl 32) or (iz.toLong() and 0xFFFFFFFFL)

    /** High 32 bits → ix (arithmetic shift preserves sign). */
    fun ix(key: Long): Int = (key shr 32).toInt()

    /** Low 32 bits → iz (toInt sign-extends from bit 31). */
    fun iz(key: Long): Int = key.toInt()
}
