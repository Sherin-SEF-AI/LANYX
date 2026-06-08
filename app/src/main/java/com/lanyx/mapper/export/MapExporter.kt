package com.lanyx.mapper.export

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.lanyx.mapper.config.AppConfig
import com.lanyx.mapper.geometry.CameraIntrinsicsModel
import com.lanyx.mapper.location.GpsFix
import com.lanyx.mapper.map.CellKey
import com.lanyx.mapper.map.LaneMap
import com.lanyx.mapper.map.Trajectory
import com.lanyx.mapper.util.Tags
import com.lanyx.mapper.vector.LaneVectorizer
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports the current map to (a) a JSON file (metadata + cells + trajectory) and (b) a PNG snapshot
 * of the top-down view, both under app-specific external storage, returned as shareable
 * FileProvider URIs.
 *
 * The JSON cells/trajectory arrays are streamed to disk to keep memory flat for large maps.
 */
class MapExporter(private val context: Context) {

    data class ExportResult(
        val jsonFile: File,
        val pngFile: File?,
        val geoJsonFile: File?,
        val extraFiles: List<File>,
        val cellCount: Int,
        val laneCount: Int,
    )

    fun export(
        map: LaneMap,
        trajectory: Trajectory,
        config: AppConfig,
        intrinsics: CameraIntrinsicsModel?,
        gpsAnchor: GpsFix?,
        snapshot: Bitmap?,
        nowMs: Long,
        geoTransform: com.lanyx.mapper.geo.GeoTransform? = null,
    ): ExportResult {
        // App-specific external storage can be null (unmounted) — fall back to internal filesDir.
        // Both roots are declared in res/xml/file_paths.xml so the FileProvider share still works.
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(root, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val jsonFile = File(dir, "lanyx_map_$stamp.json")
        val pngFile = File(dir, "lanyx_map_$stamp.png")
        val geoFile = File(dir, "lanyx_map_$stamp.geojson")

        val cellCount = writeJson(jsonFile, map, trajectory, config, intrinsics, gpsAnchor, nowMs)

        val pngOut: File? = if (snapshot != null) {
            try {
                FileOutputStream(pngFile).use { snapshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                pngFile
            } catch (e: Exception) {
                Timber.tag(Tags.EXPORT).e(e, "PNG write failed")
                null
            }
        } else null

        // Vectorize the density grid once → lane centerlines → GeoJSON + KML + OpenDRIVE + Lanelet2.
        var laneCount = 0
        var geoOut: File? = null
        val extra = ArrayList<File>()
        try {
            val polylines = LaneVectorizer().vectorize(map).polylines
            laneCount = polylines.size

            geoFile.bufferedWriter().use { w -> GeoJsonExporter.writeTo(w, polylines, gpsAnchor, geoTransform) }
            geoOut = geoFile

            // OpenDRIVE works in the local frame (no anchor needed).
            val xodr = File(dir, "lanyx_map_$stamp.xodr")
            xodr.bufferedWriter().use { w -> OpenDriveExporter.writeTo(w, polylines) }
            extra.add(xodr)

            // KML + Lanelet2 are geographic — only when a GPS anchor exists.
            if (gpsAnchor != null) {
                val kml = File(dir, "lanyx_map_$stamp.kml")
                kml.bufferedWriter().use { w -> KmlExporter.writeTo(w, polylines, gpsAnchor, geoTransform) }
                extra.add(kml)
                val osm = File(dir, "lanyx_map_$stamp.osm")
                osm.bufferedWriter().use { w -> Lanelet2Exporter.writeTo(w, polylines, gpsAnchor, geoTransform) }
                extra.add(osm)
            }
        } catch (e: Exception) {
            Timber.tag(Tags.EXPORT).e(e, "Vector export failed")
        }

        Timber.tag(Tags.EXPORT).i(
            "Exported $cellCount cells, $laneCount lanes (formats: json, png, geojson, xodr${if (gpsAnchor != null) ", kml, osm" else ""})",
        )
        return ExportResult(jsonFile, pngOut, geoOut, extra, cellCount, laneCount)
    }

    private fun writeJson(
        file: File,
        map: LaneMap,
        trajectory: Trajectory,
        config: AppConfig,
        intrinsics: CameraIntrinsicsModel?,
        gpsAnchor: GpsFix?,
        nowMs: Long,
    ): Int {
        val metadata = JSONObject().apply {
            put("exportTimestamp", nowMs)
            put("exportTimestampIso", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(nowMs)))
            put("mountHeight", config.mountHeightM.toDouble())
            put("gridCellSize", config.gridCellSizeM.toDouble())
            put("coordinateFrame", "ARCore local metres (X,Z), Y up")
            put("gpsAnchor", gpsAnchor?.let {
                JSONObject().apply {
                    put("latitude", it.latitude)
                    put("longitude", it.longitude)
                    put("altitude", it.altitude)
                    put("accuracyM", it.accuracyM.toDouble())
                    put("timestampMs", it.timestampMs)
                }
            } ?: JSONObject.NULL)
            put("imageIntrinsics", intrinsics?.let {
                JSONObject().apply {
                    put("fx", it.fx.toDouble()); put("fy", it.fy.toDouble())
                    put("cx", it.cx.toDouble()); put("cy", it.cy.toDouble())
                    put("width", it.width); put("height", it.height)
                }
            } ?: JSONObject.NULL)
            // Detection/lifting settings, so an export can be reproduced.
            put("detectorMode", config.detectorMode.name)
            put("inferenceStride", config.inferenceStride)
            put("roiTopFraction", config.roiTopFraction.toDouble())
            put("segThreshold", config.segThreshold.toDouble())
            put("maxLiftRangeM", config.maxLiftRangeM.toDouble())
            put("minLiftRangeM", config.minLiftRangeM.toDouble())
            put("maxSpeedMps", config.maxSpeedMps.toDouble())
            put("tfliteModelAsset", config.tfliteModelAsset)
            put("tfliteInputWidth", config.tfliteInputWidth)
            put("tfliteInputHeight", config.tfliteInputHeight)
            put("normMean", config.normMean.toDouble())
            put("normStd", config.normStd.toDouble())
        }

        var cellCount = 0
        file.bufferedWriter().use { w: BufferedWriter ->
            w.write("{\n")
            w.write("\"metadata\":")
            w.write(metadata.toString())
            w.write(",\n\"cells\":[")
            var first = true
            val cs = map.cellSizeM
            map.forEachEntry { key, weight, _ ->
                val x = (CellKey.ix(key) + 0.5f) * cs
                val z = (CellKey.iz(key) + 0.5f) * cs
                if (!first) w.write(",")
                first = false
                w.write("{\"x\":")
                w.write(x.toString())
                w.write(",\"z\":")
                w.write(z.toString())
                w.write(",\"weight\":")
                w.write(weight.toString())
                w.write("}")
                cellCount++
            }
            w.write("],\n\"trajectory\":[")
            val traj = trajectory.snapshot()
            var i = 0
            var tfirst = true
            while (i < traj.size) {
                if (!tfirst) w.write(",")
                tfirst = false
                w.write("{\"x\":")
                w.write(traj[i].toString())
                w.write(",\"z\":")
                w.write(traj[i + 1].toString())
                w.write("}")
                i += 2
            }
            w.write("]\n}\n")
        }
        return cellCount
    }

    fun buildShareIntent(result: ExportResult): Intent {
        val authority = "${context.packageName}.fileprovider"
        val jsonUri: Uri = FileProvider.getUriForFile(context, authority, result.jsonFile)
        val uris = ArrayList<Uri>()
        uris.add(jsonUri)
        result.pngFile?.let { uris.add(FileProvider.getUriForFile(context, authority, it)) }
        result.geoJsonFile?.let { uris.add(FileProvider.getUriForFile(context, authority, it)) }
        result.extraFiles.forEach { uris.add(FileProvider.getUriForFile(context, authority, it)) }

        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "LANYX lane map (${result.cellCount} cells)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
