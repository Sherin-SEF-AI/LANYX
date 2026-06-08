package com.lanyx.mapper.export

import com.lanyx.mapper.geo.GeoTransform
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.vector.LanePolyline
import java.io.StringWriter
import java.io.Writer

/**
 * Writes vectorized lane markings as a Lanelet2 OSM-XML map: each polyline becomes a `<way>` linestring
 * (nodes in lat/lon) tagged `type=line_thin`, `subtype=solid|dashed`, `color=white|yellow`. These are
 * the lane-boundary linestrings a Lanelet2 toolchain pairs into drivable lanelets. Requires a GPS
 * [anchor]; ids are negative (JOSM "new element" convention).
 *
 * Note: emits boundary linestrings only, not full lanelet relations (pairing left/right boundaries into
 * lanes needs grouping that the prototype doesn't do yet).
 */
object Lanelet2Exporter {

    fun build(polylines: List<LanePolyline>, anchor: GpsFix, transform: GeoTransform? = null): String =
        StringWriter().also { writeTo(it, polylines, anchor, transform) }.toString()

    fun writeTo(out: Writer, polylines: List<LanePolyline>, anchor: GpsFix, transform: GeoTransform? = null) {
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<osm version=\"0.6\" generator=\"LANYX\">\n")
        val ll = DoubleArray(2)
        var nodeId = -1
        var wayId = -1_000_000
        // First pass: emit nodes for every point, remembering ids per polyline.
        val wayNodeIds = ArrayList<IntArray>()
        for (pl in polylines) {
            if (pl.points.size < 2) continue
            val ids = IntArray(pl.points.size)
            for (i in pl.points.indices) {
                val p = pl.points[i]
                GeoProjection.toLonLat(p[0], p[1], anchor, transform, ll)
                ids[i] = nodeId
                out.write("  <node id=\""); out.write(nodeId.toString())
                out.write("\" visible=\"true\" version=\"1\" lat=\""); out.write(ll[1].toString())
                out.write("\" lon=\""); out.write(ll[0].toString()); out.write("\"/>\n")
                nodeId--
            }
            wayNodeIds.add(ids)
        }
        // Second pass: ways referencing the nodes + Lanelet2 linestring tags.
        var w = 0
        for (pl in polylines) {
            if (pl.points.size < 2) continue
            val ids = wayNodeIds[w++]
            out.write("  <way id=\""); out.write(wayId.toString()); out.write("\" visible=\"true\" version=\"1\">\n")
            for (id in ids) { out.write("    <nd ref=\""); out.write(id.toString()); out.write("\"/>\n") }
            out.write("    <tag k=\"type\" v=\"line_thin\"/>\n")
            val subtype = when (pl.dashed) { 1 -> "dashed"; 0 -> "solid"; else -> "solid" }
            out.write("    <tag k=\"subtype\" v=\""); out.write(subtype); out.write("\"/>\n")
            out.write("    <tag k=\"color\" v=\""); out.write(if (pl.colorClass == 2) "yellow" else "white"); out.write("\"/>\n")
            out.write("  </way>\n")
            wayId--
        }
        out.write("</osm>\n")
    }
}
