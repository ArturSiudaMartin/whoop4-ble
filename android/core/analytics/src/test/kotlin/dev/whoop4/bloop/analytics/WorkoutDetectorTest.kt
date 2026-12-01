package dev.whoop4.bloop.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutDetectorTest {
    private val t0 = 1_780_000_000_000L
    private val thr = 125

    /** One sample per second; each segment is (seconds, bpm). */
    private fun series(vararg segs: Pair<Int, Int>): List<HrPoint> {
        val out = ArrayList<HrPoint>()
        var t = t0
        for ((secs, bpm) in segs) repeat(secs) { out += HrPoint(t, bpm); t += 1000 }
        return out
    }
    private fun at(sec: Int) = t0 + sec * 1000L
    private val later = t0 + 24 * 3_600_000L

    @Test fun startsAndEndsAtTheFirstSampleOfEachHeldRun() {
        val r = WorkoutDetector.detect(series(600 to 80, 1200 to 145, 600 to 90), thr, later)
        assertEquals(listOf(at(600) to at(1800)), r.workouts)
        assertNull(r.inProgressSinceMs)
    }

    @Test fun shortBouncesDoNotStartOrEnd() {
        // 20 s spikes into zone 1 don't start anything; 20 s dips inside a workout don't end it.
        val r = WorkoutDetector.detect(series(300 to 80, 20 to 140, 300 to 80, 600 to 150, 20 to 100, 600 to 150, 300 to 80), thr, later)
        assertEquals(listOf(at(620) to at(1840)), r.workouts)
    }

    @Test fun exactlyThirtySecondsCounts() {
        val r = WorkoutDetector.detect(series(100 to 80, 31 to 130, 0 to 0), thr, later, minDurationMs = 0)
        assertEquals(1, r.workouts.size)
        assertEquals(at(100), r.workouts[0].first)
    }

    @Test fun tooShortWorkoutsAreDropped() {
        assertEquals(emptyList<Pair<Long, Long>>(), WorkoutDetector.detect(series(100 to 80, 120 to 140, 100 to 80), thr, later).workouts)
    }

    @Test fun fifteenMinutesIsTheMinimum() {
        assertEquals(emptyList<Pair<Long, Long>>(), WorkoutDetector.detect(series(100 to 80, 14 * 60 to 140, 100 to 80), thr, later).workouts)
        assertEquals(1, WorkoutDetector.detect(series(100 to 80, 15 * 60 to 140, 100 to 80), thr, later).workouts.size)
    }

    @Test fun stillGoingIsReportedAsInProgress() {
        val s = series(100 to 80, 1200 to 150)
        val r = WorkoutDetector.detect(s, thr, s.last().tsMs + 10_000)
        assertEquals(emptyList<Pair<Long, Long>>(), r.workouts)
        assertEquals(at(100), r.inProgressSinceMs)
    }

    @Test fun dataStoppingEndsTheWorkoutAtTheLastSample() {
        val s = series(100 to 80, 1200 to 150)
        val r = WorkoutDetector.detect(s, thr, s.last().tsMs + 3_600_000)
        assertEquals(listOf(at(100) to s.last().tsMs), r.workouts)
    }

    @Test fun aLongGapInsideAWorkoutSplitsIt() {
        val a = series(100 to 80, 1000 to 150)
        val b = series(1000 to 150, 100 to 80).map { it.copy(tsMs = it.tsMs + 3_600_000) }
        val r = WorkoutDetector.detect(a + b, thr, later)
        assertEquals(2, r.workouts.size)
        assertEquals(a.last().tsMs, r.workouts[0].second)
    }
}
