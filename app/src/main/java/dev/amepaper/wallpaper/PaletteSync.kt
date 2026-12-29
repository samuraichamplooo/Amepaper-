package dev.amepaper.wallpaper

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import dev.amepaper.data.Changer
import dev.amepaper.data.Crop
import dev.amepaper.data.CropMath
import dev.amepaper.data.K
import dev.amepaper.data.Library
import dev.amepaper.data.Placement
import dev.amepaper.data.Prefs
import dev.amepaper.data.Screen
import dev.amepaper.data.get
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Keeps the phone's colours in step with the home screen picture.
 *
 * One UI won't rebuild its Color palette when an app sets the wallpaper (Samsung limits that to its
 * own wallpaper settings and Gallery), and it ignores the colours a live wallpaper reports. The free
 * ColorBlendr app can recolour the system, so whenever the home picture changes, Amepaper works out
 * the picture's main colour and hands it to ColorBlendr (its "Tasker integration" broadcast).
 * Works with the rain on, so static mode isn't needed for this.
 */
object PaletteSync {
    const val COLORBLENDR = "com.drdisagree.colorblendr"
    const val GET_URL = "https://github.com/Mahmud0808/ColorBlendr/releases/latest"
    private const val ACTION = "com.drdisagree.colorblendr.action.APPLY_CONFIG"
    private const val TAG = "AmePalette"

    @Volatile
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    // held here: SharedPreferences only keeps weak references to listeners
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
        when {
            key == K.PALETTE_SYNC.name -> if (sp.get(K.PALETTE_SYNC)) schedule(force = true, delayMs = 300)
            key == null || key in K.IMAGE_KEYS || key == K.REFRESH.name -> schedule()
        }
    }

    /** Start watching for picture changes (safe to call from anywhere, any number of times). */
    fun init(ctx: Context) {
        GarasuLink.init(ctx)
        if (app != null) return
        synchronized(this) {
            if (app != null) return
            val a = ctx.applicationContext
            Prefs.sp(a).registerOnSharedPreferenceChangeListener(listener)
            app = a
        }
        schedule() // catch up on a change made while nothing was watching
    }

    fun installed(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(COLORBLENDR, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun openColorBlendr(ctx: Context): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(COLORBLENDR) ?: return false
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    private var pendingForce = false
    private val run = Runnable {
        val force = pendingForce
        pendingForce = false
        io.execute { send(force) }
    }

    /** Pictures often change in bursts (both screens, a crop being saved): wait for things to settle. */
    private fun schedule(force: Boolean = false, delayMs: Long = 1500L) {
        main.post {
            pendingForce = pendingForce || force
            main.removeCallbacks(run)
            main.postDelayed(run, delayMs)
        }
    }

    /** "Match now": send the current picture's colour even if it was sent before. */
    fun matchNow(ctx: Context, done: (Int?) -> Unit) {
        init(ctx)
        io.execute {
            val seed = send(force = true)
            main.post { done(seed) }
        }
    }

    /** Works out the home picture's colour and sends it. Returns the colour, or null if nothing was sent. */
    private fun send(force: Boolean): Int? {
        val a = app ?: return null
        return try {
            val sp = Prefs.sp(a)
            if (!sp.get(K.PALETTE_SYNC) || !installed(a)) return null
            Library.init(a)
            val img = Changer.current(sp, Screen.HOME) ?: return null
            val (w, h) = displaySize(a)
            val crop = CropMath.resolve(img, Placement.forSize(Screen.HOME, w, h), w.toFloat() / max(1, h)).crop
            val sig = "${img.id}|${img.file}|$crop"
            if (!force && sig == sp.get(K.PALETTE_SIG)) return null
            val seed = seedOf(Library.file(img).absolutePath, crop) ?: return null
            val intent = Intent(ACTION)
                .setPackage(COLORBLENDR)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("seedColor", Seed.hex(seed))
            a.sendBroadcast(intent)
            sp.edit().putString(K.PALETTE_SIG.name, sig).putInt(K.PALETTE_SEED.name, seed).apply()
            seed
        } catch (t: Throwable) {
            Log.e(TAG, "Couldn't send the palette colour", t)
            null
        }
    }

    /** The main colour of the part of the picture that's on screen. */
    private fun seedOf(path: String, crop: Crop?): Int? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
        val full = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        var part: Bitmap = full
        if (crop != null) {
            val l = (crop.l.coerceIn(0f, 1f) * full.width).toInt()
            val t = (crop.t.coerceIn(0f, 1f) * full.height).toInt()
            val r = (crop.r.coerceIn(0f, 1f) * full.width).toInt()
            val b = (crop.b.coerceIn(0f, 1f) * full.height).toInt()
            if (r - l >= 8 && b - t >= 8) part = Bitmap.createBitmap(full, l, t, r - l, b - t)
        }
        val k = 96f / max(part.width, part.height)
        val small = if (k < 1f) {
            Bitmap.createScaledBitmap(part, max(1, (part.width * k).toInt()), max(1, (part.height * k).toInt()), true)
        } else {
            part
        }
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        if (small !== part) small.recycle()
        if (part !== full) part.recycle()
        full.recycle()
        return Seed.pick(px)
    }

    /** The screen in use (cover or main) in its natural orientation, like static mode uses. */
    private fun displaySize(ctx: Context): Pair<Int, Int> {
        val d = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val p = Point()
        @Suppress("DEPRECATION")
        d?.getRealSize(p)
        var w = p.x
        var h = p.y
        if (w <= 0 || h <= 0) {
            val m = ctx.resources.displayMetrics
            w = m.widthPixels
            h = m.heightPixels
        }
        val rot = d?.rotation ?: Surface.ROTATION_0
        return if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270) Pair(h, w) else Pair(w, h)
    }
}
