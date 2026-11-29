package dev.amepaper.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import android.view.Surface
import dev.amepaper.data.Loop
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What a moving wallpaper needs: the file, its loop, and the framing (crop in picture fractions,
 * may reach outside the picture when zoomed out) at [outW]×[outH].
 */
data class MotionSpec(
    val path: String,
    val gif: Boolean,
    val loop: Loop,
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float,
    val outW: Int,
    val outH: Int,
    val black: Boolean,
    val soft: Float,
    val blur: Float = 0.65f,
    val dim: Float = 0.2f,
)

/** Shared GL programs for moving wallpapers, one set per GL context. */
class MotionGL {
    var oes = 0
        private set
    var flat = 0
        private set
    var blur = 0
        private set
    private var quad: FloatBuffer? = null
    private val locs = HashMap<String, Int>()

    fun init() {
        locs.clear()
        oes = program(VERT, frag(true))
        flat = program(VERT, frag(false))
        blur = program(VERT, BLUR)
        quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        }
    }

    fun u(p: Int, name: String): Int = locs.getOrPut("$p/$name") { GLES30.glGetUniformLocation(p, name) }

    fun draw(fbo: Int, w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Blurs [src] (sampled [spread] source texels apart) into [fbo]. */
    fun blurInto(src: Int, srcW: Int, srcH: Int, fbo: Int, w: Int, h: Int, spread: Float) {
        GLES30.glUseProgram(blur)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, src)
        GLES30.glUniform1i(u(blur, "uSrc"), 0)
        GLES30.glUniform2f(u(blur, "uStep"), spread / srcW, spread / srcH)
        draw(fbo, w, h)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Motion shader failed: " + GLES30.glGetShaderInfoLog(s))
            GLES30.glDeleteShader(s)
            return 0
        }
        return s
    }

    private fun program(v: String, f: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, v)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, f)
        if (vs == 0 || fs == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glBindAttribLocation(p, 0, "aPos")
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Motion program failed: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    companion object {
        private const val TAG = "AmeMotion"

        private const val VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        // FBO row 0 holds the top of the picture, matching how bitmaps are uploaded, so the
        // rain shader reads these exactly like a still picture's textures.
        private fun frag(oes: Boolean): String = (if (oes) {
            "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n"
        } else {
            "#version 300 es\n"
        }) + """
precision highp float;
in vec2 vUv;
out vec4 o;
""" + (if (oes) {
            """
uniform samplerExternalOES uA;
uniform samplerExternalOES uB;
uniform mat4 uMa;
uniform mat4 uMb;
uniform float uBlend;
vec3 src(vec2 p) {
    vec2 g = vec2(p.x, 1.0 - p.y);
    vec3 a = texture(uA, (uMa * vec4(g, 0.0, 1.0)).xy).rgb;
    if (uBlend > 0.001) {
        vec3 b = texture(uB, (uMb * vec4(g, 0.0, 1.0)).xy).rgb;
        a = mix(a, b, uBlend);
    }
    return a;
}
"""
        } else {
            """
uniform sampler2D uImg;
vec3 src(vec2 p) { return texture(uImg, p).rgb; }
"""
        }) + """
uniform vec4 uCrop;      // l, t, r, b in picture fractions (top-left origin)
uniform float uMode;     // 0 = whole picture, 1 = framing with moving blur fill, 2 = framing with black
uniform sampler2D uSmall;
uniform vec2 uBand;      // edge blend width, in picture fractions
uniform vec4 uExt;       // which sides reach past the picture (left, top, right, bottom)
uniform float uGain;     // brightness of the fill (the editor's Darken)
void main() {
    vec2 p = vec2(mix(uCrop.x, uCrop.z, vUv.x), mix(uCrop.y, uCrop.w, vUv.y));
    vec3 pic = src(clamp(p, 0.0, 1.0));
    if (uMode < 0.5) { o = vec4(pic, 1.0); return; }
    vec3 fill = vec3(0.0);
    if (uMode < 1.5) {
        vec2 m = 1.0 - abs(1.0 - mod(p, 2.0));   // mirrored, from the blurred copy
        fill = texture(uSmall, m).rgb * uGain;
    }
    bool inside = p.x >= 0.0 && p.y >= 0.0 && p.x <= 1.0 && p.y <= 1.0;
    float ex = min(uExt.x > 0.5 ? p.x : 9.0, uExt.z > 0.5 ? 1.0 - p.x : 9.0) / max(uBand.x, 1e-4);
    float ey = min(uExt.y > 0.5 ? p.y : 9.0, uExt.w > 0.5 ? 1.0 - p.y : 9.0) / max(uBand.y, 1e-4);
    float k = inside ? smoothstep(0.0, 1.0, clamp(min(ex, ey), 0.0, 1.0)) : 0.0;
    o = vec4(mix(fill, pic, k), 1.0);
}
"""

        private const val BLUR = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 o;
uniform sampler2D uSrc;
uniform vec2 uStep;
void main() {
    vec3 c = vec3(0.0);
    float wsum = 0.0;
    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            float w = exp(-float(x * x + y * y) / 4.5);
            c += texture(uSrc, vUv + vec2(float(x), float(y)) * uStep).rgb * w;
            wsum += w;
        }
    }
    o = vec4(c / wsum, 1.0);
}
"""
    }
}

/** An offscreen texture to draw into. */
private class Target(val w: Int, val h: Int) {
    val tex: Int
    val fbo: Int

    init {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        tex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, ids, 0)
        fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun delete() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
    }
}

/** One video decoder feeding a SurfaceTexture. */
private class VideoPlayer(path: String, val oesTex: Int, looping: Boolean, private val onReady: (VideoPlayer) -> Unit) {
    val st = SurfaceTexture(oesTex)
    private val surface = Surface(st)
    val mp = MediaPlayer()
    val mtx = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    @Volatile
    var fresh = false

    @Volatile
    var prepared = false
    var failed = false

    init {
        st.setOnFrameAvailableListener { fresh = true }
        try {
            mp.setDataSource(path)
            mp.setSurface(surface)
            mp.setVolume(0f, 0f)
            mp.isLooping = looping
            mp.setOnPreparedListener {
                prepared = true
                onReady(this)
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.e("AmeMotion", "Video error $what/$extra")
                failed = true
                true
            }
            mp.prepareAsync()
        } catch (t: Throwable) {
            Log.e("AmeMotion", "Couldn't open video", t)
            failed = true
        }
    }

    /** Takes the newest decoded frame, if any (GL thread). */
    fun latch(): Boolean {
        if (!fresh) return false
        fresh = false
        return try {
            st.updateTexImage()
            st.getTransformMatrix(mtx)
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun seek(ms: Long) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST) else mp.seekTo(ms.toInt())
        } catch (_: Throwable) {
        }
    }

    fun release() {
        runCatching { mp.setOnPreparedListener(null) }
        runCatching { mp.release() }
        runCatching { surface.release() }
        runCatching { st.release() }
    }
}

/**
 * A playing video or GIF, rendered every frame into sharp / mid / fog textures (the same set a
 * still picture has), so the rain shader draws over it unchanged. Lives on the GL thread.
 *
 * Videos loop the chosen part. With a seam, a second decoder starts the loop again slightly
 * before the end and the two are cross-faded, so the repeat has no visible jump.
 */
class MotionLayer(val spec: MotionSpec, private val gl: MotionGL) {
    private val outW = max(16, spec.outW)
    private val outH = max(16, spec.outH)
    private val sharpT = Target(outW, outH)
    private val midT = Target(max(8, outW / 3), max(8, outH / 3))
    private val fogT = Target(max(4, outW / 8), max(4, outH / 8))
    private val smallRaw = Target(max(8, outW / 8), max(8, outH / 8))
    private val small = Target(max(8, outW / 8), max(8, outH / 8))

    val sharp get() = sharpT.tex
    val mid get() = midT.tex
    val fog get() = fogT.tex

    /** A first frame has been drawn (until then the poster still shows). */
    var ready = false
        private set

    var failed = false
        private set

    @Volatile
    private var playing = false
    private val oesIds = IntArray(2)
    private var players = arrayOfNulls<VideoPlayer>(2)
    private var active = 0
    private var fadeStartNs = 0L
    private var blending = false

    // GIF
    @Suppress("DEPRECATION")
    private var movie: android.graphics.Movie? = null
    private var gifBmp: Bitmap? = null
    private var gifTex = 0
    private var gifStartNs = 0L
    private var gifLastMs = -1

    private val loopEnd = spec.loop.end()
    private val loopStart = spec.loop.startMs.coerceIn(0L, max(0L, loopEnd - 300L))
    private val seam = if (loopEnd - loopStart > 1200L) min(spec.loop.seamMs, (loopEnd - loopStart) / 3) else 0L
    private val simple = !spec.gif && !spec.loop.trimmed && seam == 0L

    init {
        if (spec.gif) {
            @Suppress("DEPRECATION")
            movie = runCatching { android.graphics.Movie.decodeFile(spec.path) }.getOrNull()
            val m = movie
            if (m == null || m.width() <= 0 || m.height() <= 0) {
                failed = true
            } else {
                val k = min(1f, 1024f / max(m.width(), m.height()))
                gifBmp = Bitmap.createBitmap(
                    max(1, (m.width() * k).roundToInt()), max(1, (m.height() * k).roundToInt()), Bitmap.Config.ARGB_8888,
                )
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                gifTex = ids[0]
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gifTex)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            }
        } else {
            GLES30.glGenTextures(2, oesIds, 0)
            for (id in oesIds) {
                GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            }
            players[0] = VideoPlayer(spec.path, oesIds[0], simple) { p -> onPrepared(p, first = true) }
            if (!simple) players[1] = VideoPlayer(spec.path, oesIds[1], false) { p -> onPrepared(p, first = false) }
        }
    }

    private fun onPrepared(p: VideoPlayer, first: Boolean) {
        p.seek(loopStart)
        if (first && playing) runCatching { p.mp.start() }
    }

    fun play() {
        if (playing) return
        playing = true
        if (spec.gif) {
            gifStartNs = System.nanoTime() - gifLastMs.coerceAtLeast(0) * 1_000_000L
            return
        }
        players[active]?.let { if (it.prepared) runCatching { it.mp.start() } }
        if (blending) players[1 - active]?.let { if (it.prepared) runCatching { it.mp.start() } }
    }

    fun pause() {
        if (!playing) return
        playing = false
        for (p in players) p?.let { if (it.prepared) runCatching { if (it.mp.isPlaying) it.mp.pause() } }
    }

    /** Renders the newest frame, if there is one. Returns true when the textures changed. */
    fun update(nowNs: Long): Boolean {
        if (failed) return false
        return if (spec.gif) updateGif(nowNs) else updateVideo(nowNs)
    }

    private fun updateVideo(nowNs: Long): Boolean {
        val a = players[active] ?: return false
        if (a.failed) {
            failed = true
            return false
        }
        if (!simple && playing && a.prepared) {
            val b = players[1 - active]
            val pos = runCatching { a.mp.currentPosition.toLong() }.getOrDefault(0L)
            if (!blending && b != null && b.prepared && pos >= loopEnd - seam - 30L) {
                runCatching { b.mp.start() }
                blending = true
                fadeStartNs = nowNs
            }
            if (blending) {
                val t = if (seam <= 0L) 1f else ((nowNs - fadeStartNs) / 1e6f / seam).coerceIn(0f, 1f)
                if (t >= 1f) {
                    // the next loop has taken over: park the old player at the start for next time
                    runCatching { a.mp.pause() }
                    a.seek(loopStart)
                    active = 1 - active
                    blending = false
                }
            }
        }
        var changed = false
        for (p in players) if (p != null && p.latch()) changed = true
        if (!changed && ready) return false
        if (!changed) return false
        val blend = if (blending && seam > 0L) ((nowNs - fadeStartNs) / 1e6f / seam).coerceIn(0f, 1f) else 0f
        renderAll(blend)
        ready = true
        return true
    }

    private fun updateGif(nowNs: Long): Boolean {
        val m = movie ?: return false
        val bmp = gifBmp ?: return false
        val dur = max(1, m.duration())
        val ms = if (playing) (((nowNs - gifStartNs) / 1_000_000L) % dur).toInt() else max(0, gifLastMs)
        // GIFs rarely go past 50 fps; skip redraws within the same 20 ms
        if (ready && gifLastMs >= 0 && ms / 20 == gifLastMs / 20) return false
        gifLastMs = ms
        m.setTime(ms)
        bmp.eraseColor(0)
        val c = Canvas(bmp)
        c.scale(bmp.width.toFloat() / m.width(), bmp.height.toFloat() / m.height())
        m.draw(c, 0f, 0f)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gifTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        renderAll(0f)
        ready = true
        return true
    }

    private fun bindSource(prog: Int, blend: Float) {
        if (spec.gif) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gifTex)
            GLES30.glUniform1i(gl.u(prog, "uImg"), 0)
        } else {
            val a = players[active]
            val b = players[1 - active]
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, a?.oesTex ?: oesIds[0])
            GLES30.glUniform1i(gl.u(prog, "uA"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, b?.oesTex ?: oesIds[1])
            GLES30.glUniform1i(gl.u(prog, "uB"), 1)
            GLES30.glUniformMatrix4fv(gl.u(prog, "uMa"), 1, false, a?.mtx ?: IDENTITY, 0)
            GLES30.glUniformMatrix4fv(gl.u(prog, "uMb"), 1, false, b?.mtx ?: IDENTITY, 0)
            GLES30.glUniform1f(gl.u(prog, "uBlend"), if (b != null) blend else 0f)
        }
    }

    private fun renderAll(blend: Float) {
        val prog = if (spec.gif) gl.flat else gl.oes
        if (prog == 0 || gl.blur == 0) {
            failed = true
            return
        }
        // 1. the whole picture, small, then blurred: the moving fill around a zoomed-out framing
        GLES30.glUseProgram(prog)
        bindSource(prog, blend)
        GLES30.glUniform4f(gl.u(prog, "uCrop"), 0f, 0f, 1f, 1f)
        GLES30.glUniform1f(gl.u(prog, "uMode"), 0f)
        gl.draw(smallRaw.fbo, smallRaw.w, smallRaw.h)
        gl.blurInto(smallRaw.tex, smallRaw.w, smallRaw.h, small.fbo, small.w, small.h, 0.8f + 2.4f * spec.blur.coerceIn(0f, 1f))

        // 2. the framing at full size, with the fill and blended edges
        GLES30.glUseProgram(prog)
        bindSource(prog, blend)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, small.tex)
        GLES30.glUniform1i(gl.u(prog, "uSmall"), 2)
        GLES30.glUniform4f(gl.u(prog, "uCrop"), spec.l, spec.t, spec.r, spec.b)
        GLES30.glUniform1f(gl.u(prog, "uMode"), if (spec.black) 2f else 1f)
        GLES30.glUniform1f(gl.u(prog, "uGain"), 1f - spec.dim.coerceIn(0f, 0.9f))
        val picW = outW / max(1e-4f, spec.r - spec.l)
        val picH = outH / max(1e-4f, spec.b - spec.t)
        val band = 0.24f * spec.soft.coerceIn(0f, 1f) * min(picW, picH)
        GLES30.glUniform2f(gl.u(prog, "uBand"), max(1f, band) / picW, max(1f, band) / picH)
        GLES30.glUniform4f(
            gl.u(prog, "uExt"),
            if (spec.l < -0.001f) 1f else 0f, if (spec.t < -0.001f) 1f else 0f,
            if (spec.r > 1.001f) 1f else 0f, if (spec.b > 1.001f) 1f else 0f,
        )
        gl.draw(sharpT.fbo, sharpT.w, sharpT.h)

        // 3. the soft and foggy copies the rain looks through
        gl.blurInto(sharpT.tex, sharpT.w, sharpT.h, midT.fbo, midT.w, midT.h, 1.5f)
        gl.blurInto(midT.tex, midT.w, midT.h, fogT.fbo, fogT.w, fogT.h, 2.2f)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /** Frees everything. Pass false when the GL context is already gone (only the players are freed). */
    fun release(deleteGl: Boolean) {
        for (p in players) p?.release()
        players = arrayOfNulls(2)
        gifBmp?.recycle()
        gifBmp = null
        movie = null
        if (deleteGl) {
            sharpT.delete()
            midT.delete()
            fogT.delete()
            smallRaw.delete()
            small.delete()
            if (oesIds[0] != 0) GLES30.glDeleteTextures(2, oesIds, 0)
            if (gifTex != 0) GLES30.glDeleteTextures(1, intArrayOf(gifTex), 0)
        }
    }

    companion object {
        private val IDENTITY = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    }
}
