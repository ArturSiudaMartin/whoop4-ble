package dev.whoop4.bloop.analytics

import java.time.LocalDate

/**
 * Sleep debt: the sleep you still owe from recent nights. Walks the last [WINDOW_NIGHTS] nights, oldest first:
 * each night adds (need − asleep) when you slept less than your need, and pays debt back when you slept more.
 * Debt never goes below zero (you can't bank sleep ahead). Nights without data (band off, not synced) change
 * nothing. The need for the next sleep is your normal need plus the debt.
 */
object SleepDebt {
    const val WINDOW_NIGHTS = 14

    /** One night in the chain, keyed by the wake-up date. */
    data class Entry(
        val date: LocalDate,
        val asleepMs: Long?,      // null = no data for that night
        val debtBeforeMs: Long,
        val debtAfterMs: Long,
    ) {
        /** Positive = debt added that night, negative = debt paid back. */
        val changeMs: Long get() = debtAfterMs - debtBeforeMs
    }

    data class Result(
        val entries: List<Entry>,  // oldest first, one per day in the window
        val debtMs: Long,          // after the night that ended on the last day
        val nextNeedMs: Long,      // need + debt
    )

    /**
     * Debt as of the morning of [day] (after the night that ended on [day]). [asleep] maps the wake-up date to
     * time asleep that night.
     */
    fun compute(asleep: Map<LocalDate, Long>, day: LocalDate, needMs: Long): Result {
        var debt = 0L
        val entries = (WINDOW_NIGHTS - 1 downTo 0).map { back ->
            val d = day.minusDays(back.toLong())
            val a = asleep[d]?.takeIf { it > 0 }
            val before = debt
            if (a != null) debt = maxOf(0L, debt + needMs - a)
            Entry(d, a, before, debt)
        }
        return Result(entries, debt, needMs + debt)
    }
}
