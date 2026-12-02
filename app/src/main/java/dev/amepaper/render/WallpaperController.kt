package dev.amepaper.render

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.os.PowerManager
import android.util.Log
import dev.amepaper.data.Changer
import dev.amepaper.data.CropMath
import dev.amepaper.data.Placement
import dev.amepaper.data.Resolved
import dev.amepaper.data.WallImage
import dev.amepaper.data.K
import dev.amepaper.data.Look
import dev.amepaper.data.Library
import dev.amepaper.data.Prefs
import dev.amepaper.data.RainParams
import dev.amepaper.data.ScaleMode
import dev.amepaper.data.Screen
import dev.amepaper.data.Screens
import dev.amepaper.data.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Glue between settings / library and the renderer. Used by the live wallpaper engine and by
 * the preview in the Rain tab. Everything here runs on the main thread except image decoding.
 */
class WallpaperController(
    ctx: Context,
    private val renderer: RainRenderer,
    private val queue: (Runnable) -> Unit,
    private val requestRender: () -> Unit,
    private val preview: Boolean,
) : SharedPreferences.OnSharedPreferenceChangeListener {

    private val app = ctx.applicationContext
    private val sp = Prefs.sp(app)
    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var w = 0
    private var h = 0
    private var screen = Screen.HOME
    private var visible = false
    private var released = false
    private var looping = false
    private var fadeUntil = 0L
    private var shownKey: String? = null

    /** Screens this engine may have to show (both, when one engine serves home and lock). */
    var screens: Set<Screen> = setOf(Screen.HOME)
        set(value) {
            field = value
            updateThemeColors()
        }

    /** Colors of each screen's current picture, for the system's wallpaper color palette. */
    private val colors = HashMap<Screen, WallpaperColors>()

    /** What this wallpaper reports to Android: the home picture's colors (lock's if lock-only). */
    @Volatile
    var themeColors: WallpaperColors? = null
        private set

    /** Called (on the main thread) when [themeColors] changes, so the engine can tell Android. */
    var onColorsChanged: (() -> Unit)? = null

    private val prepared = HashMap<Screen, Prepared>()
    private val loading = HashMap<Screen, String>()

    private var lastFrameNs = 0L
    private var fpsCached = 30
    private var fpsCheckedAt = 0L

    /**
     * Frames are paced by the display's vsync (Choreographer), skipping whole vsyncs to hit the
     * chosen frame rate. Evenly spaced frames with exact timestamps make the motion smooth.
     */
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (released || !visible) {
                looping = false
                return
            }
            val anim = renderer.params.animated || renderer.fading || renderer.ambient || ambientOnScreen ||
                System.currentTimeMillis() < fadeUntil
            if (frameTimeNanos - fpsCheckedAt > 2_000_000_000L) {
                fpsCached = targetFps()
                fpsCheckedAt = frameTimeNanos
            }
            // drift and specks are slow: without rain, 24 fps is plenty and saves battery
            val fps = if (renderer.params.animated || renderer.fading) fpsCached else minOf(fpsCached, 24)
            val interval = 1_000_000_000L / fps
            // a little slack so e.g. 60 fps lands exactly on every other vsync of a 120 Hz screen
            if (frameTimeNanos - lastFrameNs >= interval - 2_000_000L || !anim) {
                lastFrameNs = frameTimeNanos
                renderer.frameNanos = frameTimeNanos
                requestRender()
            }
            if (anim) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                looping = false
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (released || !visible) return
            Changer.tick(app, System.currentTimeMillis())
            main.postDelayed(this, 30_000L)
        }
    }

    init {
        Library.init(app)
        sp.registerOnSharedPreferenceChangeListener(this)
        renderer.params = RainParams.read(sp)
        scope.launch {
            Library.albums.collect {
                refresh(fade = true)
                pushFx()   // a picture's own look may have changed
            }
        }
    }

    // ---------------------------------------------------------------- inputs

    fun postSurfaceSize(width: Int, height: Int) {
        main.post { setSurfaceSize(width, height) }
    }

    fun setSurfaceSize(width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        if (width == w && height == h) return
        w = width
        h = height
        if (!preview) Screens.record(app, w, h)
        prepared.clear()
        loading.clear()
        shownKey = null
        refresh(fade = false)
    }

    fun setScreen(s: Screen, fade: Boolean) {
        if (released) return
        if (s == screen && shownKey != null) return
        screen = s
        val p = prepared[s]
        if (p != null && p.key == keyFor(s)) {
            send(p, fade, 350f)
        } else {
            load(s, fade)
        }
        for (o in screens) {
            if (o != s && prepared[o]?.key != keyFor(o)) load(o, false)
        }
    }

    fun setVisible(v: Boolean) {
        if (released) return
        visible = v
        main.removeCallbacks(tickRunnable)
        if (v) {
            if (!preview) {
                Changer.tick(app, System.currentTimeMillis())
                main.postDelayed(tickRunnable, 30_000L)
            }
            refresh(fade = false) // catch any edit made while the wallpaper was hidden
            pushFx()
            requestRender()
            kick()
        }
    }

    fun setOffset(x: Float) {
        renderer.xOffset = x
        if (!looping) requestRender()
    }

    fun onConfigurationChanged() {
        pushFx()
    }

    fun release() {
        if (released) return
        released = true
        sp.unregisterOnSharedPreferenceChangeListener(this)
        scope.cancel()
        Choreographer.getInstance().removeFrameCallback(frame)
        main.removeCallbacks(tickRunnable)
        io.shutdownNow()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        if (released) return
        when {
            key == null -> {
                pushParams()
                pushFx()
                refresh(fade = true)
            }
            key == K.REFRESH.name -> {
                prepared.clear()
                loading.clear()
                shownKey = null
                refresh(fade = visible)
            }
            key in K.RAIN_KEYS -> pushParams()
            key in K.LIGHT_FX_KEYS || key in K.LOOK_KEYS -> pushFx()
            key in K.IMAGE_KEYS -> {
                refresh(fade = key == K.HOME_IMAGE.name || key == K.LOCK_IMAGE.name)
                if (!preview && sp.get(K.STATIC_MODE)) dev.amepaper.wallpaper.StaticWall.applySoon(app)
            }
        }
    }

    // ---------------------------------------------------------------- internals

    private fun scaleMode(): ScaleMode = ScaleMode.from(sp.get(K.SCALE))

    private fun blurFor(s: Screen): Float {
        val fx = K.fx(s)
        return if (sp.get(fx.blurOn)) sp.get(fx.blurAmt) else 0f
    }

    /**
     * Preview only: show this picture instead of the current one (the Look screen previews a
     * picture's own look). Null = the current wallpaper.
     */
    @Volatile
    var pinned: String? = null
        set(value) {
            field = value
            main.post {
                refresh(fade = false)
                pushFx()
            }
        }

    private fun imageFor(s: Screen): WallImage? = pinned?.let { Library.findImage(it) } ?: Changer.current(sp, s)

    /** The picture on screen has drift or light specks, so frames must keep coming. */
    @Volatile
    private var ambientOnScreen = false

    private fun fxFor(s: Screen): FloatArray {
        val fx = K.fx(s)
        var bright = if (sp.get(fx.brightOn)) sp.get(fx.brightAmt) else 1f
        if (sp.get(K.ADAPTIVE)) {
            val night = (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (night) bright *= 0.78f
        }
        val vig = if (sp.get(fx.vigOn)) sp.get(fx.vigAmt) else 0f
        val gray = if (sp.get(fx.grayOn)) sp.get(fx.grayAmt) else 0f
        val img = imageFor(s)
        val look = Look.of(sp, img)
        val rain = if (sp.get(if (s == Screen.HOME) K.RAIN_HOME else K.RAIN_LOCK) && look.rain) 1f else 0f
        // frost area: whole screen, a strip at the top, or strips at the top and bottom
        val stripTop = if (look.frostArea == "all") 1.5f else look.strip
        val stripBottom = if (look.frostArea == "edges") look.strip * 0.8f else 0f
        // automatic shade: only as much as the picture's own brightness needs
        val p = prepared[s]
        fun auto(lum: Float?): Float = if (!look.autoShade) 1f else smooth(0.28f, 0.68f, lum ?: 0.5f)
        val shadeTop = look.shadeTop * auto(p?.topLum)
        val shadeBottom = look.shadeBottom * auto(p?.bottomLum)
        val seed = ((img?.id?.hashCode() ?: 0) and 0xffff) / 65535f
        return floatArrayOf(
            bright, vig, gray, rain,
            look.frost, stripTop, stripBottom, look.pop,
            shadeTop, shadeBottom, look.reach, look.depth,
            if (look.drift) 1f else 0f, look.specks, seed, 0f,
        )
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun scrollFor(s: Screen): Boolean =
        s == Screen.HOME && sp.get(K.HSCROLL) && scaleMode() == ScaleMode.FILL

    private fun placement(s: Screen): Placement = Placement.forSize(s, w, h)

    private fun cropFor(img: WallImage, s: Screen): Resolved =
        CropMath.resolve(img, placement(s), w.toFloat() / maxOf(1, h))

    private fun keyFor(s: Screen): String? {
        if (w == 0 || h == 0) return null
        val img = imageFor(s) ?: return ImagePrep.placeholderKey(s, w, h)
        return ImagePrep.keyFor(img, cropFor(img, s).crop, s, w, h, scaleMode(), blurFor(s))
    }

    private fun pushParams() {
        renderer.params = RainParams.read(sp)
        requestRender()
        kick()
    }

    private fun pushFx() {
        val home = fxFor(Screen.HOME)
        val lock = fxFor(Screen.LOCK)
        val sh = scrollFor(Screen.HOME)
        queue(Runnable {
            renderer.updateFx(Screen.HOME, home, sh)
            renderer.updateFx(Screen.LOCK, lock, false)
        })
        val cur = if (screen == Screen.HOME) home else lock
        ambientOnScreen = cur[12] > 0.5f || cur[13] > 0.001f
        requestRender()
        kick()   // drift or specks may have just been turned on
    }

    /** Make sure the current screen shows the right image; preload the other screen. */
    private fun refresh(fade: Boolean) {
        if (released || w == 0 || h == 0) return
        val key = keyFor(screen)
        val p = prepared[screen]
        if (p != null && p.key == key) {
            if (shownKey != key) send(p, fade, 800f)
        } else {
            load(screen, fade)
        }
        for (s in screens) {
            if (s == screen) continue
            if (prepared[s]?.key != keyFor(s)) load(s, false)
        }
    }

    private fun send(p: Prepared, fade: Boolean, durationMs: Float) {
        shownKey = p.key
        writeStatus(describe(p.screen, null))
        val fx = fxFor(p.screen)
        if (p.screen == screen) ambientOnScreen = fx[12] > 0.5f || fx[13] > 0.001f
        val scroll = scrollFor(p.screen)
        val doFade = fade && visible
        if (doFade) fadeUntil = System.currentTimeMillis() + durationMs.toLong() + 150L
        queue(Runnable { renderer.show(p, fx, scroll, doFade, durationMs) })
        requestRender()
        kick()
    }

    private fun load(s: Screen, fade: Boolean) {
        val key = keyFor(s) ?: return
        if (loading[s] == key) return
        loading[s] = key
        val img = imageFor(s)
        val crop = img?.let { cropFor(it, s).crop }
        val mode = scaleMode()
        val blur = blurFor(s)
        val ww = w
        val hh = h
        try {
            io.execute {
                var error: String? = null
                var p: Prepared? = try {
                    if (img != null) ImagePrep.prepare(img, crop, s, ww, hh, mode, blur, key)
                    else ImagePrep.placeholder(s, ww, hh, key)
                } catch (t: Throwable) {
                    Log.e(TAG, "Couldn't prepare wallpaper", t)
                    error = t.javaClass.simpleName + ": " + (t.message ?: "")
                    null
                }
                if (p == null && img != null) {
                    if (error == null) error = "couldn't read the picture file"
                    // show the picture without its crop rather than nothing
                    p = try {
                        ImagePrep.prepare(img, null, s, ww, hh, mode, blur, key)
                    } catch (t: Throwable) {
                        null
                    }
                }
                val err = error
                p?.measure()
                val col = p?.let { colorsOf(it.sharp) }
                main.post {
                    onLoaded(s, key, p, ww, hh, fade, col)
                    if (err != null) writeStatus(describe(s, err))
                }
            }
        } catch (e: Exception) {
            loading.remove(s)
        }
    }

    private fun onLoaded(
        s: Screen, key: String, p: Prepared?, ww: Int, hh: Int, fade: Boolean, col: WallpaperColors? = null,
    ) {
        if (released) return
        if (loading[s] == key) loading.remove(s)
        if (p == null || ww != w || hh != h) return
        if (keyFor(s) != key) return // settings changed while decoding; a newer load is coming
        prepared[s] = p
        if (col != null) {
            colors[s] = col
            updateThemeColors()
        }
        if (s == screen) send(p, fade, 800f)
    }

    /** Palette of a prepared picture (as framed on screen), worked out on a small copy. */
    private fun colorsOf(b: Bitmap): WallpaperColors? {
        if (Build.VERSION.SDK_INT < 27) return null
        return try {
            val k = 160f / maxOf(b.width, b.height)
            val small = if (k < 1f) {
                Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
            } else {
                b
            }
            WallpaperColors.fromBitmap(small)
        } catch (t: Throwable) {
            null
        }
    }

    private fun updateThemeColors() {
        val c = (if (Screen.HOME in screens) colors[Screen.HOME] else colors[Screen.LOCK]) ?: return
        if (c == themeColors) return
        themeColors = c
        onColorsChanged?.invoke()
    }

    private fun describe(s: Screen, error: String?): String {
        val img = imageFor(s)
        val r = img?.let { cropFor(it, s) }
        val c = r?.crop
        val cropText = when {
            img == null -> "no picture in album"
            c == null -> "no framing set (uses Scaling)"
            r.own -> "its own framing" + if (c.inside) "" else ", zoomed out with ${c.fill} fill"
            else -> "following ${r.source?.label}" + if (c.inside) "" else ", zoomed out with ${c.fill} fill"
        }
        val base = "${placement(s).label} · ${w}×$h · $cropText"
        return if (error != null) "$base · ERROR $error" else base
    }

    private fun writeStatus(text: String) {
        if (preview) return
        sp.edit()
            .putString(K.ENGINE_STATUS.name, text)
            .putLong(K.ENGINE_SEEN.name, System.currentTimeMillis())
            .apply()
    }

    private fun kick() {
        if (released || !visible || looping) return
        looping = true
        main.post { Choreographer.getInstance().postFrameCallback(frame) }
    }

    private fun targetFps(): Int {
        var fps = sp.get(K.FPS).coerceIn(10, 120)
        if (sp.get(K.SAVER)) {
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm?.isPowerSaveMode == true) fps = minOf(fps, 15)
        }
        return fps
    }

    companion object {
        private const val TAG = "AmeController"
    }
}
