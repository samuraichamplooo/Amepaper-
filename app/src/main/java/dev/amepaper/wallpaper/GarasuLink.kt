package dev.amepaper.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import dev.amepaper.data.K
import dev.amepaper.data.Library
import dev.amepaper.data.Prefs
import dev.amepaper.data.Screen
import java.io.File
import java.util.concurrent.Executors

/**
 * Hands the lock screen picture to Garasu, the glass clock widget. Other apps can't see a live wallpaper,
 * so whenever the lock picture (or its framing or effects) changes, the finished picture is saved and
 * Garasu alone is given leave to read it. Does nothing when Garasu isn't installed.
 */
object GarasuLink {
    private const val GARASU = "dev.garasu"
    private const val PICTURE = "dev.garasu.action.PICTURE"
    private const val TAG = "AmeGarasu"

    @Volatile
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var last = ""

    // held here: SharedPreferences only keeps weak references to listeners
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in K.IMAGE_KEYS || key in K.LIGHT_FX_KEYS || key in K.LOOK_KEYS || key == K.REFRESH.name) schedule()
    }
    private val run = Runnable { io.execute { send(false) } }

    fun init(ctx: Context) {
        if (app != null) return
        synchronized(this) {
            if (app != null) return
            val a = ctx.applicationContext
            Prefs.sp(a).registerOnSharedPreferenceChangeListener(listener)
            app = a
        }
        schedule()
    }

    /** Changes often come in pairs (both screens at once): wait a blink, but no longer, so the glass keeps up. */
    private fun schedule() {
        main.removeCallbacks(run)
        main.postDelayed(run, 120L)
    }

    private fun installed(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(GARASU, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Garasu asked for the picture (it was just set up, or the phone was folded or unfolded). */
    fun answer(ctx: Context, done: () -> Unit) {
        init(ctx)
        io.execute {
            send(true)
            done()
        }
    }

    private fun send(force: Boolean) {
        val a = app ?: return
        try {
            if (!installed(a)) return
            Library.init(a)
            val sp = Prefs.sp(a)
            val (w, h) = StaticWall.displaySize(a)
            val sig = StaticWall.signature(sp, Screen.LOCK, w, h)
            if (!force && sig == last) return
            val pic = StaticWall.render(sp, Screen.LOCK, w, h)
            val dir = File(a.cacheDir, "garasu").apply { mkdirs() }
            val file = File(dir, "lock-${System.currentTimeMillis()}.jpg")
            file.outputStream().use { pic.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            pic.recycle()
            // keep the one before too, in case it's still being read
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
            val uri = FileProvider.getUriForFile(a, "dev.amepaper.share", file)
            a.grantUriPermission(GARASU, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.sendBroadcast(
                Intent(PICTURE).setPackage(GARASU).putExtra("picture", uri.toString())
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND),
            )
            last = sig
        } catch (t: Throwable) {
            Log.e(TAG, "Couldn't hand over the lock picture", t)
        }
    }
}

/** "Send me the lock picture": the answer only ever goes to Garasu. */
class GarasuAskReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != "dev.amepaper.action.SEND_LOCK_PICTURE") return
        val hold = goAsync()
        GarasuLink.answer(ctx) { hold.finish() }
    }
}
