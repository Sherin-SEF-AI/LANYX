package com.lanyx.mapper.export

import com.lanyx.mapper.geo.GeoTransform
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.vector.LanePolyline
import java.io.StringWriter
import java.io.Writer

/**
 * Writes vectorized lanes as KML (Google Earth / Maps) — one `<Placemark><LineString>` per lane,
 * colour-styled white (cyan-white) vs yellow (amber). Requires a GPS [anchor] (KML is geographic);
 * with a [GeoTransform] the heading is true, otherwise an unknown-bearing approximation.
 */
object KmlExporter {

    fun build(polylines: List<LanePolyline>, anchor: GpsFix, transform: GeoTransform? = null): String =
        StringWriter().also { writeTo(it, polylines, anchor, transform) }.toString()

    fun writeTo(out: Writer, polylines: List<LanePolyline>, anchor: GpsFix, transform: GeoTransform? = null) {
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        out.write("<name>LANYX lanes</name>\n")
        // KML colour is aabbggrr.
        out.write("<Style id=\"white\"><LineStyle><color>ffffffff</color><width>2</width></LineStyle></Style>\n")
        out.write("<Style id=\"yellow\"><LineStyle><color>ff00d4ff</color><width>2</width></LineStyle></Style>\n")
        val ll = DoubleArray(2)
        for (pl in polylines) {
            if (pl.points.size < 2) continue
            val style = if (pl.colorClass == 2) "yellow" else "white"
            out.write("<Placemark><styleUrl>#"); out.write(style); out.write("</styleUrl>")
            out.write("<LineString><tessellate>1</tessellate><coordinates>")
            for (p in pl.points) {
                GeoProjection.toLonLat(p[0], p[1], anchor, transform, ll)
                out.write(ll[0].toString()); out.write(","); out.write(ll[1].toString()); out.write(",0 ")
            }
            out.write("</coordinates></LineString></Placemark>\n")
        }
        out.write("</Document></kml>\n")
    }
}
