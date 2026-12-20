package dev.amepaper.data

import android.content.Context
import android.content.SharedPreferences
import kotlin.random.Random

/**
 * The interval changer. Which image each screen shows is stored in prefs; the live wallpaper
 * calls [tick] whenever it becomes visible (and every 30 s while visible), so a change that
 * was due while the screen was off happens the moment you look at it.
 */
object Changer {

    fun effectiveScreen(sp: SharedPreferences, s: Screen): Screen =
        if (s == Screen.LOCK && sp.get(K.MIRROR)) Screen.HOME else s

    fun albumFor(sp: SharedPreferences, s: Screen): Album? {
        val id = sp.get(if (s == Screen.HOME) K.HOME_ALBUM else K.LOCK_ALBUM)
        val all = Library.albums.value
        return all.firstOrNull { it.id == id } ?: all.firstOrNull()
    }

    fun imageKey(s: Screen): StrKey = if (s == Screen.HOME) K.HOME_IMAGE else K.LOCK_IMAGE
    private fun nextKey(s: Screen): LongKey = if (s == Screen.HOME) K.HOME_NEXT else K.LOCK_NEXT
    private fun rotates(sp: SharedPreferences, s: Screen): Boolean =
        sp.get(if (s == Screen.HOME) K.ROTATE_HOME else K.ROTATE_LOCK)

    /** The image shown on [s] right now (null if its album is empty). */
    fun current(sp: SharedPreferences, s: Screen): WallImage? {
        val e = effectiveScreen(sp, s)
        val album = albumFor(sp, e) ?: return null
        if (album.images.isEmpty()) return null
        val id = sp.get(imageKey(e))
        return album.images.firstOrNull { it.id == id } ?: album.images.first()
    }

    fun intervalMs(sp: SharedPreferences, s: Screen): Long {
        val minutes = if (sp.get(K.INDIVIDUAL)) {
            sp.get(if (s == Screen.HOME) K.INTERVAL_HOME else K.INTERVAL_LOCK)
        } else {
            sp.get(K.INTERVAL)
        }
        return maxOf(1, minutes) * 60_000L
    }

    /** The set time of day [s] changes at (minutes after midnight), or null for "one interval from now". */
    fun atMinute(sp: SharedPreferences, s: Screen): Int? {
        val ind = sp.get(K.INDIVIDUAL)
        val on = sp.get(if (!ind) K.AT_TIME else if (s == Screen.HOME) K.AT_TIME_HOME else K.AT_TIME_LOCK)
        if (!on) return null
        return sp.get(if (!ind) K.AT_MINUTE else if (s == Screen.HOME) K.AT_MINUTE_HOME else K.AT_MINUTE_LOCK)
    }

    /** When [s] should change next, after [now] ([from]: the change that just came due). */
    fun nextChange(sp: SharedPreferences, s: Screen, now: Long, from: Long? = null): Long =
        Schedule.next(now, intervalMs(sp, s), atMinute(sp, s), from)

    /** The planned time of [s]'s next change (0 if none yet). */
    fun plannedNext(sp: SharedPreferences, s: Screen): Long = sp.get(nextKey(s))

    /** The soonest planned change of the screens that rotate (0 if none, or changing is paused). */
    fun soonest(sp: SharedPreferences): Long {
        if (!sp.get(K.CHANGING)) return 0L
        return rotating(sp).map { plannedNext(sp, it) }.filter { it > 0L }.minOrNull() ?: 0L
    }

    private fun seenKey(s: Screen): StrKey = if (s == Screen.HOME) K.HOME_SEEN else K.LOCK_SEEN

    /**
     * Moves [s] to its next picture and returns its id. Never the picture already on screen.
     * Shuffle works like a shuffled deck: every picture comes up once before any repeats.
     * [avoid] is the other screen's picture, skipped when there's another choice.
     */
    private fun advance(sp: SharedPreferences, s: Screen, e: SharedPreferences.Editor, avoid: String? = null): String? {
        val album = albumFor(sp, s) ?: return null
        val imgs = album.images
        if (imgs.isEmpty()) return null
        // what's really on screen (a missing id falls back to the first picture, like current() does)
        val cur = (imgs.firstOrNull { it.id == sp.get(imageKey(s)) } ?: imgs.first()).id
        if (imgs.size == 1) {
            e.putString(imageKey(s).name, cur)
            return cur
        }
        val ids = imgs.map { it.id }
        val next = if (sp.get(K.SHUFFLE)) {
            var seen = sp.get(seenKey(s)).split(',').filter { it in ids }.toMutableSet()
            var left = ids.filter { it != cur && it !in seen }
            if (left.isEmpty()) {
                // everything's been shown: start a new round (still not the current one)
                seen = mutableSetOf()
                left = ids.filter { it != cur }
            }
            val choice = left.filter { it != avoid }.ifEmpty { left }
            val pick = choice[Random.nextInt(choice.size)]
            seen += cur
            seen += pick
            e.putString(seenKey(s).name, seen.joinToString(","))
            pick
        } else {
            val idx = ids.indexOf(cur)
            var n = (idx + 1).mod(ids.size)
            if (ids[n] == avoid && ids.size > 2) n = (n + 1).mod(ids.size)
            ids[n]
        }
        e.putString(imageKey(s).name, next)
        return next
    }

    /** The picture the other screen shows (or is about to), to keep home and lock different. */
    private fun other(sp: SharedPreferences, s: Screen, picked: Map<Screen, String>): String? {
        val o = if (s == Screen.HOME) Screen.LOCK else Screen.HOME
        if (sp.get(K.MIRROR) || albumFor(sp, o)?.id != albumFor(sp, s)?.id) return null
        return picked[o] ?: current(sp, o)?.id
    }

    /** Screens the changer is allowed to rotate. */
    fun rotating(sp: SharedPreferences): List<Screen> {
        val mirror = sp.get(K.MIRROR)
        return Screen.entries.filter { s -> rotates(sp, s) && !(mirror && s == Screen.LOCK) }
    }

    /** "Change wallpaper now". */
    fun changeNow(ctx: Context) {
        val sp = Prefs.sp(ctx)
        val now = System.currentTimeMillis()
        val e = sp.edit()
        val targets = rotating(sp).ifEmpty { listOf(Screen.HOME) }
        val picked = HashMap<Screen, String>()
        for (s in targets) {
            advance(sp, s, e, other(sp, s, picked))?.let { picked[s] = it }
            e.putLong(nextKey(s).name, nextChange(sp, s, now))
        }
        e.apply()
    }

    /** Show a specific image on a screen right away. */
    fun show(ctx: Context, s: Screen, albumId: String, imageId: String) {
        val sp = Prefs.sp(ctx)
        val e = sp.edit()
        e.putString(if (s == Screen.HOME) K.HOME_ALBUM.name else K.LOCK_ALBUM.name, albumId)
        e.putString(imageKey(s).name, imageId)
        e.putLong(nextKey(s).name, nextChange(sp, s, System.currentTimeMillis()))
        e.apply()
    }

    /** Restart the countdown (after the interval or the on/off switch changes). */
    fun resetSchedule(ctx: Context) {
        val sp = Prefs.sp(ctx)
        val now = System.currentTimeMillis()
        val e = sp.edit()
        for (s in Screen.entries) e.putLong(nextKey(s).name, nextChange(sp, s, now))
        e.apply()
    }

    /** Advances screens whose time is up. Returns true if anything changed. */
    fun tick(ctx: Context, now: Long): Boolean {
        val sp = Prefs.sp(ctx)
        if (!sp.get(K.CHANGING)) return false
        var changed = false
        var touched = false
        val e = sp.edit()
        val picked = HashMap<Screen, String>()
        for (s in rotating(sp)) {
            val next = sp.get(nextKey(s))
            if (next <= 0L) {
                e.putLong(nextKey(s).name, nextChange(sp, s, now))
                touched = true
                continue
            }
            if (now >= next) {
                advance(sp, s, e, other(sp, s, picked))?.let { picked[s] = it }
                e.putLong(nextKey(s).name, nextChange(sp, s, now, from = next))
                changed = true
                touched = true
            }
        }
        if (touched) e.apply()
        return changed
    }

    fun formatMinutes(total: Int): String {
        val d = total / 1440
        val h = (total % 1440) / 60
        val m = total % 60
        val parts = mutableListOf<String>()
        if (d > 0) parts += "$d day" + if (d == 1) "" else "s"
        if (h > 0) parts += "$h hour" + if (h == 1) "" else "s"
        if (m > 0) parts += "$m min" + if (m == 1) "" else "s"
        return if (parts.isEmpty()) "1 min" else parts.joinToString(" ")
    }
}
