package io.github.baeseungwon1010.officecanvas.pdf

/**
 * A glyph's outline recovered from an antialiased drawing of it, where the platform draws text
 * but won't give its outlines (the browser).
 *
 * The edge is where coverage crosses one half, found between pixel centers by interpolating the
 * coverage (marching squares), so it lands within a small fraction of a pixel of the true edge;
 * each closed edge is then thinned to the points that keep it within [TOLERANCE_PX]. The outer
 * edges and the holes come out wound opposite ways, so filling with either rule draws the glyph.
 */
internal object GlyphTrace {

    /** How far (in raster pixels) a thinned edge may stray from the traced one. */
    const val TOLERANCE_PX = 0.2

    /**
     * Traces [alpha] (coverage 0..255, [w] x [h], row by row, y down), drawn [emPx] pixels to the
     * em with the glyph's origin at ([ox], [oy]), into [out] in thousandths of an em, y up.
     */
    fun trace(alpha: ByteArray, w: Int, h: Int, ox: Double, oy: Double, emPx: Double, out: PdfWriter.Outline) {
        if (w <= 0 || h <= 0 || alpha.size < w * h) return
        // The samples, padded by a ring of empty ones so every edge closes.
        val gw = w + 2; val gh = h + 2
        fun v(x: Int, y: Int): Int = if (x < 1 || y < 1 || x > w || y > h) 0 else alpha[(y - 1) * w + x - 1].toInt() and 0xFF
        // Edge ids: 2*(y*gw+x) the edge from sample (x,y) rightwards, +1 the one downwards.
        val next = IntArray(2 * gw * gh) { -1 }
        val ex = DoubleArray(next.size); val ey = DoubleArray(next.size)
        val placed = BooleanArray(next.size)
        fun cross(id: Int): Int {
            if (placed[id]) return id
            placed[id] = true
            val s = id shr 1; val x = s % gw; val y = s / gw
            val down = id and 1 == 1
            val a = v(x, y); val b = if (down) v(x, y + 1) else v(x + 1, y)
            val t = ((HALF - a).toDouble() / (b - a)).coerceIn(0.0, 1.0)
            // (Sample (x, y) is the center of pixel (x-1, y-1).)
            ex[id] = x - 0.5 + (if (down) 0.0 else t)
            ey[id] = y - 0.5 + (if (down) t else 0.0)
            return id
        }
        val ids = IntArray(4); val ins = BooleanArray(4)
        for (y in 0 until gh - 1) for (x in 0 until gw - 1) {
            ins[0] = v(x, y) >= HALF; ins[1] = v(x + 1, y) >= HALF; ins[2] = v(x + 1, y + 1) >= HALF; ins[3] = v(x, y + 1) >= HALF
            val n = ins.count { it }
            if (n == 0 || n == 4) continue
            // The cell's edges clockwise (on screen) from its top-left corner: top, right, bottom, left.
            ids[0] = 2 * (y * gw + x); ids[1] = 2 * (y * gw + x + 1) + 1; ids[2] = 2 * ((y + 1) * gw + x); ids[3] = 2 * (y * gw + x) + 1
            // Edge k runs from corner k to corner k+1; an edge entering the inside pairs with the
            // next one leaving it, unless a saddle's middle is inside, which joins the two corners.
            val saddle = n == 2 && ins[0] == ins[2]
            val middleIn = saddle && (v(x, y) + v(x + 1, y) + v(x + 1, y + 1) + v(x, y + 1)) >= 4 * HALF
            for (k in 0 until 4) {
                if (ins[k] || !ins[(k + 1) % 4]) continue // not entering
                var j = if (middleIn) (k + 3) % 4 else (k + 1) % 4
                while (!(ins[j] && !ins[(j + 1) % 4])) j = if (middleIn) (j + 3) % 4 else (j + 1) % 4
                next[cross(ids[k])] = cross(ids[j])
            }
        }
        val k = 1000.0 / emPx
        var xs = DoubleArray(256); var ys = DoubleArray(256)
        for (start in next.indices) {
            if (next[start] < 0) continue
            var n = 0
            var e = start
            while (e >= 0) {
                if (n == xs.size) { xs = xs.copyOf(n * 2); ys = ys.copyOf(n * 2) }
                xs[n] = ex[e]; ys[n] = ey[e]; n++
                val to = next[e]; next[e] = -1; e = to
                if (e == start) break
            }
            if (n < 3) continue
            val keep = thin(xs, ys, n)
            var first = true
            for (i in keep) {
                val gx = (xs[i] - ox) * k; val gy = (oy - ys[i]) * k
                if (first) { out.moveTo(gx, gy); first = false } else out.lineTo(gx, gy)
            }
            if (!first) out.close()
        }
    }

    private const val HALF = 128

    /** The points of the closed edge [xs], [ys] that keep it within [TOLERANCE_PX] (Douglas-Peucker, from its two farthest-apart points). */
    private fun thin(xs: DoubleArray, ys: DoubleArray, n: Int): List<Int> {
        // Split at point 0 and the point farthest from it, so both halves are open runs.
        var far = 0; var best = -1.0
        for (i in 1 until n) { val d = sq(xs[i] - xs[0]) + sq(ys[i] - ys[0]); if (d > best) { best = d; far = i } }
        val keep = BooleanArray(n)
        keep[0] = true; keep[far] = true
        val stack = ArrayList<Int>()
        fun run(a: Int, b: Int) { stack += a; stack += b }
        run(0, far); run(far, n) // (n is point 0 again)
        val tol2 = TOLERANCE_PX * TOLERANCE_PX
        while (stack.isNotEmpty()) {
            val b = stack.removeAt(stack.size - 1); val a = stack.removeAt(stack.size - 1)
            if (b - a < 2) continue
            val ax = xs[a]; val ay = ys[a]; val bx = xs[b % n]; val by = ys[b % n]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var worst = -1; var wd = tol2
            for (i in a + 1 until b) {
                val px = xs[i] - ax; val py = ys[i] - ay
                val d = if (len2 == 0.0) px * px + py * py else {
                    val c = px * dy - py * dx; c * c / len2
                }
                if (d > wd) { wd = d; worst = i }
            }
            if (worst >= 0) { keep[worst] = true; run(a, worst); run(worst, b) }
        }
        return (0 until n).filter { keep[it] }
    }

    private fun sq(v: Double) = v * v
}
