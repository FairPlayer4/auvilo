package com.avlreminder.core.usecases

import com.avlreminder.core.FakeRepository
import com.avlreminder.core.MutableClock
import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.BlockerOrigin
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofKind
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.WeeklyGoal
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Evidence
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedChange
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedItem
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.rules.SharedRemote
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.scenarios.Simulation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * A reminder shared by two phones (design.md 18): each has its own engine, the log between them is
 * the last value of every field, as `Freigabeinhalt` in the backend mixes it.
 */
class SharedEngineTest {
    /** The mixed content of the log. */
    private class Log {
        var title = ""
        var why = ""
        var schedule: Schedule? = null
        val items = linkedMapOf<String, Pair<Int, String>>()
        val done = mutableMapOf<LocalDateTime, Pair<Phone, SharedDone?>>()
        val itemsDone = mutableMapOf<LocalDateTime, MutableMap<String, Instant>>()

        fun add(from: Phone, c: SharedChange) {
            when (c) {
                is SharedChange.Title -> title = c.text
                is SharedChange.Why -> why = c.text.orEmpty()
                is SharedChange.Takt -> schedule = c.schedule
                is SharedChange.Item -> items[c.item.id] = c.position to c.item.title
                is SharedChange.ItemGone -> items -= c.id
                is SharedChange.Done -> done[c.termin] = from to c.done
                is SharedChange.NotDone -> if (done[c.termin]?.first == from) done[c.termin] = from to null
                is SharedChange.ItemDone -> itemsDone.getOrPut(c.termin) { mutableMapOf() }[c.id] = c.at
                is SharedChange.ItemNotDone -> itemsDone[c.termin]?.remove(c.id)
            }
        }

        fun remote(self: Phone) = SharedRemote(
            title, why, schedule,
            items.entries.sortedBy { it.value.first }.map { SharedItem(it.key, it.value.second) },
            done = done.filterValues { it.first != self && it.second != null }.mapValues { it.value.second!! },
            cleared = done.filterValues { it.second == null }.keys,
            itemsDone = itemsDone,
        )
    }

    private val log = Log()
    private var ids = 0

    private inner class Phone(start: Instant) {
        val sim = Simulation(start)
        val engine get() = sim.engine
        val repo: FakeRepository get() = sim.repo
        var id = 0L
        var base: SharedReminder? = null
        var stored: SharedOutcome? = null

        /** One comparison: send what changed, take over the rest. */
        suspend fun sync(): SharedOutcome {
            val local = engine.prepareShared(id, first = base == null) { "p${++ids}" }!!
            Shared.changes(base, local).forEach { log.add(this, it) }
            return engine.applyShared(id, local.state, log.remote(this)) { l, outcome ->
                base = l.state
                stored = outcome
            }.also { sim.checkInvariants() }
        }

        suspend fun open(): Occurrence = repo.openOccurrence(id)!!
        suspend fun last(): Occurrence = repo.lastResolved(id)!!
        suspend fun reminder(): Reminder = repo.reminder(id)!!
        suspend fun done(minimum: Boolean = false) = act(Action.Complete(minimumOnly = minimum))
        suspend fun act(action: Action) = assertInstanceOf(TransitionResult.Ok::class.java, engine.act(open().id, action))
        suspend fun edit(change: (Reminder) -> Reminder) = assertInstanceOf(SaveResult.Saved::class.java, engine.save(change(reminder())))
    }

    private val anna = Phone(at(26, 7))
    private val bernd = Phone(at(26, 7))

    private suspend fun time(now: Instant) {
        anna.sim.runUntil(now)
        bernd.sim.runUntil(now)
    }

    /** Anna shares [reminder], Bernd accepts it with [own] settings. */
    private suspend fun share(reminder: Reminder, own: (Reminder) -> Reminder = { it }) {
        anna.id = anna.sim.create(reminder)
        anna.sync()
        val invitation = log.remote(bernd)
        val new = own(
            reminder(invitation.schedule!!, created = bernd.sim.clock.now).copy(
                title = invitation.title!!, why = invitation.why!!.ifEmpty { null },
                checklist = invitation.items.map { ChecklistItem(title = it.title, sharedId = it.id) },
            ),
        )
        assertInstanceOf(SaveResult.Saved::class.java, bernd.engine.acceptShared(new) { bernd.id = it })
        bernd.base = bernd.engine.shared(bernd.id)!!.state
        bernd.sync()
    }

    private val daily = reminder(Schedule.Daily(LocalTime.of(18, 0)))
    private val list = daily.copy(checklist = listOf(ChecklistItem(title = "Küche"), ChecklistItem(title = "Bad"), ChecklistItem(title = "Flur")))

    // KRITISCH (E-B3d-2): what one does is done for both; the other phone goes silent.
    @Test
    fun `done by one closes the ringing occurrence of the other`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        assertTrue(bernd.open().id in bernd.sim.showing)
        anna.done()
        anna.sync()
        val ringing = bernd.open().id

        assertEquals(SharedOutcome.APPLIED, bernd.sync())
        assertFalse(ringing in bernd.sim.showing)
        assertEquals(OccurrenceState.DONE to Resolution.BY_OTHER, bernd.last().let { it.state to it.resolution })
        assertEquals(at(27, 18), bernd.open().dueAt)
        // It stays Anna's: Bernd's phone does not send it as his own.
        assertTrue(bernd.base!!.done.isEmpty())
        assertEquals(anna, log.done.values.single().first)
    }

    @Test
    fun `the minimum closes it too, skipping and missing do not`() = runTest {
        share(daily.copy(minimum = "kurz"))
        time(at(26, 18, 5))
        anna.done(minimum = true)
        anna.sync()
        assertTrue(log.done.values.single().second!!.minimum)
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)

        time(at(27, 18, 5))
        anna.act(Action.Skip("krank"))
        anna.sync()
        bernd.sync()
        assertEquals(at(27, 18), bernd.open().dueAt)
        time(at(28, 1))
        assertEquals(Resolution.MISSED, bernd.last().resolution)
        assertEquals(1, log.done.size)
    }

    // KRITISCH: a missed one stays missed, but nothing done in advance rings again.
    @Test
    fun `done in advance closes the following occurrences in one comparison`() = runTest {
        share(daily)
        time(at(26, 12))
        repeat(3) { anna.done() }
        anna.sync()
        bernd.sync()
        assertEquals(at(29, 18), bernd.open().dueAt)
        assertEquals(3, bernd.repo.recentResolved(bernd.id, 9).count { it.resolution == Resolution.BY_OTHER })
        time(at(28, 23))
        assertTrue(bernd.sim.rings.isEmpty())
    }

    @Test
    fun `both do it - it counts for both`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        anna.done()
        bernd.done()
        anna.sync()
        bernd.sync()
        anna.sync()
        assertEquals(Resolution.GOAL, anna.last().resolution)
        assertEquals(Resolution.GOAL, bernd.last().resolution)
        assertEquals(at(27, 18), anna.open().dueAt)
    }

    // KRITISCH: what the other person did does not count for the own weekly goal.
    @Test
    fun `done by the other does not count for the own weekly goal`() = runTest {
        share(daily) { it.copy(weeklyGoal = WeeklyGoal(3, 4, 1)) }
        time(at(26, 18, 5))
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(0, bernd.engine.weekStatus(bernd.reminder())!!.done)
        // The last completion is there, but not to take back.
        assertInstanceOf(TransitionResult.Rejected::class.java, bernd.engine.reopen(bernd.last().id))
    }

    // KRITISCH (7.31): taking back opens it on the other phone too.
    @Test
    fun `taken back by one it is open for both`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        anna.done()
        anna.sync()
        bernd.sync()
        assertInstanceOf(TransitionResult.Ok::class.java, anna.engine.reopen(anna.last().id))
        anna.sync()
        assertNull(log.done.values.single().second)
        bernd.sync()
        val open = bernd.open()
        assertEquals(at(26, 18), open.dueAt)
        assertEquals(at(26, 18, 15), open.currentAt)
        assertNull(open.firstProgressAt)
        // And done again it closes again.
        time(at(26, 18, 20))
        bernd.done()
        bernd.sync()
        anna.sync()
        assertEquals(Resolution.BY_OTHER, anna.last().resolution)
        assertEquals(Resolution.GOAL, bernd.last().resolution)
    }

    @Test
    fun `two done in advance and taken back without a comparison in between are open for both`() = runTest {
        share(daily)
        time(at(26, 12))
        repeat(2) { anna.done() }
        anna.sync()
        bernd.sync()
        repeat(2) { assertInstanceOf(TransitionResult.Ok::class.java, anna.engine.reopen(anna.last().id)) }
        assertEquals(at(26, 18), anna.open().dueAt)
        anna.sync()
        bernd.sync()
        assertEquals(at(26, 18), bernd.open().dueAt)
        assertNull(bernd.repo.lastResolved(bernd.id))
    }

    // KRITISCH: what the other one did is not taken back by one's own undo.
    @Test
    fun `both did it, one takes back - it stays done`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        bernd.done()
        bernd.sync()
        anna.done()
        anna.sync()
        assertInstanceOf(TransitionResult.Ok::class.java, bernd.engine.reopen(bernd.last().id))
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        anna.sync()
        assertEquals(Resolution.GOAL, anna.last().resolution)
    }

    @Test
    fun `after done counts from the shared completion on both phones`() = runTest {
        share(reminder(Schedule.AfterDone(14, LocalTime.of(9, 0), firstOn = LocalDateTime.of(2026, 10, 27, 0, 0).toLocalDate())))
        time(at(27, 20))
        anna.done()
        anna.sync()
        time(at(28, 8))
        bernd.sync()
        assertEquals(at(10, 9, month = 11), anna.open().dueAt)
        assertEquals(at(10, 9, month = 11), bernd.open().dueAt)
    }

    // The termins drifted apart: Bernd missed the day before Anna did it.
    @Test
    fun `after done closes a later occurrence that would not be due yet`() = runTest {
        share(reminder(Schedule.AfterDone(14, LocalTime.of(9, 0), firstOn = LocalDateTime.of(2026, 10, 26, 0, 0).toLocalDate())))
        time(at(26, 20))
        anna.done()
        time(at(27, 10))
        assertEquals(at(27, 9), bernd.open().dueAt)
        anna.sync()
        bernd.sync()
        assertEquals(at(9, 9, month = 11), bernd.open().dueAt)
        // Taken back under Anna's termin, not the own one.
        assertEquals(LocalDateTime.of(2026, 10, 26, 9, 0), Shared.terminOf(bernd.repo.events(bernd.last().id).last().detail))
        // A longer interval later does not count the old completion again.
        anna.edit { it.copy(schedule = Schedule.AfterDone(30, LocalTime.of(9, 0))) }
        anna.sync()
        bernd.sync()
        assertEquals(at(25, 9, month = 11), bernd.open().dueAt)
        assertEquals(1, bernd.repo.recentResolved(bernd.id, 9).count { it.resolution == Resolution.BY_OTHER })
    }

    @Test
    fun `a deadline is done for both although their windows ring at different times`() = runTest {
        val week = java.time.DayOfWeek.entries.toSet()
        share(reminder(Schedule.Deadline(LocalDateTime.of(2026, 10, 30, 12, 0), week, LocalTime.of(9, 0), LocalTime.of(17, 0), 60)))
        time(at(27, 10, 30))
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        assertNull(bernd.repo.openOccurrence(bernd.id))
    }

    // KRITISCH: moving a done deadline must not report the old one as taken back.
    @Test
    fun `a done deadline or one-off that is moved is new for both`() = runTest {
        val week = java.time.DayOfWeek.entries.toSet()
        val first = Schedule.Deadline(LocalDateTime.of(2026, 10, 30, 12, 0), week, LocalTime.of(9, 0), LocalTime.of(17, 0), 60)
        for ((old, new) in listOf(
            first to first.copy(due = LocalDateTime.of(2026, 10, 29, 12, 0)),
            Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0)) to Schedule.Once(LocalDateTime.of(2026, 10, 29, 12, 0)),
        )) {
            log.done.clear()
            anna.base = null
            share(reminder(old))
            anna.done()
            anna.sync()
            bernd.sync()
            anna.edit { it.copy(schedule = new) }
            anna.sync()
            assertTrue(log.done.values.all { it.second != null })
            bernd.sync()
            assertEquals(new, bernd.reminder().schedule)
            assertTrue(bernd.open().isOpen)
        }
    }

    // KRITISCH: under the same deadline it stays done, whoever did it; only its windows are new.
    @Test
    fun `other windows for a done deadline ring for nobody`() = runTest {
        val week = java.time.DayOfWeek.entries.toSet()
        val old = Schedule.Deadline(LocalDateTime.of(2026, 10, 30, 12, 0), week, LocalTime.of(9, 0), LocalTime.of(17, 0), 60)
        share(reminder(old))
        anna.done()
        anna.sync()
        val new = old.copy(until = LocalTime.of(18, 0))
        bernd.edit { it.copy(schedule = new) }
        repeat(2) { listOf(bernd, anna).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) {
            assertEquals(new, p.reminder().schedule)
            assertNull(p.repo.openOccurrence(p.id))
        }
        // Not done yet it starts anew in the new windows on both phones.
        val next = new.copy(due = LocalDateTime.of(2026, 10, 31, 12, 0))
        anna.edit { it.copy(schedule = next) }
        listOf(anna, bernd).forEach { it.sync() }
        bernd.edit { it.copy(schedule = next.copy(until = LocalTime.of(16, 0))) }
        repeat(2) { listOf(bernd, anna).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) assertTrue(p.open().isOpen)
    }

    // KRITISCH: only what both have to do is shared; how hard the app pushes stays personal.
    @Test
    fun `title, why, schedule and points follow, personal settings stay`() = runTest {
        share(list.copy(why = "Gäste")) { it.copy(strictness = com.avlreminder.core.model.Strictness.STRICT, proof = ProofSpec.PHOTO, goal = "alles", postponeLimit = 1) }
        val own = bernd.reminder()
        assertEquals(listOf("Küche", "Bad", "Flur"), own.checklist.map { it.title })
        assertEquals("Gäste", own.why)
        anna.edit { r ->
            r.copy(title = "Putzen", why = null, schedule = Schedule.Daily(LocalTime.of(19, 0)), checklist = listOf(r.checklist[1], r.checklist[0].copy(title = "Küche und Herd"), ChecklistItem(title = "Balkon")))
        }
        anna.sync()
        bernd.sync()
        val now = bernd.reminder()
        assertEquals(
            own.copy(title = "Putzen", why = null, schedule = Schedule.Daily(LocalTime.of(19, 0)), checklist = now.checklist), now,
        )
        assertEquals(listOf("Bad", "Küche und Herd", "Balkon"), now.checklist.map { it.title })
        // Kept points keep their id and so their progress.
        assertEquals(own.checklist[0].id, now.checklist[1].id)
        assertEquals(at(26, 19), bernd.open().dueAt)
        assertEquals(anna.reminder().checklist.map { it.sharedId }, now.checklist.map { it.sharedId })
    }

    @Test
    fun `changes on both phones without network come together`() = runTest {
        share(list)
        anna.edit { it.copy(title = "Putzen") }
        bernd.edit { it.copy(why = "Gäste") }
        anna.sync()
        bernd.sync()
        anna.sync()
        for (p in listOf(anna, bernd)) assertEquals("Putzen" to "Gäste", p.reminder().let { it.title to it.why })
    }

    @Test
    fun `a schedule that does not fit the own weekly goal drops the goal`() = runTest {
        share(daily) { it.copy(weeklyGoal = WeeklyGoal(3, 4, 1)) }
        anna.edit { it.copy(schedule = Schedule.AfterDone(7, LocalTime.of(18, 0))) }
        anna.sync()
        assertEquals(SharedOutcome.APPLIED, bernd.sync())
        assertEquals(Schedule.AfterDone(7, LocalTime.of(18, 0)), bernd.reminder().schedule)
        assertNull(bernd.reminder().weeklyGoal)
    }

    @Test
    fun `points done come together, the last one completes the list`() = runTest {
        share(list)
        time(at(26, 18, 5))
        anna.act(Action.CheckItem(anna.reminder().checklist[0].id))
        anna.sync()
        bernd.sync()
        assertEquals(listOf(bernd.reminder().checklist[0].id), bernd.engine.itemsDone(bernd.open().id).map { it.itemId })
        // Both do the rest without knowing of each other.
        anna.act(Action.CheckItem(anna.reminder().checklist[1].id))
        bernd.act(Action.CheckItem(bernd.reminder().checklist[2].id))
        anna.sync()
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        anna.sync()
        assertEquals(at(27, 18), anna.open().dueAt)
        assertEquals(at(27, 18), bernd.open().dueAt)
    }

    @Test
    fun `completing the rest and taking it back also sets back the points`() = runTest {
        share(list)
        time(at(26, 18, 5))
        bernd.act(Action.CheckItem(bernd.reminder().checklist[0].id))
        bernd.sync()
        time(at(26, 18, 10))
        anna.sync()
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(3, bernd.repo.itemsDone(bernd.last().id).size)
        assertInstanceOf(TransitionResult.Ok::class.java, anna.engine.reopen(anna.last().id))
        anna.sync()
        bernd.sync()
        assertEquals(listOf(bernd.reminder().checklist[0].id), bernd.engine.itemsDone(bernd.open().id).map { it.itemId })
    }

    // KRITISCH (7.11 D7): nothing ends a running session from outside; it follows afterwards.
    @Test
    fun `a running session and an open proof screen are not closed`() = runTest {
        share(daily) { it.copy(session = SessionSpec(), proof = ProofSpec(ProofKind.EVIDENCE, textMinChars = 3)) }
        time(at(26, 18, 5))
        bernd.engine.start(bernd.open().id)
        anna.done()
        anna.edit { it.copy(title = "Neu", schedule = Schedule.Daily(LocalTime.of(20, 0))) }
        anna.sync()
        assertEquals(SharedOutcome.PARTLY, bernd.sync())
        assertEquals(SharedOutcome.PARTLY, bernd.stored)
        assertTrue(bernd.open().isRunning)
        assertEquals("Neu" to Schedule.Daily(LocalTime.of(18, 0)), bernd.reminder().let { it.title to it.schedule })
        bernd.act(Action.Complete(minimumOnly = false, evidence = Evidence(text = "fertig")))
        assertEquals(SharedOutcome.APPLIED, bernd.sync())
        assertEquals(Resolution.GOAL, bernd.last().resolution)
        assertEquals(Schedule.Daily(LocalTime.of(20, 0)), bernd.reminder().schedule)

        time(at(27, 20, 1))
        bernd.engine.startProof(bernd.open().id)
        anna.done()
        anna.sync()
        assertEquals(SharedOutcome.PARTLY, bernd.sync())
        assertTrue(bernd.open().isOpen)
        time(at(27, 20, 30))
        assertEquals(SharedOutcome.APPLIED, bernd.sync())
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
    }

    // KRITISCH: what the person did between sending and taking over must not get lost.
    @Test
    fun `changed meanwhile nothing is taken over`() = runTest {
        share(daily)
        anna.edit { it.copy(title = "Von Anna") }
        anna.sync()
        val sent = bernd.engine.shared(bernd.id)!!.state
        bernd.edit { it.copy(why = "Von Bernd") }
        var stored = false
        assertEquals(SharedOutcome.CHANGED, bernd.engine.applyShared(bernd.id, sent, log.remote(bernd)) { _, _ -> stored = true })
        assertFalse(stored)
        assertEquals("Von Bernd", bernd.reminder().why)
        assertEquals("Katzenbrunnen", bernd.reminder().title)
        assertEquals(SharedOutcome.GONE, bernd.engine.applyShared(999, sent, log.remote(bernd)))
    }

    @Test
    fun `a paused reminder stays paused but knows what is done`() = runTest {
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 27, 12, 0))))
        bernd.engine.setActive(bernd.id, false)
        anna.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 28, 12, 0))) }
        anna.sync()
        bernd.sync()
        assertFalse(bernd.reminder().active)
        assertEquals(at(28, 12), bernd.open().dueAt)
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        assertTrue(bernd.sim.alarms.set.isEmpty())
    }

    // KRITISCH: moved into the past and done while this phone was offline: it does not ring for that.
    @Test
    fun `moved and done while offline does not ring`() = runTest {
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))))
        anna.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 26, 12, 0))) }
        time(at(26, 12, 5))
        anna.done()
        anna.sync()
        bernd.sync()
        assertTrue(bernd.sim.rings.isEmpty())
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
    }

    @Test
    fun `a preparation task done by the other solves the blocker`() = runTest {
        val main = bernd.sim.create(daily.copy(title = "Laufen"))
        val blocker = bernd.engine.addBlocker(main, "Schuhe", BlockerOrigin.ASKED)
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 27, 12, 0)))) { it.copy(prepFor = main) }
        bernd.repo.saveBlocker(bernd.repo.blocker(blocker)!!.copy(taskReminderId = bernd.id))
        anna.done()
        anna.sync()
        bernd.sync()
        assertFalse(bernd.repo.blocker(blocker)!!.isOpen)
        assertInstanceOf(TransitionResult.Ok::class.java, anna.engine.reopen(anna.last().id))
        anna.sync()
        bernd.sync()
        assertTrue(bernd.repo.blocker(blocker)!!.isOpen)
    }

    // KRITISCH: a phone whose clock is ahead must not put the completion into the future.
    @Test
    fun `a clock that is ahead or behind keeps the order`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        bernd.done()
        log.done[LocalDateTime.of(2026, 10, 27, 18, 0)] = anna to SharedDone(at(27, 9))
        log.done[LocalDateTime.of(2026, 10, 28, 18, 0)] = anna to SharedDone(at(26, 9))
        bernd.sync()
        assertEquals(at(29, 18), bernd.open().dueAt)
        assertEquals(at(28, 18), bernd.last().dueAt)
        assertTrue(bernd.last().resolvedAt!! < at(26, 18, 6))
    }

    // KRITISCH: "Nach Erledigung" counts from the completion. One that is still to come must not
    // close one termin after the other.
    @Test
    fun `a completion a little ahead over midnight counts once its time has come`() = runTest {
        share(reminder(Schedule.AfterDone(3, LocalTime.of(9, 0))))
        time(at(26, 23, 58))
        log.done[LocalDateTime.of(2026, 10, 26, 9, 0)] = anna to SharedDone(at(27, 0, 1))
        val before = bernd.open().id
        assertEquals(SharedOutcome.PARTLY, bernd.sync())
        assertEquals(before, bernd.open().id)
        time(at(27, 0, 5))
        repeat(2) { assertEquals(SharedOutcome.APPLIED, bernd.sync()) }
        assertEquals(before, bernd.last().id)
        assertEquals(at(30, 9), bernd.open().dueAt)
    }

    @Test
    fun `a completion in the far future changes nothing`() = runTest {
        share(reminder(Schedule.AfterDone(3, LocalTime.of(9, 0))))
        log.done[LocalDateTime.of(2026, 10, 20, 9, 0)] = anna to SharedDone(Instant.parse("2100-01-01T00:00:00Z"))
        val before = bernd.open()
        assertEquals(SharedOutcome.APPLIED, bernd.sync())
        assertEquals(before, bernd.open())
    }

    @Test
    fun `several a day the points run over the times on both phones`() = runTest {
        share(list.copy(schedule = Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(13, 0), LocalTime.of(19, 0)))))
        time(at(26, 8, 5))
        anna.act(Action.CheckItem(anna.reminder().checklist[0].id))
        anna.sync()
        bernd.sync()
        assertEquals(at(26, 13), bernd.open().dueAt)
        assertEquals(setOf(bernd.reminder().checklist[0].id), bernd.engine.limits(bernd.reminder(), bernd.open()).itemsDone.keys)
    }

    @Test
    fun `only the first sharing sets the first day`() = runTest {
        share(reminder(Schedule.AfterDone(3, LocalTime.of(9, 0))))
        // Never done: one interval after creation, for both the same day.
        assertEquals(at(29, 9), bernd.open().dueAt)
        assertEquals(java.time.LocalDate.of(2026, 10, 29), (bernd.reminder().schedule as Schedule.AfterDone).firstOn)
        assertEquals(ZONE, bernd.sim.clock.zone)
    }
}
