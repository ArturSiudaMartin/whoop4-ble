package dev.whoop4.bloop.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class SleepDebtTest {
    private val h = 3_600_000L
    private val day = LocalDate.of(2026, 12, 5)
    private val need = 8 * h

    @Test fun shortNightsAddUp() {
        val a = mapOf(day.minusDays(1) to 7 * h, day to 6 * h)
        val r = SleepDebt.compute(a, day, need)
        assertEquals(3 * h, r.debtMs)
        assertEquals(11 * h, r.nextNeedMs)
        assertEquals(2 * h, r.entries.last().changeMs)
        assertEquals(h, r.entries[r.entries.size - 2].changeMs)
    }

    @Test fun longNightPaysBackButNotBelowZero() {
        val a = mapOf(day.minusDays(2) to 6 * h, day.minusDays(1) to 9 * h, day to 10 * h)
        val r = SleepDebt.compute(a, day, need)
        val e = r.entries.takeLast(3)
        assertEquals(2 * h, e[0].changeMs)
        assertEquals(-h, e[1].changeMs)
        assertEquals(-h, e[2].changeMs)   // only 1 h left to pay back, not 2
        assertEquals(0L, r.debtMs)
    }

    @Test fun missingNightsChangeNothing() {
        val a = mapOf(day.minusDays(2) to 6 * h, day to 8 * h)
        val r = SleepDebt.compute(a, day, need)
        assertNull(r.entries[r.entries.size - 2].asleepMs)
        assertEquals(0L, r.entries[r.entries.size - 2].changeMs)
        assertEquals(2 * h, r.debtMs)
    }

    @Test fun onlyTheWindowCounts() {
        val a = mapOf(day.minusDays(SleepDebt.WINDOW_NIGHTS.toLong()) to 0L + h, day to 8 * h)
        val r = SleepDebt.compute(a, day, need)
        assertEquals(SleepDebt.WINDOW_NIGHTS, r.entries.size)
        assertEquals(0L, r.debtMs)
    }
}
