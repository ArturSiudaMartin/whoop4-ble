package dev.whoop4.bloop.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class SleepConsistencyTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 11, 30)

    /** Night ending on [wake]: asleep at bed (hh:mm the evening before, or after midnight if < 12:00) to up (hh:mm). */
    private fun night(wake: LocalDate, bedH: Int, bedM: Int, upH: Int, upM: Int): SleepConsistency.Night {
        val bedDate = if (bedH >= 12) wake.minusDays(1) else wake
        val s = bedDate.atTime(bedH, bedM).atZone(zone).toInstant().toEpochMilli()
        val e = wake.atTime(upH, upM).atZone(zone).toInstant().toEpochMilli()
        return SleepConsistency.Night(s, e)
    }

    @Test fun identicalNightsAre100() {
        val n = (0 until 4).associate { day.minusDays(it.toLong()) to night(day.minusDays(it.toLong()), 23, 0, 7, 0) }
        val r = SleepConsistency.score(n, day, zone)!!
        assertEquals(100.0, r.score, 1e-9)
        assertEquals(0.0, r.bedtimeSdMin, 1e-9)
        assertEquals(4, r.nights)
    }

    @Test fun oneHourShiftLowersScore() {
        // 23–07, then 00–08, then 23–07: each back-to-back pair differs by 2 h (1 h at each end) of 24 h
        val n = mapOf(
            day to night(day, 23, 0, 7, 0),
            day.minusDays(1) to night(day.minusDays(1), 0, 0, 8, 0),
            day.minusDays(2) to night(day.minusDays(2), 23, 0, 7, 0),
        )
        val r = SleepConsistency.score(n, day, zone)!!
        val p = 1 - 240.0 / (2 * 1440)
        assertEquals(100 * p, r.matchPct, 1e-9)
        assertEquals(200 * p - 100, r.score, 1e-9)
        assertEquals(2, r.pairs)
    }

    @Test fun crossesMidnightCorrectly() {
        // 01:30 bedtime vs 23:30 bedtime: both on the same clock, 2 h apart at each end
        val n = mapOf(
            day to night(day, 1, 30, 9, 30),
            day.minusDays(1) to night(day.minusDays(1), 23, 30, 7, 30),
            day.minusDays(2) to night(day.minusDays(2), 23, 30, 7, 30),
        )
        val r = SleepConsistency.score(n, day, zone)!!
        assertEquals(200 * (1 - 240.0 / 2880) - 100, r.score, 1e-9)
    }

    @Test fun veryIrregularFloorsAtZero() {
        // day sleeper vs night sleeper alternating: never asleep at the same time
        val n = mapOf(
            day to night(day, 22, 0, 10, 0),
            day.minusDays(1) to SleepConsistency.Night(
                day.minusDays(2).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
                day.minusDays(2).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()),
            day.minusDays(2) to night(day.minusDays(2), 22, 0, 10, 0),
        )
        assertEquals(0.0, SleepConsistency.score(n, day, zone)!!.score, 1e-9)
    }

    @Test fun needsTwoBackToBackPairsIncludingTonight() {
        val two = mapOf(day to night(day, 23, 0, 7, 0), day.minusDays(1) to night(day.minusDays(1), 23, 0, 7, 0))
        assertNull(SleepConsistency.score(two, day, zone))
        val noTonight = (1..3).associate { day.minusDays(it.toLong()) to night(day.minusDays(it.toLong()), 23, 0, 7, 0) }
        assertNull(SleepConsistency.score(noTonight, day, zone))
        val gap = listOf(0L, 1L, 3L).associate { day.minusDays(it) to night(day.minusDays(it), 23, 0, 7, 0) }
        assertNull(SleepConsistency.score(gap, day, zone))
    }
}
