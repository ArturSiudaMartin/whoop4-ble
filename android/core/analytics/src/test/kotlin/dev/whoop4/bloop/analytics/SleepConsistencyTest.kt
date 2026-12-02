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
        // 23–07 vs 00–08: overlap 7 h, union 9 h
        val n = mapOf(
            day to night(day, 23, 0, 7, 0),
            day.minusDays(1) to night(day.minusDays(1), 0, 0, 8, 0),
            day.minusDays(2) to night(day.minusDays(2), 23, 0, 7, 0),
        )
        // pairs: (A,B)=7/9, (A,C)=1, (B,C)=7/9
        assertEquals(100 * (7.0 / 9 + 1 + 7.0 / 9) / 3, SleepConsistency.score(n, day, zone)!!.score, 1e-9)
    }

    @Test fun crossesMidnightCorrectly() {
        // 01:30 bedtime vs 23:30 bedtime: both on the same clock, 2 h apart
        val n = mapOf(
            day to night(day, 1, 30, 9, 30),
            day.minusDays(1) to night(day.minusDays(1), 23, 30, 7, 30),
            day.minusDays(2) to night(day.minusDays(2), 23, 30, 7, 30),
        )
        val r = SleepConsistency.score(n, day, zone)!!
        // (A,B)=(A,C)=6/10, (B,C)=1
        assertEquals(100 * (0.6 + 0.6 + 1) / 3, r.score, 1e-9)
    }

    @Test fun needsThreeNightsAndTonight() {
        val two = mapOf(day to night(day, 23, 0, 7, 0), day.minusDays(1) to night(day.minusDays(1), 23, 0, 7, 0))
        assertNull(SleepConsistency.score(two, day, zone))
        val noTonight = (1..3).associate { day.minusDays(it.toLong()) to night(day.minusDays(it.toLong()), 23, 0, 7, 0) }
        assertNull(SleepConsistency.score(noTonight, day, zone))
    }
}
