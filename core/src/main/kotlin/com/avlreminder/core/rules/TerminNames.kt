package com.avlreminder.core.rules

import com.avlreminder.core.model.AtTimes
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import java.time.Instant
import java.time.ZoneId

/**
 * How an occurrence gets its name ([Termin], design.md 18.1). KRITISCH: both phones of a shared
 * reminder name on their own; the same rules must lead to the same name.
 */
object TerminNames {
    /**
     * The name of the occurrence due at [due]. [open]: the name it has so far, if it is only moved;
     * [last]: the one resolved before it. Null: waits for a place, which is never shared.
     *
     * A one-off or a deadline keeps its round here, also in its next window; [newRound] starts the
     * next one.
     */
    fun of(schedule: Schedule, due: Instant, zone: ZoneId, open: Termin?, last: Occurrence?): Termin? {
        val day = due.atZone(zone).toLocalDate()
        return when (schedule) {
            // Never shared: the times of a day goal have no name both phones would agree on (7.37 F5).
            Schedule.OnArrival, is Schedule.DayGoal -> null
            is Schedule.Once, is Schedule.Deadline -> open as? Termin.Round ?: last?.termin as? Termin.Round ?: Termin.Round(1)
            is AtTimes -> Termin.Slot(day, number(schedule, due, zone))
            is Schedule.AfterDone -> {
                // Done in advance on the day it was made, the next one falls on the same planned day.
                val same = (last?.termin as? Termin.Slot)?.takeIf { it.day == day }
                Termin.Slot(day, if (same == null) 1 else same.number + if (last?.state == OccurrenceState.DONE) 1 else 0)
            }
        }
    }

    /** A one-off or a deadline is set anew after it was done, skipped or missed; [known]: all names so far. */
    fun newRound(known: List<Termin?>): Termin.Round =
        Termin.Round((known.filterIsInstance<Termin.Round>().maxOfOrNull { it.number } ?: 0) + 1)

    /** Which time of the day [due] is, from 1; for one between the times (a rescue reminder) the last before it. */
    private fun number(schedule: AtTimes, due: Instant, zone: ZoneId): Int {
        val local = due.atZone(zone)
        // Compared as instants: a time in the hour that is skipped in spring is due an hour later.
        val exact = schedule.times.indexOfFirst { local.toLocalDate().atTime(it).atZone(zone).toInstant() == due }
        return if (exact >= 0) exact + 1 else schedule.times.count { it <= local.toLocalTime() }.coerceAtLeast(1)
    }
}
