package dev.amepaper.wallpaper

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Picks the colour a Material You palette should be built from, the way Android's own wallpaper
 * colours do it (simplified): the hue that covers the most of the picture wins, with a bonus for
 * colourful hues so a small vivid subject can beat a large dull background. Greys don't count.
 */
object Seed {
    private const val BINS = 36

    /** [px] are ARGB pixels. Returns an opaque RGB colour. */
    fun pick(px: IntArray): Int {
        val count = IntArray(BINS)
        val sumC = FloatArray(BINS)
        val sumR = FloatArray(BINS)
        val sumG = FloatArray(BINS)
        val sumB = FloatArray(BINS)
        var total = 0
        var allR = 0f
        var allG = 0f
        var allB = 0f
        for (c in px) {
            if ((c ushr 24) < 128) continue
            val r = ((c shr 16) and 0xff) / 255f
            val g = ((c shr 8) and 0xff) / 255f
            val b = (c and 0xff) / 255f
            total++
            allR += r
            allG += g
            allB += b
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val chroma = hi - lo
            // too grey or too dark/bright to say anything about hue
            if (chroma < 0.1f || hi < 0.12f || lo > 0.94f) continue
            val h = hue(r, g, b, hi, chroma)
            val bin = ((h / 360f) * BINS).toInt().coerceIn(0, BINS - 1)
            count[bin]++
            sumC[bin] += chroma
            // vivid pixels pull the bin's colour towards them
            sumR[bin] += r * chroma
            sumG[bin] += g * chroma
            sumB[bin] += b * chroma
        }
        if (total == 0) return GOOGLE_BLUE
        var best = -1
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in 0 until BINS) {
            if (count[i] == 0) continue
            // a hue's share of the picture, counting its close neighbours (±15°)
            var near = 0
            for (d in -1..1) near += count[(i + d + BINS) % BINS]
            val share = near.toFloat() / total
            val avgC = sumC[i] / count[i] * 100f
            if (share < 0.01f || avgC < 12f) continue
            val score = share * 70f + (avgC - 48f) * (if (avgC < 48f) 0.1f else 0.3f)
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        if (best < 0) {
            // a black-and-white or very muted picture: its average colour
            return rgb(allR / total, allG / total, allB / total)
        }
        val w = sumC[best]
        return rgb(sumR[best] / w, sumG[best] / w, sumB[best] / w)
    }

    private fun hue(r: Float, g: Float, b: Float, hi: Float, c: Float): Float {
        val h = when (hi) {
            r -> ((g - b) / c).let { if (it < 0) it + 6f else it }
            g -> (b - r) / c + 2f
            else -> (r - g) / c + 4f
        }
        return (h * 60f).let { if (it >= 360f) it - 360f else abs(it) }
    }

    private fun rgb(r: Float, g: Float, b: Float): Int {
        fun ch(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xff shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    fun hex(c: Int): String = String.format("#%06X", c and 0xffffff)

    private const val GOOGLE_BLUE = 0xFF4285F4.toInt()
}
