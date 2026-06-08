package com.lanyx.mapper.export

import com.lanyx.mapper.geo.GeoTransform
import com.lanyx.mapper.location.GpsFix
import kotlin.math.PI
import kotlin.math.cos

/**
 * Converts local ARCore (x, z) metres to WGS84 lon/lat about a GPS anchor (shared by the GeoJSON/KML/
 * Lanelet2 exporters). Uses the [GeoTransform] (GPS-track rigid fit) when available for a true heading,
 * else the unknown-heading equirectangular fallback (x→east, −z→north).
 */
object GeoProjection {
    private const val EARTH_R = 6_378_137.0

    /** Writes [lon, lat] (degrees) into [out]. */
    fun toLonLat(x: Float, z: Float, anchor: GpsFix, transform: GeoTransform?, out: DoubleArray) {
        val mPerDegLat = PI * EARTH_R / 180.0
        val mPerDegLon = mPerDegLat * cos(anchor.latitude * PI / 180.0)
        if (transform != null) {
            val enu = FloatArray(2)
            transform.toEnu(x, z, enu)
            out[0] = anchor.longitude + enu[0] / mPerDegLon
            out[1] = anchor.latitude + enu[1] / mPerDegLat
        } else {
            out[0] = anchor.longitude + x / mPerDegLon
            out[1] = anchor.latitude - z / mPerDegLat
        }
    }
}
