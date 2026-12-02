package dev.whoop4.bloop.analytics

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.sqrt

/**
 * Sleep consistency: how alike the clock times of your sleep were over the last [WINDOW_DAYS] nights
 * (WHOOP-style, 0–100 %). Each night is placed on a shared clock (minutes after noon of the evening before
 * waking); every pair of nights scores overlap ÷ union of their sleep windows, and the score is the mean of
 * all pairs. Same bedtime and wake time every night = 100 %; nights that don't overlap at all = 0 %.
 * Needs at least [MIN_NIGHTS] nights in the window.
 */
object SleepConsistency {
    const val WINDOW_DAYS = 4
    const val MIN_NIGHTS = 3

    /** One night: fell asleep and woke up (epoch ms). */
    data class Night(val startMs: Long, val endMs: Long)

    data class Result(
        val score: Double,              // 0..100
        val nights: Int,
        val bedtimeSdMin: Double,       // spread of bedtimes, minutes
        val wakeSdMin: Double,          // spread of wake times, minutes
        val avgBedMin: Double,          // minutes after noon
        val avgWakeMin: Double,         // minutes after noon
    )

    /**
     * Score for the night that ended on [day], using the nights ending on [day] and the [WINDOW_DAYS] − 1 days
     * before it. [nights] maps the wake-up date to that night.
     */
    fun score(nights: Map<LocalDate, Night>, day: LocalDate, zone: ZoneId): Result? {
        val window = (0 until WINDOW_DAYS).mapNotNull { back ->
            val d = day.minusDays(back.toLong())
            nights[d]?.takeIf { it.endMs > it.startMs }?.let { onClock(it, d, zone) }
        }
        if (window.size < MIN_NIGHTS || nights[day] == null) return null
        var sum = 0.0; var n = 0
        for (i in window.indices) for (j in i + 1 until window.size) {
            val (s1, e1) = window[i]; val (s2, e2) = window[j]
            val overlap = maxOf(0.0, minOf(e1, e2) - maxOf(s1, s2))
            val union = (e1 - s1) + (e2 - s2) - overlap
            if (union > 0) { sum += overlap / union; n++ }
        }
        if (n == 0) return null
        return Result(
            score = 100 * sum / n, nights = window.size,
            bedtimeSdMin = sd(window.map { it.first }), wakeSdMin = sd(window.map { it.second }),
            avgBedMin = window.map { it.first }.average(), avgWakeMin = window.map { it.second }.average(),
        )
    }

    /** Minutes after 12:00 on the day before [wakeDate], for start and end. */
    internal fun onClock(n: Night, wakeDate: LocalDate, zone: ZoneId): Pair<Double, Double> {
        val noon = wakeDate.minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        return (n.startMs - noon) / 60_000.0 to (n.endMs - noon) / 60_000.0
    }

    private fun sd(v: List<Double>): Double {
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
    }
}
