package com.lanyx.mapper.vector

import com.lanyx.mapper.map.CellKey
import com.lanyx.mapper.map.LaneMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A traced lane centerline in world metres; [points] is a flat list of [x, z] pairs.
 * [colorClass] 1=white, 2=yellow. [widthM] estimated marking width. [dashed] −1=unknown, 0=solid, 1=dashed.
 */
data class LanePolyline(
    val points: List<FloatArray>,
    val colorClass: Int = 1,
    val widthM: Float = 0f,
    val dashed: Int = -1,
) {
    fun lengthM(): Float {
        var s = 0f
        for (i in 1 until points.size) {
            s += hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1])
        }
        return s
    }

    val colorName: String get() = if (colorClass == 2) "yellow" else "white"
}

/**
 * Vectorization result: traced [polylines] plus the stats the parameter sweep scores on.
 * [explainedCells] = foreground cells in components that produced a kept polyline (vs noise).
 */
data class VectorizeResult(
    val polylines: List<LanePolyline>,
    val totalLengthM: Float,
    val totalCells: Int,
    val explainedCells: Int,
)

/**
 * Turns the [LaneMap] density grid into lane centerlines: snapshot cells (weight ≥ minWeight) into a
 * binary grid (with a 1px margin), morphological close to bridge sparse-hit gaps, connected components
 * (8-connectivity union-find), Zhang–Suen thinning to a 1px skeleton, graph trace into branches (forks
 * and intersections split into separate polylines), then Douglas–Peucker simplify. World coordinates
 * are reconstructed from grid indices (coarsened if the map is very large, to bound memory).
 *
 * Pure Kotlin (unit-testable). Operate on a one-pass snapshot — never iterate the live map repeatedly.
 */
class LaneVectorizer(
    private val minWeight: Float = 2f,
    private val minBranchPoints: Int = 4,
    private val simplifyEpsM: Float = 0.15f,
    private val maxDim: Int = 2048,
) {
    fun vectorize(map: LaneMap): VectorizeResult {
        val cs = map.cellSizeM

        // 1. Snapshot occupied cell indices + dominant class + bounds.
        var minIx = Int.MAX_VALUE; var maxIx = Int.MIN_VALUE
        var minIz = Int.MAX_VALUE; var maxIz = Int.MIN_VALUE
        var count = 0
        val cap = map.size
        val ixs = IntArray(cap); val izs = IntArray(cap); val clss = IntArray(cap)
        map.forEachEntryClassed { key, whiteW, yellowW, _ ->
            if (whiteW + yellowW >= minWeight && count < cap) {
                val ix = CellKey.ix(key); val iz = CellKey.iz(key)
                ixs[count] = ix; izs[count] = iz
                clss[count] = if (yellowW > whiteW) 2 else 1
                count++
                if (ix < minIx) minIx = ix; if (ix > maxIx) maxIx = ix
                if (iz < minIz) minIz = iz; if (iz > maxIz) maxIz = iz
            }
        }
        if (count == 0) return VectorizeResult(emptyList(), 0f, 0, 0)

        // 2. Build padded binary grid, coarsening if it would exceed maxDim. A 2px margin gives the
        // morphological close room to thicken even a 1px-thin axis-aligned line before eroding.
        val spanX = maxIx - minIx + 1
        val spanZ = maxIz - minIz + 1
        var coarsen = 1
        while ((spanX / coarsen + 2 * PAD) > maxDim || (spanZ / coarsen + 2 * PAD) > maxDim) coarsen++
        val w = spanX / coarsen + 2 * PAD
        val h = spanZ / coarsen + 2 * PAD
        val grid = IntArray(w * h)
        val classGrid = IntArray(w * h)
        for (i in 0 until count) {
            val gx = (ixs[i] - minIx) / coarsen + PAD
            val gy = (izs[i] - minIz) / coarsen + PAD
            grid[gy * w + gx] = 1
            classGrid[gy * w + gx] = clss[i]
        }
        // World transform: gx=PAD → first index center.
        val stepM = cs * coarsen
        val worldOriginX = (minIx + 0.5f) * cs - PAD * stepM
        val worldOriginZ = (minIz + 0.5f) * cs - PAD * stepM

        // 3. Retain raw occupancy (pre-close) for width + dashed analysis, then close to bridge gaps.
        val occupancy = grid.copyOf()
        morphClose(grid, w, h)

        // 4. Connected components on the closed grid.
        val labeling = ccl(grid, w, h)

        // 5. Thin (operates on a copy so labels/sizes stay on the original fg).
        val skel = grid.copyOf()
        thinZhangSuen(skel, w, h)

        // 6. Per-component (root) stats from raw occupancy + skeleton, for class/width.
        val occWhite = HashMap<Int, Int>(); val occYellow = HashMap<Int, Int>()
        val skelLen = HashMap<Int, Int>()
        for (idx in occupancy.indices) {
            if (occupancy[idx] == 1) {
                val lbl = labeling.labels[idx]
                if (lbl != 0) {
                    val root = labeling.find(lbl)
                    if (classGrid[idx] == 2) occYellow[root] = (occYellow[root] ?: 0) + 1
                    else occWhite[root] = (occWhite[root] ?: 0) + 1
                }
            }
        }
        for (idx in skel.indices) {
            if (skel[idx] == 1) {
                val lbl = labeling.labels[idx]
                if (lbl != 0) {
                    val root = labeling.find(lbl)
                    skelLen[root] = (skelLen[root] ?: 0) + 1
                }
            }
        }

        // 7. Trace skeleton into branches.
        val branchesGrid = traceBranches(skel, w, h)

        // 8. Convert to world polylines, simplify, attach attributes; track explained components.
        val polylines = ArrayList<LanePolyline>()
        val explainedRoots = HashSet<Int>()
        var totalLen = 0f
        for (br in branchesGrid) {
            if (br.size < minBranchPoints) continue
            val world = ArrayList<FloatArray>(br.size)
            for (gp in br) {
                val gx = gp % w; val gy = gp / w
                world.add(floatArrayOf(worldOriginX + gx * stepM, worldOriginZ + gy * stepM))
            }
            val simplified = douglasPeucker(world, simplifyEpsM)
            if (simplified.size < 2) continue
            val root = labeling.find(labeling.labels[br[0]])
            val ow = occWhite[root] ?: 0; val oy = occYellow[root] ?: 0
            val color = if (oy > ow) 2 else 1
            val sl = (skelLen[root] ?: br.size).coerceAtLeast(1)
            val widthM = ((ow + oy).toFloat() / sl * cs).coerceIn(0.05f, 1.0f)
            // dashed = -1 placeholder; classified by collinear grouping after all branches are traced.
            val pl = LanePolyline(simplified, color, widthM, -1)
            val len = pl.lengthM()
            if (len <= 0f) continue
            polylines.add(pl)
            totalLen += len
            explainedRoots.add(root)
        }

        var explainedCells = 0
        for (root in explainedRoots) explainedCells += labeling.size(root)
        // Real dashed lanes fragment into separate components, so detect them by grouping short,
        // collinear, regularly-spaced segments (skipped when coarsened — geometry is unreliable then).
        val classified = if (coarsen > 1) polylines else classifyDashed(polylines)
        return VectorizeResult(classified, totalLen, count, explainedCells.coerceAtMost(count))
    }

    // --- morphology ---
    private fun morphClose(grid: IntArray, w: Int, h: Int) {
        val tmp = IntArray(grid.size)
        // dilate
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val idx = y * w + x
                var on = grid[idx]
                if (on == 0) {
                    if (grid[idx - 1] == 1 || grid[idx + 1] == 1 || grid[idx - w] == 1 || grid[idx + w] == 1 ||
                        grid[idx - w - 1] == 1 || grid[idx - w + 1] == 1 || grid[idx + w - 1] == 1 || grid[idx + w + 1] == 1
                    ) on = 1
                }
                tmp[idx] = on
                x++
            }
            y++
        }
        // erode tmp -> grid
        y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val idx = y * w + x
                var on = tmp[idx]
                if (on == 1) {
                    if (tmp[idx - 1] == 0 || tmp[idx + 1] == 0 || tmp[idx - w] == 0 || tmp[idx + w] == 0) on = 0
                }
                grid[idx] = on
                x++
            }
            y++
        }
    }

    // --- connected components (8-conn union-find) ---
    class Labeling(val labels: IntArray, private val parent: IntArray, private val sizes: IntArray) {
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != c) { val n = parent[c]; parent[c] = r; c = n }
            return r
        }
        fun size(root: Int): Int = sizes[root]
    }

    private fun ccl(grid: IntArray, w: Int, h: Int): Labeling {
        val labels = IntArray(grid.size)
        val parent = IntArray(grid.size + 1) { it }
        var next = 1
        fun find(x: Int): Int { var r = x; while (parent[r] != r) r = parent[r]; return r }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[rb] = ra }
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val idx = y * w + x
                if (grid[idx] != 0) {
                    var lbl = 0
                    val nb = intArrayOf(labels[idx - 1], labels[idx - w - 1], labels[idx - w], labels[idx - w + 1])
                    for (l in nb) if (l != 0) { if (lbl == 0) lbl = l else union(lbl, l) }
                    if (lbl == 0) { lbl = next; parent[next] = next; next++ }
                    labels[idx] = lbl
                }
                x++
            }
            y++
        }
        val sizes = IntArray(grid.size + 1)
        for (i in grid.indices) if (labels[i] != 0) sizes[find(labels[i])]++
        return Labeling(labels, parent, sizes)
    }

    // --- Zhang–Suen thinning ---
    private fun thinZhangSuen(g: IntArray, w: Int, h: Int) {
        val toClear = ArrayList<Int>()
        var changed = true
        while (changed) {
            changed = false
            for (step in 0..1) {
                toClear.clear()
                var y = 1
                while (y < h - 1) {
                    var x = 1
                    while (x < w - 1) {
                        val idx = y * w + x
                        if (g[idx] == 1) {
                            val p2 = g[idx - w]; val p3 = g[idx - w + 1]; val p4 = g[idx + 1]
                            val p5 = g[idx + w + 1]; val p6 = g[idx + w]; val p7 = g[idx + w - 1]
                            val p8 = g[idx - 1]; val p9 = g[idx - w - 1]
                            val b = p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9
                            if (b in 2..6) {
                                val a = trans(p2, p3) + trans(p3, p4) + trans(p4, p5) + trans(p5, p6) +
                                    trans(p6, p7) + trans(p7, p8) + trans(p8, p9) + trans(p9, p2)
                                if (a == 1) {
                                    val c1: Boolean; val c2: Boolean
                                    if (step == 0) {
                                        c1 = p2 * p4 * p6 == 0; c2 = p4 * p6 * p8 == 0
                                    } else {
                                        c1 = p2 * p4 * p8 == 0; c2 = p2 * p6 * p8 == 0
                                    }
                                    if (c1 && c2) toClear.add(idx)
                                }
                            }
                        }
                        x++
                    }
                    y++
                }
                if (toClear.isNotEmpty()) { for (i in toClear) g[i] = 0; changed = true }
            }
        }
    }

    private fun trans(a: Int, b: Int): Int = if (a == 0 && b == 1) 1 else 0

    // --- skeleton graph trace ---
    private fun traceBranches(skel: IntArray, w: Int, h: Int): List<List<Int>> {
        val off = intArrayOf(-w - 1, -w, -w + 1, -1, 1, w - 1, w, w + 1)
        val deg = IntArray(skel.size)
        val fg = ArrayList<Int>()
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val idx = y * w + x
                if (skel[idx] == 1) {
                    var d = 0
                    for (o in off) if (skel[idx + o] == 1) d++
                    deg[idx] = d
                    fg.add(idx)
                }
                x++
            }
            y++
        }
        val usedEdge = HashSet<Long>()
        fun edge(a: Int, b: Int) = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)
        val branches = ArrayList<List<Int>>()

        fun walk(start: Int, first: Int): List<Int> {
            val pts = ArrayList<Int>()
            pts.add(start)
            var prev = start
            var cur = first
            while (true) {
                pts.add(cur)
                usedEdge.add(edge(prev, cur)); usedEdge.add(edge(cur, prev))
                if (deg[cur] != 2) break // endpoint or junction
                var nextPix = -1
                for (o in off) {
                    val n = cur + o
                    if (skel[n] == 1 && n != prev) { nextPix = n; break }
                }
                if (nextPix == -1) break
                prev = cur; cur = nextPix
            }
            return pts
        }

        // From nodes (endpoints + junctions).
        for (idx in fg) {
            if (deg[idx] == 2) continue
            for (o in off) {
                val n = idx + o
                if (skel[n] == 1 && !usedEdge.contains(edge(idx, n))) branches.add(walk(idx, n))
            }
        }
        // Remaining loops (all deg==2, no nodes).
        for (idx in fg) {
            if (deg[idx] != 2) continue
            for (o in off) {
                val n = idx + o
                if (skel[n] == 1 && !usedEdge.contains(edge(idx, n))) { branches.add(walk(idx, n)); break }
            }
        }
        return branches
    }

    // --- Douglas–Peucker (on world [x,z] points) ---
    private fun douglasPeucker(pts: List<FloatArray>, eps: Float): List<FloatArray> {
        if (pts.size < 3) return pts
        val keep = BooleanArray(pts.size)
        keep[0] = true; keep[pts.size - 1] = true
        dpRec(pts, 0, pts.size - 1, eps, keep)
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    private fun dpRec(pts: List<FloatArray>, a: Int, b: Int, eps: Float, keep: BooleanArray) {
        if (b <= a + 1) return
        val ax = pts[a][0]; val az = pts[a][1]
        val bx = pts[b][0]; val bz = pts[b][1]
        val dx = bx - ax; val dz = bz - az
        val len = sqrt(dx * dx + dz * dz)
        var maxD = -1f; var maxI = -1
        for (i in a + 1 until b) {
            val px = pts[i][0]; val pz = pts[i][1]
            val d = if (len < 1e-6f) hypot(px - ax, pz - az)
            else abs(dz * px - dx * pz + bx * az - bz * ax) / len
            if (d > maxD) { maxD = d; maxI = i }
        }
        if (maxD > eps && maxI > 0) {
            keep[maxI] = true
            dpRec(pts, a, maxI, eps, keep)
            dpRec(pts, maxI, b, eps, keep)
        }
    }

    /**
     * Sets each polyline's `dashed` flag (0=solid, 1=dashed) by grouping short, near-parallel,
     * co-linear, regularly-spaced segments into dashed lanes. Long segments are solid; ungrouped short
     * segments default to solid. Operates on world-metre geometry.
     */
    private fun classifyDashed(pls: List<LanePolyline>): List<LanePolyline> {
        val n = pls.size
        if (n == 0) return pls
        val dirX = FloatArray(n); val dirZ = FloatArray(n)
        val midX = FloatArray(n); val midZ = FloatArray(n)
        val len = FloatArray(n)
        for (k in 0 until n) {
            val p = pls[k].points
            val ax = p.first()[0]; val az = p.first()[1]; val bx = p.last()[0]; val bz = p.last()[1]
            var dx = bx - ax; var dz = bz - az
            val l = hypot(dx, dz)
            if (l > 1e-3f) { dx /= l; dz /= l }
            dirX[k] = dx; dirZ[k] = dz
            midX[k] = (ax + bx) / 2f; midZ[k] = (az + bz) / 2f
            len[k] = pls[k].lengthM()
        }
        val flag = IntArray(n) // 0 = solid
        val used = BooleanArray(n)
        for (i in 0 until n) {
            if (used[i] || len[i] > MAX_DASH_LEN_M) continue
            val group = ArrayList<Int>()
            group.add(i)
            for (j in 0 until n) {
                if (j == i || used[j] || len[j] > MAX_DASH_LEN_M) continue
                if (abs(dirX[i] * dirX[j] + dirZ[i] * dirZ[j]) < 0.95f) continue // parallel?
                val rx = midX[j] - midX[i]; val rz = midZ[j] - midZ[i]
                val perp = abs(rx * -dirZ[i] + rz * dirX[i]) // distance from i's line
                if (perp < LANE_HALF_W_M) group.add(j)
            }
            if (group.size >= 3) {
                val proj = group.map { midX[it] * dirX[i] + midZ[it] * dirZ[i] }.sorted()
                var regular = 0
                for (g in 1 until proj.size) if (proj[g] - proj[g - 1] in 1.0f..15.0f) regular++
                if (regular >= group.size - 1) for (g in group) { flag[g] = 1; used[g] = true }
            }
        }
        return pls.mapIndexed { k, pl -> if (pl.dashed == flag[k]) pl else pl.copy(dashed = flag[k]) }
    }

    private companion object {
        const val PAD = 2 // grid margin (px) so morphological close can thicken thin axis-aligned lines
        const val MAX_DASH_LEN_M = 6.0f // a single dash segment is shorter than this
        const val LANE_HALF_W_M = 0.6f  // co-linearity tolerance perpendicular to the lane direction
    }
}
