package dev.amepaper.render

import kotlin.math.max
import kotlin.math.min

/**
 * A blur whose size changes smoothly from row to row (for depth blur baked into still wallpapers).
 * Three box passes each way approximate a Gaussian; each box is taken from running sums with
 * fractional ends, so the size can grow continuously from nothing without steps or ghost edges.
 */
object DepthBlur {

    /** [px]: ARGB pixels, changed in place. [radius]: box radius in pixels for each row (< 0.5 = untouched). */
    fun apply(px: IntArray, w: Int, h: Int, radius: FloatArray) {
        var first = -1
        var last = -1
        for (y in 0 until h) if (radius[y] >= 0.5f) {
            if (first < 0) first = y
            last = y
        }
        if (first < 0) return
        val ch = FloatArray(w * h)
        val line = FloatArray(max(w, h))
        val out = FloatArray(max(w, h))
        val sums = DoubleArray(max(w, h) + 1)
        for (shift in intArrayOf(16, 8, 0)) {
            for (i in px.indices) ch[i] = ((px[i] shr shift) and 0xff).toFloat()
            repeat(3) {
                // across each row: one radius per row
                for (y in first..last) {
                    val r = radius[y]
                    if (r < 0.5f) continue
                    val o = y * w
                    for (x in 0 until w) line[x] = ch[o + x]
                    box(line, w, sums, out) { r }
                    for (x in 0 until w) ch[o + x] = out[x]
                }
                // down each column: the radius belongs to the row being written
                for (x in 0 until w) {
                    for (y in 0 until h) line[y] = ch[y * w + x]
                    box(line, h, sums, out) { y -> radius[y] }
                    for (y in first..last) if (radius[y] >= 0.5f) ch[y * w + x] = out[y]
                }
            }
            val mask = (0xff shl shift).inv()
            for (i in px.indices) {
                val v = (ch[i] + 0.5f).toInt().coerceIn(0, 255)
                px[i] = (px[i] and mask) or (v shl shift)
            }
        }
    }

    /** Box average of [v] (first [n] values) into [out], with a per-index radius; edges average what's there. */
    private inline fun box(v: FloatArray, n: Int, sums: DoubleArray, out: FloatArray, r: (Int) -> Float) {
        sums[0] = 0.0
        for (i in 0 until n) sums[i + 1] = sums[i] + v[i]
        for (i in 0 until n) {
            val rr = r(i)
            if (rr < 0.5f) {
                out[i] = v[i]
                continue
            }
            val lo = max(0f, i + 0.5f - rr)
            val hi = min(n.toFloat(), i + 0.5f + rr)
            out[i] = ((at(sums, v, n, hi) - at(sums, v, n, lo)) / (hi - lo)).toFloat()
        }
    }

    /** Sum of the values over [0, t), with the last value counted in part. */
    private fun at(sums: DoubleArray, v: FloatArray, n: Int, t: Float): Double {
        val i = t.toInt()
        if (i >= n) return sums[n]
        return sums[i] + (t - i) * v[i]
    }
}
