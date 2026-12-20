package dev.amepaper.data

import java.util.Calendar
import java.util.TimeZone

/** When the wallpaper changes next. Plain time maths, no Android, so it can be tested anywhere. */
object Schedule {
    const val DAY = 86_400_000L

    /**
     * The first change after [now], [iv] milliseconds apart.
     *
     * Without a set time ([atMinute] null): one interval from now.
     * With one (minutes after midnight, local time): on that clock time and every interval from it,
     * e.g. every day at 7:00, or every 6 hours from 7:00 (1:00, 7:00, 13:00, 19:00).
     * Whole-day intervals step on the calendar, so 7:00 stays 7:00 when daylight saving starts or ends.
     * [from] is the change that just came due, so "every 2 days" keeps its rhythm.
     */
    fun next(now: Long, iv: Long, atMinute: Int?, from: Long? = null, tz: TimeZone = TimeZone.getDefault()): Long {
        val step = iv.coerceAtLeast(60_000L)
        if (atMinute == null) return now + step
        val cal = Calendar.getInstance(tz)
        cal.timeInMillis = from ?: now
        cal.set(Calendar.HOUR_OF_DAY, (atMinute / 60).coerceIn(0, 23))
        cal.set(Calendar.MINUTE, (atMinute % 60).coerceIn(0, 59))
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (step % DAY == 0L) {
            val days = (step / DAY).toInt()
            while (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, days)
            return cal.timeInMillis
        }
        val anchor = cal.timeInMillis
        return anchor + (Math.floorDiv(now - anchor, step) + 1) * step
    }
}
