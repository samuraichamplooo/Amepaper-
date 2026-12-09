package dev.amepaper.render

import android.app.WallpaperColors
import android.content.Context
import kotlin.math.abs
import android.view.Surface
import android.hardware.SensorManager
import android.hardware.SensorEventListener
import android.hardware.SensorEvent
import android.hardware.Sensor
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
                renderer.tiltMoving ||
                System.currentTimeMillis() < fadeUntil
            if (frameTimeNanos - fpsCheckedAt > 2_000_000_000L) {
                fpsCached = targetFps()
                fpsCheckedAt = frameTimeNanos
            }
            // particles get your full frame rate so they glide; a slow drift alone is fine at 30
            val fps = if (renderer.params.animated || renderer.fading || particlesOnScreen) fpsCached else minOf(fpsCached, 30)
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
            updateDayTint()
            main.postDelayed(this, 30_000L)
        }
    }

    init {
        Library.init(app)
        dev.amepaper.wallpaper.PaletteSync.init(app)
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
        updateTilt()
        if (v) updateDayTint()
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
        runCatching { sensors?.unregisterListener(tiltListener) }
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
            0f, look.grain, 0f, if (look.dayTint) 1f else 0f,
            if (look.petals == "sakura") look.petalAmt else 0f, 0f, look.fireflies, look.parallax,
            look.mist, if (look.stars) 1f else 0f, look.dust, look.breath,
            look.depthTop, look.depthBottom, look.depthReach, look.depthSmooth,
        )
    }

    private fun moving(fx: FloatArray): Boolean =
        fx[12] > 0.5f || particles(fx) || fx[24] > 0.001f || fx[27] > 0.001f

    /** Specks, petals, fireflies, shooting stars, dust: these move visibly, so they get the full frame rate. */
    private fun particles(fx: FloatArray): Boolean =
        fx[13] > 0.001f || fx[20] > 0.001f || fx[22] > 0.001f || fx[25] > 0.5f || fx[26] > 0.001f

    @Volatile
    private var particlesOnScreen = false

    // ---------------------------------------------------------------- tilt parallax

    private val sensors = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var tiltWanted = false
    private var tiltOn = false
    private val base = FloatArray(3)
    private var baseSet = false
    private var lastKickX = 0f
    private var lastKickY = 0f

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = e.values[0]
            val gy = e.values[1]
            val gz = e.values[2]
            val n = kotlin.math.sqrt(gx * gx + gy * gy + gz * gz)
            if (n < 1f) return
            val x = gx / n
            val y = gy / n
            val z = gz / n
            // the way the phone is held slowly becomes "straight", so only movements shift the picture
            if (!baseSet) {
                base[0] = x; base[1] = y; base[2] = z
                baseSet = true
            }
            base[0] += (x - base[0]) * 0.012f
            base[1] += (y - base[1]) * 0.012f
            base[2] += (z - base[2]) * 0.012f
            var dx = (x - base[0]) * 4f
            var dy = (y - base[1]) * 4f
            // match the screen's rotation
            when (displayRotation()) {
                Surface.ROTATION_90 -> { val t = dx; dx = -dy; dy = t }
                Surface.ROTATION_180 -> { dx = -dx; dy = -dy }
                Surface.ROTATION_270 -> { val t = dx; dx = dy; dy = -t }
            }
            val tx = (-dx).coerceIn(-1f, 1f)
            val ty = dy.coerceIn(-1f, 1f)
            renderer.tiltX = tx
            renderer.tiltY = ty
            if (abs(tx - lastKickX) > 0.01f || abs(ty - lastKickY) > 0.01f) {
                lastKickX = tx
                lastKickY = ty
                kick()
            }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun displayRotation(): Int = try {
        (app.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    } catch (_: Throwable) {
        Surface.ROTATION_0
    }

    /** The gravity sensor runs only while the wallpaper is visible and a picture uses tilt. */
    private fun updateTilt(wanted: Boolean = tiltWanted) {
        tiltWanted = wanted
        val on = wanted && visible && !released
        if (on == tiltOn) return
        val sm = sensors ?: return
        if (on) {
            val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            baseSet = false
            sm.registerListener(tiltListener, s, SensorManager.SENSOR_DELAY_GAME, main)
        } else {
            sm.unregisterListener(tiltListener)
            renderer.tiltX = 0f
            renderer.tiltY = 0f
        }
        tiltOn = on
    }

    // ---------------------------------------------------------------- time of day

    /** Warm around sunset, cool and dim at night; from the sun's height where you are (or the clock). */
    private fun updateDayTint() {
        val elev = sunElevation()
        fun lerp(a: FloatArray, b: FloatArray, t: Float) = FloatArray(4) { a[it] + (b[it] - a[it]) * t.coerceIn(0f, 1f) }
        val day = floatArrayOf(1f, 1f, 1f, 1f)
        val golden = floatArrayOf(1.08f, 0.95f, 0.8f, 1.05f)
        val blue = floatArrayOf(0.8f, 0.8f, 0.95f, 0.85f)
        val night = floatArrayOf(0.62f, 0.66f, 0.82f, 0.72f)
        val t = when {
            elev >= 12f -> day
            elev >= 2f -> lerp(golden, day, (elev - 2f) / 10f)
            elev >= 0f -> golden
            elev >= -6f -> lerp(golden, blue, -elev / 6f)
            else -> lerp(blue, night, (-elev - 6f) / 6f)
        }
        val old = renderer.day
        if ((0..3).any { abs(old[it] - t[it]) > 0.002f }) {
            renderer.day = t
            requestRender()
        }
    }

    private fun sunElevation(): Float {
        val lat = sp.get(K.WX_LAT)
        val lon = sp.get(K.WX_LON)
        val cal = java.util.Calendar.getInstance()
        if (lat.isNaN() || lon.isNaN()) {
            // no location: follow the clock (sunrise around 6, sunset around 18)
            val h = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60f
            return 50f * kotlin.math.sin(((h - 6f) / 24f) * 2f * Math.PI.toFloat())
        }
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        val n = utc.get(java.util.Calendar.DAY_OF_YEAR)
        val hours = utc.get(java.util.Calendar.HOUR_OF_DAY) + utc.get(java.util.Calendar.MINUTE) / 60.0
        val decl = Math.toRadians(23.44 * kotlin.math.sin(2 * Math.PI * (284 + n) / 365.0))
        val ha = Math.toRadians(15.0 * (hours + lon / 15.0 - 12.0))
        val la = Math.toRadians(lat.toDouble())
        val sinE = kotlin.math.sin(la) * kotlin.math.sin(decl) + kotlin.math.cos(la) * kotlin.math.cos(decl) * kotlin.math.cos(ha)
        return Math.toDegrees(kotlin.math.asin(sinE.coerceIn(-1.0, 1.0))).toFloat()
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
        ambientOnScreen = moving(cur)
        particlesOnScreen = particles(cur)
        updateTilt(home[23] > 0.001f || lock[23] > 0.001f)
        requestRender()
        kick()   // something moving may have just been turned on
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
        if (p.screen == screen) {
            ambientOnScreen = moving(fx)
            particlesOnScreen = particles(fx)
        }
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
