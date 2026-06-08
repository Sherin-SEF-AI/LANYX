package com.lanyx.mapper.export

import com.lanyx.mapper.geo.GeoTransform
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.vector.LanePolyline
import java.io.StringWriter
import java.io.Writer
import kotlin.math.PI
import kotlin.math.cos

/**
 * Writes vectorized lane centerlines as a GeoJSON FeatureCollection of LineStrings.
 *
 * Coordinate frame, in order of preference:
 *  - [geoTransform] present → true `[lon, lat]` (rigid fit of the local frame to the GPS track;
 *    `headingKnown: true`, with `thetaDeg`/`rmsM` stamped).
 *  - anchor present, no transform → approximate `[lon, lat]` via equirectangular about the anchor with
 *    `headingKnown: false` (the map is rotated by an unknown bearing).
 *  - neither → **local metres** `[x, z]` (`coordinateFrame: "ARCore local metres"`; load as a plane).
 */
object GeoJsonExporter {

    private const val EARTH_R = 6_378_137.0

    fun build(polylines: List<LanePolyline>, anchor: GpsFix?, geoTransform: GeoTransform? = null): String =
        StringWriter().also { writeTo(it, polylines, anchor, geoTransform) }.toString()

    fun writeTo(
        out: Writer,
        polylines: List<LanePolyline>,
        anchor: GpsFix?,
        geoTransform: GeoTransform? = null,
    ) {
        val geo = anchor != null
        val headingKnown = geoTransform != null
        val markingCount = polylines.count { it.points.size >= 2 }
        out.write("{\"type\":\"FeatureCollection\",")
        out.write("\"metadata\":{")
        out.write("\"coordinateFrame\":\"")
        out.write(
            when {
                headingKnown -> "WGS84 lon/lat (GPS-track fit)"
                geo -> "approx WGS84 lon/lat (equirectangular about anchor)"
                else -> "ARCore local metres"
            },
        )
        out.write("\",\"headingKnown\":"); out.write(headingKnown.toString())
        out.write(",\"markingCount\":"); out.write(markingCount.toString())
        if (geoTransform != null) {
            out.write(",\"thetaDeg\":"); out.write(geoTransform.thetaDeg.toString())
            out.write(",\"rmsM\":"); out.write(geoTransform.rmsM.toString())
        }
        if (anchor != null) {
            out.write(",\"anchorLat\":"); out.write(anchor.latitude.toString())
            out.write(",\"anchorLon\":"); out.write(anchor.longitude.toString())
        }
        out.write("},\"features\":[")

        val lat0 = anchor?.latitude ?: 0.0
        val lon0 = anchor?.longitude ?: 0.0
        val mPerDegLat = PI * EARTH_R / 180.0
        val mPerDegLon = mPerDegLat * cos(lat0 * PI / 180.0)
        val enu = FloatArray(2)

        var first = true
        for (pl in polylines) {
            if (pl.points.size < 2) continue
            if (!first) out.write(",")
            first = false
            out.write("{\"type\":\"Feature\",\"properties\":{\"lengthM\":")
            out.write(pl.lengthM().toString())
            out.write(",\"color\":\""); out.write(pl.colorName); out.write("\"")
            out.write(",\"widthM\":"); out.write(pl.widthM.toString())
            out.write(",\"dashed\":"); out.write(if (pl.dashed < 0) "null" else (pl.dashed == 1).toString())
            out.write("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
            var pf = true
            for (p in pl.points) {
                if (!pf) out.write(",")
                pf = false
                when {
                    geoTransform != null -> {
                        geoTransform.toEnu(p[0], p[1], enu)
                        val lon = lon0 + (enu[0] / mPerDegLon)
                        val lat = lat0 + (enu[1] / mPerDegLat)
                        out.write("["); out.write(lon.toString()); out.write(","); out.write(lat.toString()); out.write("]")
                    }
                    geo -> {
                        val lon = lon0 + (p[0] / mPerDegLon)
                        val lat = lat0 - (p[1] / mPerDegLat)
                        out.write("["); out.write(lon.toString()); out.write(","); out.write(lat.toString()); out.write("]")
                    }
                    else -> {
                        out.write("["); out.write(p[0].toString()); out.write(","); out.write(p[1].toString()); out.write("]")
                    }
                }
            }
            out.write("]}}")
        }
        out.write("]}")
    }
}
