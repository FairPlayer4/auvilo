package com.avlreminder.core.rules

import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class TerminNamesTest {
    private fun slot(day: Int, number: Int = 1) = Termin.Slot(LocalDate.of(2026, 10, day), number)

    private fun last(termin: Termin?, state: OccurrenceState = OccurrenceState.DONE) =
        Occurrence(id = 1, reminderId = 1, dueAt = at(26, 9), state = state, resolution = Resolution.GOAL, resolvedAt = at(26, 9), termin = termin)

    private fun name(schedule: Schedule, due: Instant, open: Termin? = null, last: Occurrence? = null) = TerminNames.of(schedule, due, ZONE, open, last)

    // KRITISCH (E-B3e-2): both phones must find the same name, whatever the time is by now.
    @Test
    fun `day and place in the day, not the time`() {
        for (hour in listOf(8, 18)) assertEquals(slot(26), name(Schedule.Daily(LocalTime.of(hour, 0)), at(26, hour)))
        val three = Schedule.Weekdays(listOf(LocalTime.of(8, 0), LocalTime.of(13, 0), LocalTime.of(19, 0)), DayOfWeek.entries.toSet())
        assertEquals(listOf(slot(26, 1), slot(26, 2), slot(27, 3)), listOf(at(26, 8), at(26, 13), at(27, 19)).map { name(three, it) })
        assertNull(name(Schedule.OnArrival, at(26, 8)))
    }

    // A rescue reminder rings at its own time, on a day the schedule does not have.
    @Test
    fun `between the times it is the last one before, at least the first`() {
        val two = Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(18, 0)))
        assertEquals(listOf(1, 1, 2), listOf(7, 12, 20).map { (name(two, at(26, it)) as Termin.Slot).number })
    }

    // 02:30 does not exist on 2026-03-29 and is due at 03:30, after the second time.
    @Test
    fun `a time in the skipped hour keeps its place`() {
        val two = Schedule.Daily(listOf(LocalTime.of(2, 30), LocalTime.of(3, 15)))
        val day = LocalDate.of(2026, 3, 29)
        val names = two.times.map { name(two, day.atTime(it).atZone(ZONE).toInstant()) }
        assertEquals(listOf(Termin.Slot(day, 1), Termin.Slot(day, 2)), names)
    }

    @Test
    fun `after done the second one of a planned day has its own number`() {
        val schedule = Schedule.AfterDone(3, LocalTime.of(9, 0))
        assertEquals(slot(29), name(schedule, at(29, 9)))
        assertEquals(slot(29), name(schedule, at(29, 9), last = last(slot(26))))
        assertEquals(slot(29, 2), name(schedule, at(29, 9), last = last(slot(29))))
        assertEquals(slot(29, 3), name(schedule, at(29, 9), last = last(slot(29, 2))))
        // Skipped it is still the same one.
        assertEquals(slot(29, 2), name(schedule, at(29, 9), last = last(slot(29, 2), OccurrenceState.CLOSED)))
    }

    @Test
    fun `a round goes on while it is open and in the next window`() {
        val once = Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))
        assertEquals(Termin.Round(1), name(once, at(30, 12)))
        assertEquals(Termin.Round(3), name(once, at(30, 12), open = Termin.Round(3), last = last(Termin.Round(2))))
        assertEquals(Termin.Round(2), name(once, at(30, 12), last = last(Termin.Round(2))))
    }

    @Test
    fun `set anew it is the round after the highest one`() {
        assertEquals(Termin.Round(1), TerminNames.newRound(emptyList()))
        assertEquals(Termin.Round(1), TerminNames.newRound(listOf(null, slot(26, 4))))
        assertEquals(Termin.Round(4), TerminNames.newRound(listOf(Termin.Round(1), slot(26), Termin.Round(3), Termin.Round(2))))
    }

    // KRITISCH: only one form per name; anything else would be another termin for the other phone.
    @Test
    fun `a name is read only in the form it is written`() {
        for (t in listOf(slot(26), slot(9, 12), Termin.Round(1), Termin.Round(27))) assertEquals(t, Termin.parse(t.toString()))
        assertEquals("2026-10-26/1" to "runde/3", slot(26).toString() to Termin.Round(3).toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "/", "runde", "runde/", "runde/0", "runde/-1", "runde/01", "runde/+1", "2026-10-26", "2026-10-26/0", "2026-10-26/ 1", "2026-10-26/1/1", "26.10.2026/1", "2026-10-26T18:00"])
    fun `anything else is no name`(text: String) {
        assertNull(Termin.parse(text))
    }

    @Test
    fun `slots are ordered by day, then by place`() {
        assertEquals(listOf(slot(26), slot(26, 2), slot(27)), listOf(slot(27), slot(26, 2), slot(26)).sorted())
        assertTrue(slot(26, 10) > slot(26, 9))
    }
}
