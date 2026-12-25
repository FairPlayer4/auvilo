package com.avlreminder.core.rules

import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.DayTarget
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.model.WeeklyGoal
import com.avlreminder.core.reminder
import com.avlreminder.core.usecases.Digests
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun t(h: Int, m: Int = 0): LocalTime = LocalTime.of(h, m)
private fun w(from: Int, until: Int) = TimeWindow(t(from), t(until))

/** Creme: 5 times with 3 h between; 2026-10-26 is a Monday. */
private val CREME = Schedule.DayGoal(count = 5, minimum = 3, gapMinutes = 180, windows = listOf(w(7, 22)))
private val PAUSE = CREME.copy(windows = listOf(w(7, 12), w(14, 22)))
private val MONDAY = LocalDate.of(2026, 10, 26)

/** Tagesziel, die Rechenregeln (Anf. 7.37, design.md 10.3). */
class DayGoalsTest {
    private fun plan(goal: Schedule.DayGoal = CREME, done: Int = 0, day: LocalDate = MONDAY, last: Instant? = null) = DayPlan(goal, day, ZONE, done, last)

    @Test
    fun `spätestens für jedes Mal, ohne und mit Ruhephase`() {
        fun latest(goal: Schedule.DayGoal) = (5 downTo 1).map { plan(goal).latest(it) }
        assertEquals(listOf(at(26, 10), at(26, 13), at(26, 16), at(26, 19), at(26, 22)), latest(CREME))
        assertEquals(listOf(at(26, 9), at(26, 12), at(26, 16), at(26, 19), at(26, 22)), latest(PAUSE))
        assertEquals(at(26, 7), plan().latest(6))
        assertNull(plan().latest(7))
    }

    @Test
    fun `möglich, Luft und Warnzeit im Lauf des Tages`() {
        val p = plan(done = 2)
        assertEquals(3, p.missing)
        assertEquals(at(26, 16), p.latestAt(at(26, 14)))
        assertEquals(Duration.ofMinutes(45), p.slack(at(26, 15, 15)))
        assertEquals(at(26, 15, 30), p.warnFrom(at(26, 14)))
        assertFalse(p.tight(at(26, 15, 29)))
        assertTrue(p.tight(at(26, 15, 30)))
        // Um 16:00 ist ein Mal verloren: höchstens noch 4, wieder still bis 18:30.
        assertEquals(5, p.possible(at(26, 15, 59)))
        assertEquals(4, p.possible(at(26, 16)))
        assertFalse(p.tight(at(26, 16)))
        assertEquals(at(26, 18, 30), p.warnFrom(at(26, 16)))
        assertEquals(1, p.left(at(26, 21, 59)))
        assertEquals(0, p.left(at(26, 22)))
        assertNull(p.latestAt(at(26, 22)))
        assertNull(p.warnFrom(at(26, 22)))
        assertNull(p.slack(at(26, 22)))
        assertFalse(p.tight(at(26, 22)))
        assertEquals(0, plan(done = 7).missing)
    }

    @Test
    fun `ein Mal auslassen kostet nur, wenn danach weniger gehen`() {
        // Sechs Male passen: ab 7:00 ist ein ganzer Abstand frei, ab 8:00 nicht mehr.
        assertFalse(plan().costs(at(26, 7), at(26, 9, 59)))
        assertTrue(plan().costs(at(26, 7), at(26, 10)))
        assertTrue(plan().costs(at(26, 8), at(26, 11)))
        assertFalse(plan(done = 1).costs(at(26, 10), at(26, 12, 59)))
    }

    @Test
    fun `die Warnung ist höchstens der halbe Abstand`() {
        assertEquals(30, CREME.warn)
        assertEquals(90, CREME.copy(warnMinutes = 120).warn)
        assertEquals(7, CREME.copy(gapMinutes = 15).warn)
    }

    @Test
    fun `erlaubte Zeiten und Ruhephasen`() {
        val p = plan(PAUSE)
        assertEquals(at(26, 7), p.begin)
        assertEquals(at(26, 22), p.end)
        assertEquals(at(26, 7), p.allowedFrom(at(26, 5)))
        assertEquals(at(26, 11, 59), p.allowedFrom(at(26, 11, 59)))
        assertEquals(at(26, 14), p.allowedFrom(at(26, 12)))
        assertNull(p.allowedFrom(at(26, 22)))
        assertEquals(at(26, 12), p.windowEnd(at(26, 11)))
        assertEquals(at(26, 22), p.windowEnd(at(26, 12)))
        assertEquals(at(26, 22), p.windowEnd(at(26, 23)))
    }

    @Test
    fun `das Wochenende hat eigene Zeiten`() {
        val goal = CREME.copy(weekend = listOf(w(9, 23)))
        val saturday = MONDAY.plusDays(5)
        assertEquals(at(26, 7), plan(goal).begin)
        assertEquals(saturday.atTime(9, 0).atZone(ZONE).toInstant(), plan(goal, day = saturday).begin)
        assertEquals(plan(CREME, day = saturday).begin, plan(CREME, day = saturday).begin)
    }

    /** What counting forward says: how many times fit from [from] on. */
    private fun forward(p: DayPlan, from: Instant): Int {
        val gap = Duration.ofMinutes(p.goal.gapMinutes.toLong())
        // The end itself still counts here: a time done at 22:00 sharp fits, only the alarm is over.
        fun snap(at: Instant) = p.windows.firstOrNull { at <= it.second }?.let { maxOf(at, it.first) }
        return generateSequence(snap(from)) { snap(it.plus(gap)) }.count()
    }

    @Test
    fun `zufällige Tagespläne - spätestens stimmt mit dem Durchzählen überein`() {
        val random = Random(1)
        repeat(1500) {
            val times = generateSequence { random.nextInt(0, 96) }.distinct().take(2 * random.nextInt(1, 4)).toList().sorted()
            val windows = times.chunked(2) { (a, b) -> TimeWindow(t(a / 4, a % 4 * 15), t(b / 4, b % 4 * 15)) }
            val goal = CREME.copy(count = random.nextInt(2, 9), gapMinutes = random.nextInt(1, 25) * 15, windows = windows)
            // Every day of the year, so also those of the clock changes.
            val p = plan(goal, day = LocalDate.of(2026, 1, 1).plusDays(random.nextLong(0, 365)))
            for (quarter in -4..100 step 3) {
                val now = p.day.atStartOfDay(ZONE).toInstant().plus(Duration.ofMinutes(quarter * 15L + 1))
                // A minute past the grid nothing is exactly "spätestens".
                assertEquals(minOf(goal.count, forward(p, now)), p.left(now)) { "$goal ${p.day} $now" }
            }
        }
    }

    @Test
    fun `Zeitumstellung - Zeiten in der fehlenden und der doppelten Stunde`() {
        val night = CREME.copy(count = 2, gapMinutes = 30, windows = listOf(TimeWindow(t(1), t(2, 15)), TimeWindow(t(2, 30), t(3, 15))))
        for (day in listOf(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 25))) {
            val p = plan(night, day = day)
            assertTrue(p.windows.all { it.first <= it.second }) { "$day ${p.windows}" }
            assertTrue(p.windows.zipWithNext().all { (a, b) -> a.first <= b.first })
            assertNotNull(p.allowedFrom(p.begin))
            assertEquals(p.end, p.latest(1))
        }
        // Der lange Tag im Oktober hat eine Stunde mehr zwischen Mitternacht und Mittag.
        val long = CREME.copy(windows = listOf(TimeWindow(t(0), t(12))))
        assertEquals(5, DayGoals.fits(long, long.windows))
        assertEquals(5, plan(long, day = LocalDate.of(2026, 10, 25)).left(Instant.EPOCH))
    }

    @Test
    fun `das nächste Mal`() {
        fun next(now: Instant, done: Int = 0, last: Instant? = null, ended: Boolean = false, goal: Schedule.DayGoal = CREME) =
            DayGoals.nextDue(goal, now, ZONE, done, last, ended)
        assertEquals(at(26, 7), next(at(26, 5)))
        assertEquals(at(26, 9), next(at(26, 9)))
        assertEquals(at(26, 12), next(at(26, 9), done = 1, last = at(26, 9)))
        assertEquals(at(26, 14), next(at(26, 9), done = 1, last = at(26, 9), goal = PAUSE))
        assertEquals(at(27, 7), next(at(26, 17), done = 5, last = at(26, 17)))
        assertEquals(at(27, 7), next(at(26, 17), done = 2, last = at(26, 12), ended = true))
        // Nach 19:00 passt heute keins mehr; der Abstand gilt auch über Mitternacht.
        assertEquals(at(27, 7), next(at(26, 20), done = 3, last = at(26, 20)))
        assertEquals(at(27, 8), next(at(27, 5), last = at(27, 5)))
    }

    @Test
    fun `zu früh fragt nach`() {
        assertEquals(Duration.ofHours(2), plan(last = at(26, 10)).tooSoon(at(26, 12)))
        assertNull(plan(last = at(26, 10)).tooSoon(at(26, 13)))
        assertNull(plan().tooSoon(at(26, 13)))
    }

    // --- Days ------------------------------------------------------------------------------

    private var id = 0L
    private fun done(at: Instant, resolution: Resolution = Resolution.GOAL, target: DayTarget? = CREME.target, due: Instant = at) =
        Occurrence(id = ++id, reminderId = 1, dueAt = due, state = OccurrenceState.DONE, resolution = resolution, resolvedAt = at, dayTarget = target)
    private fun closed(due: Instant, resolution: Resolution, note: String? = null, at: Instant = due, target: DayTarget = CREME.target) =
        Occurrence(id = ++id, reminderId = 1, dueAt = due, state = OccurrenceState.CLOSED, resolution = resolution, resolvedAt = at, note = note, dayTarget = target)
    private fun times(day: Int, count: Int, target: DayTarget = CREME.target) = (0 until count).map { done(at(day, 7 + 3 * it), target = target) }
    private fun results(list: List<Occurrence>, now: Instant = at(30, 8)) = DayGoals.days(list, now, ZONE).map { it.date.dayOfMonth to it.result }

    @Test
    fun `wie ein Tag ausging`() {
        val first = times(20, 1)
        fun day(vararg o: Occurrence) = results(first + o).last().second
        fun day(list: List<Occurrence>) = day(*list.toTypedArray())
        assertEquals(DayResult.GOAL, day(times(21, 5)))
        assertEquals(DayResult.MINIMUM, day(times(21, 3)))
        assertEquals(DayResult.MINIMUM, day(times(21, 4) + closed(at(21, 19), Resolution.MISSED)))
        assertEquals(DayResult.MISSED, day(times(21, 2) + closed(at(21, 19), Resolution.MISSED)))
        // Kein verpasster Termin, weil nach dem letzten Mal nichts mehr passte: trotzdem verpasst.
        assertEquals(DayResult.MISSED, day(times(21, 2)))
        assertEquals(DayResult.SKIPPED, day(times(21, 2) + closed(at(21, 19), Resolution.SKIPPED, "krank")))
        assertEquals(DayResult.MINIMUM, day(times(21, 3) + closed(at(21, 19), Resolution.SKIPPED, "krank")))
        assertEquals(DayResult.NEUTRAL, day(times(21, 2) + closed(at(21, 19), Resolution.SKIPPED, SkipReasons.EMERGENCY)))
        // Oft genug, aber nicht alles mit Nachweis.
        assertEquals(DayResult.NEUTRAL, day(times(21, 2) + done(at(21, 20), Resolution.NO_PROOF)))
        // Ohne Minimum zählt nur das Ziel.
        assertEquals(DayResult.MISSED, day(times(21, 4, DayTarget(5, null))))
        // Der erste Tag zählt nur, wenn er gelingt.
        assertEquals(listOf(20 to DayResult.NEUTRAL), results(first))
        assertEquals(listOf(20 to DayResult.MINIMUM), results(times(20, 3)))
        // Termine von vor dem Tagesziel gehören nicht dazu.
        assertEquals(emptyList<Any>(), results(listOf(done(at(20, 9), target = null))))
    }

    @Test
    fun `heute läuft noch, bis er geschafft oder beendet ist`() {
        val before = times(20, 5)
        assertNull(results(before + times(21, 2), now = at(21, 11)).last().second)
        assertEquals(DayResult.MINIMUM, results(before + times(21, 3), now = at(21, 14)).last().second)
        assertEquals(DayResult.SKIPPED, results(before + closed(at(21, 9), Resolution.SKIPPED, "krank"), now = at(21, 11)).last().second)
    }

    @Test
    fun `eine Pause ist neutral, ein geänderter Takt beendet den Tag nicht`() {
        val before = times(20, 5)
        val paused = closed(at(21, 10), Resolution.SKIPPED, SkipReasons.PAUSED, at = at(23, 15))
        assertEquals(listOf(20 to DayResult.GOAL, 21 to DayResult.NEUTRAL, 23 to DayResult.NEUTRAL), results(before + times(21, 1) + paused + times(23, 1)))
        val changed = closed(at(21, 10), Resolution.SKIPPED, SkipReasons.SCHEDULE_CHANGED)
        assertFalse(DayGoals.ended(listOf(paused, changed), LocalDate.of(2026, 10, 21), ZONE))
        assertTrue(DayGoals.ended(listOf(closed(at(21, 10), Resolution.MISSED)), LocalDate.of(2026, 10, 21), ZONE))
        assertEquals(DayResult.MISSED, results(before + times(21, 1) + changed).last().second)
    }

    @Test
    fun `ein Mal zählt an dem Tag, an dem es gemacht wurde`() {
        // Nach dem Tagesende schließt es den Termin von morgen.
        val late = done(at(20, 23), due = at(21, 7))
        val list = times(20, 4) + late
        assertEquals(5, DayGoals.doneOn(list, LocalDate.of(2026, 10, 20), ZONE))
        assertEquals(0, DayGoals.doneOn(list, LocalDate.of(2026, 10, 21), ZONE))
        assertEquals(listOf(20 to DayResult.GOAL), results(list))
    }

    @Test
    fun `Serie in Tagen mit Joker pro Woche`() {
        val r = reminder(CREME).copy(id = 1)
        fun streak(list: List<Occurrence>, now: Instant = at(27, 12)) = Stats.streak(r, list, now, ZONE)
        val week = times(20, 5) + times(21, 3) + (times(22, 1) + closed(at(22, 19), Resolution.MISSED)) + times(23, 5)
        // Ein Verpasser pro Woche bricht die Serie nicht.
        assertEquals(Streak(StreakUnit.DAYS, 3, 3), streak(week))
        assertEquals(Streak(StreakUnit.DAYS, 0, 3), streak(week + times(24, 1)))
        // „Heute nicht mehr“ hält sie, zählt aber nicht.
        assertEquals(Streak(StreakUnit.DAYS, 3, 3), streak(week + closed(at(24, 9), Resolution.SKIPPED, "krank")))
        val stats = Stats.of(r, week + times(26, 3) + times(27, 1), at(27, 12), ZONE)
        assertEquals(listOf(26 to DayResult.MINIMUM, 27 to null), stats.days!!.map { it.date.dayOfMonth to it.result })
        assertEquals("1 von 1 Tag geschafft", Digests.days(stats.days!!))
        assertEquals("3 von 4 Tagen geschafft", Digests.days(DayGoals.days(week, at(27, 12), ZONE)))
        assertNull(Digests.days(emptyList()))
        assertNull(Stats.of(reminder().copy(id = 1), week, at(27, 12), ZONE).days)
    }

    // --- "Passt das Ziel noch?" -------------------------------------------------------------

    private fun failed(day: Int, count: Int = 2) = times(day, count) + closed(at(day, 19), Resolution.MISSED)

    @Test
    fun `ab drei nicht geschafften von sieben Tagen fragt die App`() {
        val r = reminder(CREME).copy(id = 1, strictness = Strictness.NORMAL)
        fun hint(list: List<Occurrence>, now: Instant = at(30, 8), of: com.avlreminder.core.model.Reminder = r) = DayGoals.hint(of, list, now, ZONE)
        val two = times(20, 5) + failed(21) + failed(22) + times(23, 4)
        assertNull(hint(two))
        val three = two + times(24, 2) + closed(at(24, 14), Resolution.SKIPPED, "keine Lust")
        val hint = hint(three)!!
        assertEquals(listOf(3, 5, 2), listOf(hint.failed, hint.of, hint.usual))
        assertEquals(CREME.copy(count = 2, minimum = 2), hint.lower)
        assertEquals(CREME.copy(warnMinutes = 60), hint.warn)
        assertEquals(Strictness.STRICT, hint.stricter)
        // Nur die letzten sieben Tage.
        assertNull(hint(two + (24..29).flatMap { times(it, 5) }))
        // Pausiert oder kürzlich beantwortet: keine Karte; danach zählt neu.
        assertNull(hint(three, of = r.copy(active = false)))
        assertNull(hint(three, of = r.copy(hintQuietUntil = at(31, 0))))
        assertNull(hint(three, of = r.copy(hintQuietUntil = at(23, 0))))
        assertNull(hint(three, of = reminder()))
    }

    @Test
    fun `die Karte bietet nur an, was geht`() {
        val r = reminder(CREME.copy(count = 2, minimum = null, gapMinutes = 60)).copy(id = 1, strictness = Strictness.STRICT)
        val none = (20..23).flatMap { listOf(done(at(it, 9), target = DayTarget(2, null)), closed(at(it, 19), Resolution.MISSED, target = DayTarget(2, null))) }
        val hint = DayGoals.hint(r, none, at(30, 8), ZONE)!!
        assertEquals(1, hint.usual)
        // Weniger als zwei Mal ist kein Tagesziel, die Warnung ist schon der halbe Abstand, strenger geht nicht.
        assertNull(hint.lower)
        assertNull(hint.warn)
        assertNull(hint.stricter)
    }

    // --- Form ------------------------------------------------------------------------------

    @Test
    fun `was sich speichern lässt`() {
        fun problems(goal: Schedule.DayGoal, edit: (com.avlreminder.core.model.Reminder) -> com.avlreminder.core.model.Reminder = { it }) = Validation.problems(edit(reminder(goal)))
        assertEquals(emptyList<String>(), problems(CREME))
        assertEquals(emptyList<String>(), problems(PAUSE.copy(minimum = null, weekend = listOf(w(9, 23)))))
        assertEquals(listOf("Tagesziel 2 bis 12 Mal"), problems(CREME.copy(count = 1, minimum = null)))
        assertEquals(listOf("Tagesziel 2 bis 12 Mal"), problems(CREME.copy(count = 13)))
        assertEquals(listOf("Minimum 1 bis zum Tagesziel"), problems(CREME.copy(minimum = 6)))
        assertEquals(listOf("Minimum 1 bis zum Tagesziel"), problems(CREME.copy(minimum = 0)))
        assertEquals(listOf("Mindestabstand 15 min bis 12 h"), problems(CREME.copy(gapMinutes = 14)))
        assertEquals(listOf("Alarm 5 bis 120 min vorher"), problems(CREME.copy(warnMinutes = 121)))
        assertEquals(listOf("Ein bis 4 erlaubte Zeiträume"), problems(CREME.copy(windows = emptyList())))
        assertEquals(listOf("Ein bis 4 erlaubte Zeiträume am Wochenende"), problems(CREME.copy(weekend = (6..10).map { TimeWindow(t(it), t(it, 30)) })))
        assertEquals(listOf("Erlaubte Zeiten: Ende nach dem Beginn"), problems(CREME.copy(windows = listOf(w(22, 7)))))
        assertEquals(listOf("Erlaubte Zeiten: nacheinander, mit Ruhe dazwischen"), problems(CREME.copy(windows = listOf(w(7, 12), w(12, 22)))))
        assertEquals(listOf("In die erlaubten Zeiten am Wochenende passen mit diesem Abstand nur 4 Mal"), problems(CREME.copy(weekend = listOf(w(9, 18)))))
        assertEquals(
            listOf("Tagesziel noch nicht mit: Sitzung"),
            problems(CREME) { it.copy(session = SessionSpec(goalMinutes = 20)) },
        )
        assertTrue(problems(CREME) { it.copy(minimum = "kurz") }.any { it.startsWith("Tagesziel noch nicht mit: Teilschritt") })
        assertTrue(problems(CREME) { it.copy(weeklyGoal = WeeklyGoal(3)) }.isNotEmpty())
        assertTrue(problems(CREME) { it.copy(checklist = listOf(ChecklistItem(title = "A")), checklistKind = ChecklistKind.STOCK) }.any { "Vorrat" in it })
        assertTrue(problems(CREME) { it.copy(arrival = Arrival(placeId = 1)) }.any { "Ankunft" in it })
    }

    @Test
    fun `Vorschläge für das Formular`() {
        assertEquals(listOf(2, 2, 3, 3, 7), listOf(2, 3, 4, 5, 12).map(DayGoals::suggestedMinimum))
        assertEquals(6, DayGoals.fits(CREME, CREME.windows))
        assertEquals(t(10), DayGoals.firstLatest(CREME, CREME.windows))
        assertEquals(t(9), DayGoals.firstLatest(PAUSE, PAUSE.windows))
        assertNull(DayGoals.firstLatest(CREME.copy(count = 7), CREME.windows))
    }

    @Test
    fun `die Texte`() {
        fun status(done: Int, next: Instant?, ended: Boolean = false, last: Instant? = null) = DayStatus(plan(done = done, last = last), ended, next)
        assertEquals("2 von 5 · noch 45 min Luft", Digests.day(status(2, at(26, 13)), at(26, 15, 15)))
        assertEquals("0 von 5 · noch 2 h 5 min Luft", Digests.day(status(0, at(26, 7)), at(26, 7, 55)))
        assertEquals("2 von 5 · nächstes ab 15:30", Digests.day(status(2, at(26, 15, 30)), at(26, 14)))
        assertEquals("1 von 5 · noch 2 h Luft · heute höchstens 4", Digests.day(status(1, at(26, 13)), at(26, 14)))
        assertEquals("5 von 5 · geschafft", Digests.day(status(5, at(27, 7)), at(26, 20)))
        assertEquals("6 von 5 · geschafft", Digests.day(status(6, at(27, 7)), at(26, 20)))
        assertEquals("3 von 5 · Minimum geschafft", Digests.day(status(3, at(27, 7), ended = true), at(26, 20)))
        assertEquals("2 von 5 · heute nicht mehr", Digests.day(status(2, at(27, 7), ended = true), at(26, 20)))
        assertEquals("2 von 5 · heute nicht mehr", Digests.day(status(2, null), at(26, 20)))
        assertEquals("2 von 5 · spätestens 16:00", Digests.notice(plan(done = 2), at(26, 13)))
        assertEquals("2 von 5 · spätestens 19:00 · heute höchstens 4", Digests.notice(plan(done = 2), at(26, 16)))
    }
}
