package dev.amepaper.ai

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lines an AI result up with the picture it was made from, and judges whether it's usable.
 *
 * Image-editing models (FLUX, Gemini) redraw the whole frame and often nudge or rescale the
 * picture a little, so pasting the original back on top leaves seams where things don't
 * continue. This finds where the picture ended up in the result (scale, slight stretch, shift)
 * so the result can be moved back into place before it's used.
 *
 * Coordinates are normalised to the frame (0..1). The fit maps a frame point u to the AI
 * picture's point a = (u − 0.5)·(sx, sy) + 0.5 + (dx, dy).
 */
object Align {

    class Lum(val w: Int, val h: Int, val v: FloatArray) {
        /** Bilinear sample at normalised (x, y); NaN outside. */
        fun at(nx: Float, ny: Float): Float {
            val x = nx * w - 0.5f
            val y = ny * h - 0.5f
            if (x < -0.5f || y < -0.5f || x > w - 0.5f || y > h - 0.5f) return Float.NaN
            val cx = x.coerceIn(0f, (w - 1).toFloat())
            val cy = y.coerceIn(0f, (h - 1).toFloat())
            val x0 = min(cx.toInt(), w - 2).coerceAtLeast(0)
            val y0 = min(cy.toInt(), h - 2).coerceAtLeast(0)
            val fx = (cx - x0).coerceIn(0f, 1f)
            val fy = (cy - y0).coerceIn(0f, 1f)
            val x1 = min(x0 + 1, w - 1)
            val y1 = min(y0 + 1, h - 1)
            val a = v[y0 * w + x0]
            val b = v[y0 * w + x1]
            val c = v[y1 * w + x0]
            val d = v[y1 * w + x1]
            return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy
        }
    }

    /** Luminance (0..1) of ARGB pixels. */
    fun lum(px: IntArray, w: Int, h: Int): Lum {
        val v = FloatArray(w * h)
        for (i in v.indices) {
            val p = px[i]
            v[i] = (0.299f * ((p shr 16) and 0xff) + 0.587f * ((p shr 8) and 0xff) + 0.114f * (p and 0xff)) / 255f
        }
        return Lum(w, h, v)
    }

    data class Fit(val sx: Float, val sy: Float, val dx: Float, val dy: Float, val ncc: Float) {
        fun mapX(u: Float) = (u - 0.5f) * sx + 0.5f + dx
        fun mapY(u: Float) = (u - 0.5f) * sy + 0.5f + dy
    }

    val IDENTITY = Fit(1f, 1f, 0f, 0f, 0f)

    /** Sample points inside the picture, a little in from its edges, with the reference values there. */
    private class Points(val x: FloatArray, val y: FloatArray, val r: FloatArray, val n: Int)

    private fun points(ref: Lum, keepL: Float, keepT: Float, keepR: Float, keepB: Float, step: Int): Points {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val rs = ArrayList<Float>()
        val mx = 1.5f / ref.w
        val my = 1.5f / ref.h
        var j = 0
        while (j < ref.h) {
            val ny = (j + 0.5f) / ref.h
            if (ny > keepT + my && ny < keepB - my) {
                var i = 0
                while (i < ref.w) {
                    val nx = (i + 0.5f) / ref.w
                    if (nx > keepL + mx && nx < keepR - mx) {
                        xs += nx
                        ys += ny
                        rs += ref.v[j * ref.w + i]
                    }
                    i += step
                }
            }
            j += step
        }
        return Points(xs.toFloatArray(), ys.toFloatArray(), rs.toFloatArray(), xs.size)
    }

    /** Normalised cross-correlation of the reference points with [ai] under the fit; −1 if too few land inside. */
    private fun score(p: Points, ai: Lum, sx: Float, sy: Float, dx: Float, dy: Float): Float {
        var n = 0
        var sr = 0.0
        var sa = 0.0
        var srr = 0.0
        var saa = 0.0
        var sra = 0.0
        for (k in 0 until p.n) {
            val a = ai.at((p.x[k] - 0.5f) * sx + 0.5f + dx, (p.y[k] - 0.5f) * sy + 0.5f + dy)
            if (a.isNaN()) continue
            val r = p.r[k]
            n++
            sr += r
            sa += a
            srr += r * r
            saa += a * a
            sra += r * a
        }
        if (n < p.n * 0.85f || n < 16) return -1f
        val vr = srr - sr * sr / n
        val va = saa - sa * sa / n
        if (vr <= 1e-9 || va <= 1e-9) return 0f
        return ((sra - sr * sa / n) / sqrt(vr * va)).toFloat()
    }

    /**
     * Finds the fit. [refSmall]/[aiSmall] are ~96 px wide copies for the coarse search,
     * [refBig]/[aiBig] ~256 px for refining. [keep*] is the picture's area in the frame (0..1).
     */
    fun find(
        refSmall: Lum, aiSmall: Lum, refBig: Lum, aiBig: Lum,
        keepL: Float, keepT: Float, keepR: Float, keepB: Float,
        aspect: Float = 1f,
    ): Fit {
        val pc = points(refSmall, keepL, keepT, keepR, keepB, 2)
        if (pc.n < 16) return IDENTITY
        var best = IDENTITY.copy(ncc = score(pc, aiSmall, 1f, 1f, 0f, 0f))
        // coarse: scale 0.82–1.18, a slight stretch either way around what the shapes suggest
        // ([aspect]: frame shape ÷ result shape, for a result that came back a different shape),
        // shifts up to 10% of the frame
        for (si in -9..9) {
            val s = 1f + si * 0.02f
            for (ri in -2..2) {
                val st = aspect * (1f + ri * 0.03f)
                val sx = s * sqrt(st)
                val sy = s / sqrt(st)
                for (yi in -8..8) {
                    val dy = yi * 0.0125f
                    for (xi in -8..8) {
                        val dx = xi * 0.0125f
                        val v = score(pc, aiSmall, sx, sy, dx, dy)
                        if (v > best.ncc) best = Fit(sx, sy, dx, dy, v)
                    }
                }
            }
        }
        // refine on the bigger copies around the best coarse fit
        val pf = points(refBig, keepL, keepT, keepR, keepB, 3)
        if (pf.n < 16) return best
        val c0 = best
        var fine = c0.copy(ncc = score(pf, aiBig, c0.sx, c0.sy, c0.dx, c0.dy))
        for (pass in 0..2) {
            val ds = floatArrayOf(0.008f, 0.003f, 0.0012f)[pass]
            val dd = floatArrayOf(0.004f, 0.0015f, 0.0006f)[pass]
            val c = fine
            for (a in -2..2) for (b in -2..2) {
                val sx = c.sx + a * ds
                val sy = c.sy + b * ds
                for (yi in -3..3) for (xi in -3..3) {
                    val dx = c.dx + xi * dd
                    val dy = c.dy + yi * dd
                    val v = score(pf, aiBig, sx, sy, dx, dy)
                    if (v > fine.ncc) fine = Fit(sx, sy, dx, dy, v)
                }
            }
        }
        return fine
    }

    /**
     * How usable the (already aligned) result is: the share of the filled area that's still
     * black (the model left the space empty), and how much fine detail the filled area has
     * compared with the picture (low = blurry or the soft placeholder left as it was).
     */
    data class Quality(val black: Float, val detail: Float)

    fun quality(aligned: Lum, keepL: Float, keepT: Float, keepR: Float, keepB: Float): Quality {
        val w = aligned.w
        val h = aligned.h
        var fillN = 0
        var blackN = 0
        var fillHf = 0.0
        var picN = 0
        var picHf = 0.0
        val mx = 2f / w
        val my = 2f / h
        for (j in 1 until h - 1) {
            val ny = (j + 0.5f) / h
            for (i in 1 until w - 1) {
                val nx = (i + 0.5f) / w
                val k = j * w + i
                val c = aligned.v[k]
                val lap = abs(4 * c - aligned.v[k - 1] - aligned.v[k + 1] - aligned.v[k - w] - aligned.v[k + w])
                val inPic = nx > keepL + mx && nx < keepR - mx && ny > keepT + my && ny < keepB - my
                val inFill = nx < keepL - mx || nx > keepR + mx || ny < keepT - my || ny > keepB + my
                if (inPic) {
                    picN++
                    picHf += lap
                } else if (inFill) {
                    fillN++
                    fillHf += lap
                    if (c < 0.045f) blackN++
                }
            }
        }
        if (fillN == 0) return Quality(0f, 1f)
        val black = blackN.toFloat() / fillN
        val detail = if (picN == 0 || picHf <= 1e-9) 1f else ((fillHf / fillN) / (picHf / picN)).toFloat()
        return Quality(black, detail)
    }

    /** One number to compare attempts: well placed, not left black, not mush. */
    fun rating(f: Fit, q: Quality): Float = max(0f, f.ncc) * (1f - q.black) * min(1f, q.detail / 0.35f)

    fun good(f: Fit, q: Quality): Boolean = f.ncc >= 0.55f && q.black < 0.08f && q.detail > 0.25f
}
