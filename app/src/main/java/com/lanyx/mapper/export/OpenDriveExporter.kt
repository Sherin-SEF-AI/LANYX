package com.lanyx.mapper.export

import com.lanyx.mapper.vector.LanePolyline
import java.io.StringWriter
import java.io.Writer
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Writes vectorized lanes as a minimal ASAM OpenDRIVE (.xodr) in the LOCAL Cartesian frame (metres,
 * x = local x, y = −local z). Each lane polyline becomes a `<road>` whose `<planView>` chains straight
 * `<geometry><line/>` records along the marking, with a centre-lane `<roadMark>` carrying the detected
 * colour (white/yellow), type (solid/broken), and width.
 *
 * Approximation: this exports marking geometry as road reference lines + roadMarks — it is NOT a
 * routable lane network (proper roads/lanes need pairing boundaries, which the prototype doesn't do).
 * Structurally valid OpenDRIVE 1.7 that HD-map tools can load to inspect the markings.
 */
object OpenDriveExporter {

    fun build(polylines: List<LanePolyline>): String =
        StringWriter().also { writeTo(it, polylines) }.toString()

    fun writeTo(out: Writer, polylines: List<LanePolyline>) {
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<OpenDRIVE>\n")
        out.write("  <header revMajor=\"1\" revMinor=\"7\" name=\"LANYX\" version=\"1.00\" ")
        out.write("vendor=\"LANYX\"><geoReference><![CDATA[]]></geoReference></header>\n")

        var roadId = 1
        for (pl in polylines) {
            val pts = pl.points
            if (pts.size < 2) continue
            // Total length.
            var total = 0.0
            for (i in 1 until pts.size) total += hypot((pts[i][0] - pts[i - 1][0]).toDouble(), (pts[i][1] - pts[i - 1][1]).toDouble())
            if (total <= 0.0) continue

            out.write("  <road name=\"lane_"); out.write(roadId.toString())
            out.write("\" length=\""); out.write(total.toString()); out.write("\" id=\"")
            out.write(roadId.toString()); out.write("\" junction=\"-1\">\n")
            out.write("    <planView>\n")
            var s = 0.0
            for (i in 1 until pts.size) {
                val x0 = pts[i - 1][0].toDouble(); val y0 = -pts[i - 1][1].toDouble()
                val x1 = pts[i][0].toDouble(); val y1 = -pts[i][1].toDouble()
                val dx = x1 - x0; val dy = y1 - y0
                val len = hypot(dx, dy)
                if (len <= 0.0) continue
                val hdg = atan2(dy, dx)
                out.write("      <geometry s=\""); out.write(s.toString())
                out.write("\" x=\""); out.write(x0.toString()); out.write("\" y=\""); out.write(y0.toString())
                out.write("\" hdg=\""); out.write(hdg.toString()); out.write("\" length=\""); out.write(len.toString())
                out.write("\"><line/></geometry>\n")
                s += len
            }
            out.write("    </planView>\n")
            out.write("    <lanes><laneSection s=\"0\"><center><lane id=\"0\" type=\"none\" level=\"false\">\n")
            val markType = when (pl.dashed) { 1 -> "broken"; else -> "solid" }
            val markColor = if (pl.colorClass == 2) "yellow" else "white"
            out.write("      <roadMark sOffset=\"0\" type=\""); out.write(markType)
            out.write("\" weight=\"standard\" color=\""); out.write(markColor)
            out.write("\" width=\""); out.write(pl.widthM.toString()); out.write("\"/>\n")
            out.write("    </lane></center></laneSection></lanes>\n")
            out.write("  </road>\n")
            roadId++
        }
        out.write("</OpenDRIVE>\n")
    }
}
