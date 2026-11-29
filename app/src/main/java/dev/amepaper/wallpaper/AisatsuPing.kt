package dev.amepaper.wallpaper

import android.content.Context
import android.content.Intent

/**
 * Tells the Aisatsu widget (when it's installed) that the home-screen picture just changed, so its Follow my
 * wallpaper colors switch at once — the widget does no timed checks of its own. Does nothing when Aisatsu
 * isn't installed. Aisatsu is listed under <queries> in the manifest, so Android lets this reach it.
 */
object AisatsuPing {
    private const val PACKAGE = "com.aisatsu.widget"
    private const val ACTION = "com.aisatsu.widget.WALLPAPER_CHANGED"

    fun send(context: Context) {
        try {
            context.sendBroadcast(Intent(ACTION).setPackage(PACKAGE))
        } catch (_: Throwable) {
        }
    }
}
