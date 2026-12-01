package dev.whoop4.bloop.analytics

/**
 * Finds workouts in heart rate. A workout **starts** when heart rate reaches zone 1 ([thresholdBpm] = zone 1's
 * lower bound) and stays there for [holdMs] in a row; it starts at the first of those samples. It **ends** when
 * heart rate stays below zone 1 for [holdMs] in a row; it ends at the first of those samples. Brief bounces
 * across the line shorter than [holdMs] change nothing, in either direction.
 *
 * Gaps in the data: a run (above or below) is broken by a gap longer than [runGapMs]; while in a workout, no data
 * for longer than [stopGapMs] (band off, out of range and nothing stored) ends it at the last sample.
 * Workouts shorter than [minDurationMs] are dropped (a flight of stairs, a short sprint for the bus).
 * A workout still going at the newest sample is reported in [Result.inProgressSinceMs], not as a workout.
 */
object WorkoutDetector {
    const val HOLD_MS = 30_000L
    const val MIN_DURATION_MS = 5 * 60_000L
    const val RUN_GAP_MS = 15_000L
    const val STOP_GAP_MS = 5 * 60_000L

    data class Result(val workouts: List<Pair<Long, Long>>, val inProgressSinceMs: Long?)

    fun detect(
        hr: List<HrPoint>, thresholdBpm: Int, nowMs: Long,
        holdMs: Long = HOLD_MS, minDurationMs: Long = MIN_DURATION_MS,
        runGapMs: Long = RUN_GAP_MS, stopGapMs: Long = STOP_GAP_MS,
    ): Result {
        val out = ArrayList<Pair<Long, Long>>()
        var inWorkout = false
        var start = 0L
        var runStart: Long? = null   // first sample of the current above-zone (outside) or below-zone (inside) run
        var prev: Long? = null

        fun close(end: Long) {
            if (end - start >= minDurationMs) out += start to end
            inWorkout = false; runStart = null
        }

        for (p in hr) {
            if (p.hr <= 0) continue
            val t = p.tsMs
            val gap = prev?.let { t - it } ?: 0L
            if (inWorkout && gap > stopGapMs) close(prev!!)
            if (gap > runGapMs) runStart = null
            val above = p.hr >= thresholdBpm
            if (!inWorkout) {
                if (above) {
                    val rs = runStart ?: t.also { runStart = it }
                    if (t - rs >= holdMs) { inWorkout = true; start = rs; runStart = null }
                } else runStart = null
            } else {
                if (!above) {
                    val rs = runStart ?: t.also { runStart = it }
                    if (t - rs >= holdMs) close(rs)
                } else runStart = null
            }
            prev = t
        }

        var inProgress: Long? = null
        if (inWorkout) {
            val last = prev!!
            // Data stopped long ago: the workout ended (at the start of a below-zone run if one had begun).
            if (nowMs - last > stopGapMs) close(runStart ?: last) else inProgress = start
        }
        return Result(out, inProgress)
    }
}
