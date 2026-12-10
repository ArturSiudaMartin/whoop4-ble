package dev.whoop4.bloop.analytics

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.sqrt

/**
 * Sleep consistency, the way WHOOP describes theirs: how likely you are to be asleep (or awake) at the same
 * minute as 24 hours earlier, over the last [WINDOW_DAYS] days. This is the Sleep Regularity Index
 * (Phillips et al. 2017, Sci Rep 7:3216), which WHOOP's score is based on:
 *
 *  - each day is a 24-hour clock (noon to noon around the night that ended that morning);
 *  - every minute of a day is compared with the same minute of the day before: a match when you were asleep
 *    both times or awake both times;
 *  - P = share of matching minutes over all back-to-back day pairs in the window;
 *  - score = 200·P − 100 (the SRI scale), floored at 0. Same bedtime and wake time every night = 100 %;
 *    asleep and awake at random = 0 %.
 *
 * Only back-to-back days where both nights were recorded are compared, and at least [MIN_PAIRS] such pairs
 * (including the one ending on the scored day) are needed.
 */
object SleepConsistency {
    const val WINDOW_DAYS = 4
    const val MIN_PAIRS = 2
    private const val DAY_MIN = 24 * 60.0

    /** One night: fell asleep and woke up (epoch ms). */
    data class Night(val startMs: Long, val endMs: Long)

    data class Result(
        val score: Double,              // 0..100
        val nights: Int,                // nights recorded in the window
        val pairs: Int,                 // back-to-back day pairs compared
        val matchPct: Double,           // P × 100: minutes asleep/awake at the same time as the day before
        val bedtimeSdMin: Double,       // spread of bedtimes, minutes
        val wakeSdMin: Double,          // spread of wake times, minutes
        val avgBedMin: Double,          // minutes after noon
        val avgWakeMin: Double,         // minutes after noon
        /** The window's nights, oldest first, on the noon-to-noon clock (null = not recorded). */
        val window: List<Pair<LocalDate, Pair<Double, Double>?>>,
    )

    /**
     * Score for the day [day] (the night that ended that morning and the [WINDOW_DAYS] − 1 days before).
     * [nights] maps the wake-up date to that night.
     */
    fun score(nights: Map<LocalDate, Night>, day: LocalDate, zone: ZoneId): Result? {
        if (nights[day] == null) return null
        val window = (WINDOW_DAYS - 1 downTo 0).map { back ->
            val d = day.minusDays(back.toLong())
            d to nights[d]?.takeIf { it.endMs > it.startMs }?.let { onClock(it, d, zone) }
        }
        var mismatch = 0.0; var pairs = 0
        for (i in 1 until window.size) {
            val a = window[i - 1].second ?: continue
            val b = window[i].second ?: continue
            mismatch += symmetricDifference(clip(a), clip(b)); pairs++
        }
        if (pairs < MIN_PAIRS || window.last().second == null || window[window.size - 2].second == null) return null
        val p = 1 - mismatch / (pairs * DAY_MIN)
        val present = window.mapNotNull { it.second }
        return Result(
            score = (200 * p - 100).coerceIn(0.0, 100.0), nights = present.size, pairs = pairs, matchPct = 100 * p,
            bedtimeSdMin = sd(present.map { it.first }), wakeSdMin = sd(present.map { it.second }),
            avgBedMin = present.map { it.first }.average(), avgWakeMin = present.map { it.second }.average(),
            window = window,
        )
    }

    /** Minutes after 12:00 on the day before [wakeDate], for start and end. */
    internal fun onClock(n: Night, wakeDate: LocalDate, zone: ZoneId): Pair<Double, Double> {
        val noon = wakeDate.minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        return (n.startMs - noon) / 60_000.0 to (n.endMs - noon) / 60_000.0
    }

    /** Keeps a night inside its own 24-hour day. */
    private fun clip(w: Pair<Double, Double>) = w.first.coerceIn(0.0, DAY_MIN) to w.second.coerceIn(0.0, DAY_MIN)

    /** Minutes asleep in exactly one of the two windows. */
    private fun symmetricDifference(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val overlap = maxOf(0.0, minOf(a.second, b.second) - maxOf(a.first, b.first))
        return (a.second - a.first) + (b.second - b.first) - 2 * overlap
    }

    private fun sd(v: List<Double>): Double {
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
    }
}
