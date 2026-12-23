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
import com.avlreminder.core.model.Termin
import com.avlreminder.core.model.WeeklyGoal
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Escalation
import com.avlreminder.core.rules.Evidence
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedChange
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedItem
import com.avlreminder.core.rules.SharedLocal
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
import java.time.LocalDate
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
        var round: Termin.Round? = null

        /** Everybody writes only their own field (E-B3e-1); null: taken back. */
        val done = mutableMapOf<Pair<Phone, Termin>, SharedDone?>()
        val itemsDone = mutableMapOf<Triple<Phone, Termin, String>, Instant>()
        var from: Termin.Slot? = null

        /** Everything in order, with who sent it; the number is the place. */
        private val all = mutableListOf<Pair<Phone, SharedChange>>()
        val number get() = all.size

        /** What [from] sent after [number]: the log knows it, whether or not the answer arrived (E-B3e-4). */
        fun sentBy(from: Phone, number: Int) = all.drop(number).filter { it.first === from }.map { it.second }

        fun clear() {
            all.clear()
            from = null
            title = ""
            why = ""
            schedule = null
            round = null
            items.clear()
            done.clear()
            itemsDone.clear()
        }

        fun add(from: Phone, c: SharedChange) {
            all += from to c
            when (c) {
                is SharedChange.Title -> title = c.text
                is SharedChange.Why -> why = c.text.orEmpty()
                is SharedChange.Takt -> {
                    schedule = c.schedule
                    round = c.round
                    this.from = c.from
                }
                is SharedChange.Item -> items[c.item.id] = c.position to c.item.title
                is SharedChange.ItemGone -> items -= c.id
                is SharedChange.Done -> done[from to c.termin] = c.done
                is SharedChange.NotDone -> done[from to c.termin] = null
                is SharedChange.ItemDone -> itemsDone[Triple(from, c.termin, c.id)] = c.at
                is SharedChange.ItemNotDone -> itemsDone -= Triple(from, c.termin, c.id)
            }
        }

        fun remote(self: Phone) = SharedRemote(
            title, why, schedule,
            items.entries.sortedBy { it.value.first }.map { SharedItem(it.key, it.value.second) },
            done = done.filter { (k, v) -> k.first != self && v != null }.map { (k, v) -> k.second to v!! }.toMap(),
            cleared = done.filter { (k, v) -> k.first != self && v == null }.keys.map { it.second }.toSet(),
            itemsDone = itemsDone.entries.filter { it.key.first != self }.groupBy({ it.key.second }) { it.key.third to it.value }.mapValues { it.value.toMap() },
            round = round, from = from,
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

        /** So far this phone has read the log. */
        var number = 0

        /**
         * Sends what changed; the network breaks before the rest comes. [lost]: the answers to the
         * first so many changes do not arrive either, the others never leave.
         */
        suspend fun send(lost: Int? = null): SharedLocal {
            val local = engine.prepareShared(id, first = base == null) { "p${++ids}" }!!
            val changes = Shared.changes(Shared.sent(base ?: Shared.beginning(local), log.sentBy(this, number)), local)
            (if (lost == null) changes else changes.take(lost)).forEach { log.add(this, it) }
            base = if (lost == null) local.state else base ?: Shared.beginning(local)
            return local
        }

        /** One comparison: send what changed, take over the rest. */
        suspend fun sync(): SharedOutcome {
            val local = send()
            return engine.applyShared(id, local.state, log.remote(this)) { l, outcome ->
                base = l.state
                stored = outcome
                number = log.number
            }.also { sim.checkInvariants() }
        }

        suspend fun open(): Occurrence = repo.openOccurrence(id)!!
        suspend fun last(): Occurrence = repo.lastResolved(id)!!
        suspend fun reminder(): Reminder = repo.reminder(id)!!
        suspend fun done(minimum: Boolean = false) = act(Action.Complete(minimumOnly = minimum))
        suspend fun tick(point: Int) = act(Action.CheckItem(reminder().checklist[point].id))
        suspend fun undo() = assertInstanceOf(TransitionResult.Ok::class.java, engine.reopen(last().id))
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
    private suspend fun share(reminder: Reminder, a: Phone = anna, b: Phone = bernd, own: (Reminder) -> Reminder = { it }) {
        a.id = a.sim.create(reminder)
        share(a, b, own)
    }

    /** As above, for the reminder [a] has already. */
    private suspend fun share(a: Phone, b: Phone, own: (Reminder) -> Reminder = { it }) {
        a.sync()
        val invitation = log.remote(b)
        val new = own(
            reminder(invitation.schedule!!, created = b.sim.clock.now).copy(
                title = invitation.title!!, why = invitation.why!!.ifEmpty { null },
                checklist = invitation.items.map { ChecklistItem(title = it.title, sharedId = it.id) },
            ),
        )
        assertInstanceOf(SaveResult.Saved::class.java, b.engine.acceptShared(new, invitation.round ?: invitation.from) { b.id = it })
        b.base = b.engine.shared(b.id)!!.state
        b.number = 0
        b.sync()
    }

    private fun slot(day: Int, number: Int = 1) = Termin.Slot(LocalDate.of(2026, 10, day), number)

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
        assertEquals(anna, log.done.keys.single().first)
    }

    @Test
    fun `the minimum closes it too, skipping and missing do not`() = runTest {
        share(daily.copy(minimum = "kurz"))
        time(at(26, 18, 5))
        anna.done(minimum = true)
        anna.sync()
        assertTrue(log.done.values.single()!!.minimum)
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

    // KRITISCH: reminders from before schema 15 have occurrences without a name. The open one gets it
    // when it is shared, so it closes like any other; the older ones stay out of the comparison.
    @Test
    fun `an occurrence from before the names is shared too`() = runTest {
        for (schedule in listOf(daily.schedule, Schedule.Once(LocalDateTime.of(2026, 10, 27, 18, 0)), Schedule.AfterDone(1, LocalTime.of(18, 0)))) {
            log.clear()
            val (a, b) = Phone(at(26, 7)) to Phone(at(26, 19))
            a.id = a.sim.create(daily.copy(schedule = schedule))
            a.sim.runUntil(at(26, 19))
            if (schedule !is Schedule.Once) a.done()
            (listOf(a.open()) + a.repo.recentResolved(a.id, 9)).forEach { a.repo.saveOccurrence(it.copy(termin = null)) }
            share(a, b)
            assertEquals(a.open().termin, b.open().termin, "$schedule")
            assertTrue(log.done.isEmpty(), "$schedule: nothing from before")
            listOf(a, b).forEach { it.sim.runUntil(at(27, 18, 5)) }
            val open = a.open().id
            b.done()
            b.sync()
            a.sync()
            assertEquals(Resolution.BY_OTHER, a.repo.occurrence(open)!!.resolution, "$schedule")
        }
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
        assertNull(log.done.values.single())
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
        assertEquals(slot(26), Shared.terminOf(bernd.repo.events(bernd.last().id).last().detail))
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
            log.round = null
            anna.base = null
            share(reminder(old))
            anna.done()
            anna.sync()
            bernd.sync()
            anna.edit { it.copy(schedule = new) }
            anna.sync()
            assertTrue(log.done.values.all { it != null })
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
        bernd.tick(2)
        time(at(26, 18, 10))
        anna.tick(1)
        anna.sync()
        // KRITISCH: Bernd's last point came earlier, so it is Anna's; her phone may stay offline now.
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        anna.sync()
        assertEquals(Resolution.GOAL, anna.last().resolution)
        assertEquals(at(27, 18), anna.open().dueAt)
        assertEquals(at(27, 18), bernd.open().dueAt)
    }

    // KRITISCH: her own completion comes about only while taking over; it still has to go out.
    @Test
    fun `the last tick is the own completion, is sent and can be taken back`() = runTest {
        share(list)
        time(at(26, 18, 5))
        bernd.tick(0)
        bernd.tick(1)
        time(at(26, 18, 10))
        anna.tick(2)
        bernd.sync()
        anna.sync()
        assertEquals(Resolution.GOAL to at(26, 18, 10), anna.last().let { it.resolution to it.resolvedAt })
        assertTrue(log.done.isEmpty())
        anna.sync()
        assertEquals(anna to slot(26), log.done.keys.single())
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)

        // Only her own point is open again, for both.
        anna.undo()
        repeat(2) { listOf(anna, bernd).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) {
            assertEquals(slot(26), p.open().termin)
            assertEquals(p.reminder().checklist.take(2).map { it.id }, p.engine.itemsDone(p.open().id).map { it.itemId })
        }
        assertEquals(listOf(true, true), anna.engine.itemsDone(anna.open().id).map { it.byOther })
    }

    @Test
    fun `the last tick without its proof is not a goal`() = runTest {
        share(list.copy(proof = ProofSpec(ProofKind.EVIDENCE, textMinChars = 3)))
        time(at(26, 18, 5))
        bernd.tick(0)
        bernd.tick(1)
        bernd.sync()
        time(at(26, 18, 10))
        anna.act(Action.CheckItem(anna.reminder().checklist[2].id))
        anna.sync()
        assertEquals(Resolution.NO_PROOF, anna.last().resolution)
    }

    // Closed here by the last tick alone, before her completion ever reached the log.
    @Test
    fun `a last tick taken back before the completion was sent opens the list again`() = runTest {
        share(list)
        time(at(26, 18, 5))
        bernd.tick(0)
        bernd.tick(1)
        bernd.sync()
        time(at(26, 18, 10))
        log.itemsDone[Triple(anna, slot(26), bernd.reminder().checklist[2].sharedId!!)] = at(26, 18, 10)
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        assertTrue(log.done.isEmpty())
        bernd.sync()
        assertEquals(slot(27), bernd.open().termin)
        log.itemsDone.keys.removeAll { it.first == anna }
        bernd.sync()
        assertEquals(slot(26), bernd.open().termin)
        assertEquals(2, bernd.engine.itemsDone(bernd.open().id).size)
    }

    // KRITISCH (F1): only who ticked a point takes it back.
    @Test
    fun `ticked by both a point stays done until both took it back`() = runTest {
        share(list)
        time(at(26, 18, 5))
        anna.tick(0)
        bernd.tick(0)
        repeat(2) { listOf(anna, bernd).forEach { it.sync() } }
        val point = bernd.reminder().checklist[0].id
        assertEquals(listOf(false), bernd.engine.itemsDone(bernd.open().id).map { it.byOther })
        anna.repo.deleteItemDone(anna.open().id, anna.reminder().checklist[0].id)
        listOf(anna, bernd, anna).forEach { it.sync() }
        assertEquals(listOf(point to false), bernd.engine.itemsDone(bernd.open().id).map { it.itemId to it.byOther })
        assertEquals(listOf(true), anna.engine.itemsDone(anna.open().id).map { it.byOther })
        assertEquals(setOf(point), bernd.engine.alarmView(bernd.open().id)!!.done)
        assertEquals(emptySet<Long>(), bernd.engine.alarmView(bernd.open().id)!!.doneByOther)
        assertEquals(1, anna.engine.alarmView(anna.open().id)!!.doneByOther.size)
        bernd.repo.deleteItemDone(bernd.open().id, point)
        listOf(bernd, anna).forEach { it.sync() }
        for (p in listOf(anna, bernd)) assertTrue(p.engine.itemsDone(p.open().id).isEmpty())
    }

    // KRITISCH: the other person's points are no achievement of this one.
    @Test
    fun `a session without an answer is missed although the other person ticked something`() = runTest {
        share(list) { it.copy(session = SessionSpec()) }
        time(at(26, 18, 5))
        bernd.engine.start(bernd.open().id)
        anna.tick(0)
        anna.sync()
        // Taken over only before the start; so once more, now with the point in it.
        bernd.repo.addItemDone(com.avlreminder.core.model.ItemDone(occurrenceId = bernd.open().id, itemId = bernd.reminder().checklist[0].id, doneAt = at(26, 18, 4), byOther = true))
        val session = bernd.open().id
        time(at(27, 12))
        assertEquals(Resolution.MISSED, bernd.repo.occurrence(session)!!.resolution)
    }

    // --- Names instead of times (E-B3e-2) --------------------------------------------------------

    // KRITISCH: the termin of 18:00 stands, Kevin moves it to 18:30, Anna does it before she knows.
    @Test
    fun `done before the changed time arrived closes it all the same`() = runTest {
        share(daily)
        time(at(26, 17, 55))
        bernd.edit { it.copy(schedule = Schedule.Daily(LocalTime.of(18, 30))) }
        bernd.sync()
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        time(at(26, 23))
        assertTrue(bernd.sim.rings.isEmpty())
        for (p in listOf(anna, bernd)) assertEquals(at(27, 18, 30), p.open().dueAt)
    }

    // KRITISCH: moved and moved back, it is not the one that was done.
    @Test
    fun `a done deadline or one-off moved away and back is open again`() = runTest {
        val week = java.time.DayOfWeek.entries.toSet()
        val deadline = Schedule.Deadline(LocalDateTime.of(2026, 10, 30, 12, 0), week, LocalTime.of(9, 0), LocalTime.of(17, 0), 60)
        for ((old, new) in listOf(
            deadline to deadline.copy(due = LocalDateTime.of(2026, 10, 31, 12, 0)),
            Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0)) to Schedule.Once(LocalDateTime.of(2026, 10, 31, 12, 0)),
        )) {
            log.done.clear()
            log.round = null
            anna.base = null
            share(reminder(old))
            assertEquals(Termin.Round(1), bernd.open().termin)
            anna.done()
            listOf(anna, bernd).forEach { it.sync() }
            for (schedule in listOf(new, old)) {
                bernd.edit { it.copy(schedule = schedule) }
                listOf(bernd, anna, bernd).forEach { it.sync() }
            }
            for (p in listOf(anna, bernd)) {
                assertEquals(old, p.reminder().schedule)
                // Set anew once; moved back while it was open it keeps its round.
                assertEquals(Termin.Round(2), p.open().termin)
            }
        }
    }

    @Test
    fun `set anew for the same time by the other person it begins again`() = runTest {
        val friday = Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))
        share(reminder(friday))
        val first = anna.open().id
        bernd.done()
        bernd.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 31, 12, 0))) }
        bernd.edit { it.copy(schedule = friday) }
        bernd.sync()
        anna.sync()
        assertEquals(Resolution.BY_OTHER, anna.repo.occurrence(first)!!.resolution)
        assertEquals(Termin.Round(2) to at(30, 12), anna.open().let { it.termin to it.dueAt })
    }

    // KRITISCH: the second round is gone with the undo of the first one; both are taken back there too.
    @Test
    fun `two rounds taken back are open for both`() = runTest {
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))))
        anna.done()
        anna.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 31, 12, 0))) }
        anna.done()
        listOf(anna, bernd).forEach { it.sync() }
        repeat(2) { anna.undo() }
        listOf(anna, bernd).forEach { it.sync() }
        assertTrue(log.done.values.all { it == null })
        for (p in listOf(anna, bernd)) assertEquals(Termin.Round(1), p.open().termin)
    }

    // KRITISCH: moved there while it was open, done here: the same round, it must not ring again.
    @Test
    fun `done here and moved there at the same time it stays done for both`() = runTest {
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))))
        anna.done()
        bernd.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 31, 12, 0))) }
        repeat(2) { listOf(bernd, anna).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) assertNull(p.repo.openOccurrence(p.id))
        assertEquals(Resolution.GOAL, anna.last().resolution)
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
    }

    // The change to the old round is sent last; without the rule it would undo the new one.
    @Test
    fun `the newer round wins over a later change to the old one`() = runTest {
        val next = Schedule.Once(LocalDateTime.of(2026, 11, 6, 12, 0))
        share(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 30, 12, 0))))
        anna.done()
        anna.edit { it.copy(schedule = next) }
        bernd.edit { it.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 31, 12, 0))) }
        anna.sync()
        bernd.send()
        repeat(2) { listOf(anna, bernd).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) assertEquals(next to Termin.Round(2), p.reminder().schedule to p.open().termin)
    }

    @Test
    fun `with several times a day the place counts, not the time`() = runTest {
        share(reminder(Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(18, 0)))))
        time(at(26, 8, 5))
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(slot(26, 2), bernd.open().termin)
        bernd.edit { it.copy(schedule = Schedule.Daily(listOf(LocalTime.of(9, 0), LocalTime.of(20, 0)))) }
        bernd.sync()
        time(at(26, 17))
        anna.sync()
        anna.done()
        anna.sync()
        bernd.sync()
        time(at(26, 22))
        assertEquals(slot(27, 1) to at(27, 9), bernd.open().let { it.termin to it.dueAt })
        assertTrue(bernd.sim.rings.none { "18:00" in it || "20:00" in it })
    }

    // A changed time opens the day again (as without sharing), but not for who did it themselves.
    @Test
    fun `moved to later on the same day it comes again, unless both did it`() = runTest {
        val late = Schedule.Daily(LocalTime.of(21, 0))
        share(daily)
        time(at(26, 18, 5))
        anna.done()
        listOf(anna, bernd).forEach { it.sync() }
        anna.edit { it.copy(schedule = late) }
        repeat(2) { listOf(anna, bernd).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) assertEquals(slot(26) to at(26, 21), p.open().let { it.termin to it.currentAt })

        time(at(27, 20))
        anna.edit { it.copy(schedule = daily.schedule) }
        listOf(anna, bernd).forEach { it.sync() }
        for (p in listOf(anna, bernd)) p.done()
        val day = anna.last().termin
        listOf(anna, bernd).forEach { it.sync() }
        anna.edit { it.copy(schedule = Schedule.Daily(LocalTime.of(23, 0))) }
        repeat(2) { listOf(anna, bernd).forEach { it.sync() } }
        for (p in listOf(anna, bernd)) assertTrue((p.open().termin as Termin.Slot) > (day as Termin.Slot))
        assertEquals(Resolution.GOAL, bernd.last().resolution)
    }

    // Done in advance on the day it was made, the next one is planned for the same day again.
    @Test
    fun `after done in advance keeps the two apart`() = runTest {
        share(reminder(Schedule.AfterDone(3, LocalTime.of(9, 0))))
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        for (p in listOf(anna, bernd)) assertEquals(slot(29, 2) to at(29, 9), p.open().let { it.termin to it.dueAt })
    }

    // --- Postponed (E-B3e-3) ----------------------------------------------------------------------

    // KRITISCH: postponed to tomorrow, and tomorrow the other person does it.
    @Test
    fun `postponed here, the other person's termin of that day closes both`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        bernd.act(Action.Postpone(at(27, 19)))
        time(at(27, 0, 30))
        assertEquals(slot(27), anna.open().termin)
        time(at(27, 12))
        anna.done()
        anna.sync()
        bernd.sync()
        assertEquals(slot(28), bernd.open().termin)
        assertEquals(2, bernd.repo.recentResolved(bernd.id, 9).count { it.resolution == Resolution.BY_OTHER })
        // Taken back both are open again, first the postponed one.
        anna.undo()
        listOf(anna, bernd).forEach { it.sync() }
        assertEquals(slot(26), bernd.open().termin)
        anna.done()
        listOf(anna, bernd).forEach { it.sync() }
        time(at(27, 23))
        assertTrue(bernd.sim.rings.none { it.startsWith("Di") }, "${bernd.sim.rings}")
    }

    @Test
    fun `postponed there and done while this one rings, it is done for both`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        anna.act(Action.Postpone(at(27, 18, 30)))
        time(at(27, 19))
        assertEquals(slot(27), bernd.open().termin)
        val ringing = bernd.open().id
        assertTrue(ringing in bernd.sim.showing)
        anna.done()
        anna.sync()
        bernd.sync()
        assertFalse(ringing in bernd.sim.showing)
        assertEquals(slot(26), Shared.terminOf(bernd.repo.events(ringing).last { it.type == com.avlreminder.core.model.EventType.COMPLETED }.detail))
        for (p in listOf(anna, bernd)) assertEquals(slot(28), p.open().termin)
    }

    // --- What counts as sent (E-B3e-4, E-B3e-5) ------------------------------------------------------

    // KRITISCH: it arrived, only the answer was lost. Taken back before the next comparison, the
    // other phone must learn that too.
    @Test
    fun `taken back after a lost answer it is open for both again`() = runTest {
        share(daily)
        time(at(26, 18, 5))
        anna.done()
        anna.send(lost = 1)
        bernd.sync()
        assertEquals(Resolution.BY_OTHER, bernd.last().resolution)
        anna.undo()
        listOf(anna, bernd).forEach { it.sync() }
        for (p in listOf(anna, bernd)) assertEquals(slot(26), p.open().termin)
    }

    // The same for a text: the lost one must not be sent again over the newer one from over there.
    @Test
    fun `what arrived without an answer does not overwrite what came after it`() = runTest {
        share(daily)
        anna.edit { it.copy(title = "Von Anna") }
        anna.send(lost = 1)
        bernd.sync()
        bernd.edit { it.copy(title = "Von Bernd") }
        listOf(bernd, anna, bernd).forEach { it.sync() }
        for (p in listOf(anna, bernd)) assertEquals("Von Bernd", p.reminder().title)
    }

    // KRITISCH: moved to a time that has passed, the termin taken back is gone on this phone.
    @Test
    fun `taken back and moved to a time already past, the other phone learns it`() = runTest {
        share(daily)
        time(at(26, 12))
        anna.done()
        listOf(anna, bernd).forEach { it.sync() }
        anna.undo()
        anna.edit { it.copy(schedule = Schedule.Daily(LocalTime.of(9, 0))) }
        listOf(anna, bernd).forEach { it.sync() }
        assertTrue(log.done.values.all { it == null })
        assertEquals(slot(27) to at(27, 9), anna.open().let { it.termin to it.dueAt })
        // Nobody did it: here it still comes today, at the time it had.
        assertEquals(slot(26) to at(26, 18), bernd.open().let { it.termin to it.dueAt })
        assertTrue(bernd.repo.recentResolved(bernd.id, 9).isEmpty())
    }

    // KRITISCH (F3): when somebody did it before sharing stays private, and the other phone does not
    // ring for what was done already.
    @Test
    fun `shared after today's was done, the other person begins with the next one`() = runTest {
        for (schedule in listOf(daily.schedule, Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(18, 0))), Schedule.AfterDone(3, LocalTime.of(18, 0)))) {
            log.clear()
            val (a, b) = Phone(at(26, 7)) to Phone(at(26, 7))
            a.id = a.sim.create(daily.copy(schedule = schedule))
            a.done()
            share(a, b)
            assertTrue(log.done.isEmpty() && log.itemsDone.isEmpty(), "$schedule: nothing from before")
            assertEquals(a.open().let { it.termin to it.dueAt }, b.open().let { it.termin to it.dueAt }, "$schedule")
            assertTrue(b.repo.recentResolved(b.id, 9).isEmpty())
            b.done()
            listOf(b, a).forEach { it.sync() }
            assertEquals(Resolution.BY_OTHER, a.last().resolution, "$schedule")
        }
    }

    @Test
    fun `the ticks of the open termin go along, those of earlier ones do not`() = runTest {
        anna.id = anna.sim.create(list)
        anna.tick(0)
        time(at(26, 18, 5))
        anna.done()
        anna.tick(1)
        share(anna, bernd)
        assertEquals(setOf(slot(27)), log.itemsDone.keys.map { it.second }.toSet())
        assertEquals(listOf(bernd.reminder().checklist[1].id), bernd.engine.itemsDone(bernd.open().id).map { it.itemId })
    }

    // KRITISCH: the termin comes from another person's phone; far away it would silence the reminder.
    @Test
    fun `a termin years ahead is not believed`() = runTest {
        for (start in listOf(Termin.Slot(LocalDate.of(2150, 1, 1)), slot(20))) {
            val b = Phone(at(26, 7))
            b.engine.acceptShared(reminder(daily.schedule, created = b.sim.clock.now), start) { b.id = it }
            assertEquals(slot(26) to at(26, 18), b.open().let { it.termin to it.dueAt }, "$start")
        }
    }

    // --- In any order --------------------------------------------------------------------------------

    /**
     * KRITISCH: whatever two persons do and whenever their phones compare, in the end both know the
     * same. Fixed seeds: a red run names its seed and is repeatable.
     */
    @Test
    fun `in any order both phones end up the same`() = runTest {
        for (seed in 1..SEEDS) {
            val story = Story(seed)
            try {
                story.run()
            } catch (e: Throwable) {
                throw AssertionError("Startwert $seed: ${story.steps.joinToString(", ")}\n${story.state()}", e)
            }
        }
    }

    private inner class Story(seed: Int) {
        val random = kotlin.random.Random(seed)
        val steps = mutableListOf<String>()
        val a = Phone(at(26, 7))
        val b = Phone(at(26, 7))
        var now: Instant = at(26, 7)
        var timeMoved = false

        suspend fun run() {
            log.clear()
            val schedule = listOf(Schedule.Daily(LocalTime.of(18, 0)), Schedule.Once(LocalDateTime.of(2026, 10, 28, 12, 0)), Schedule.AfterDone(2, LocalTime.of(9, 0))).random(random)
            share(if (random.nextBoolean()) list.copy(schedule = schedule) else reminder(schedule), a = a, b = b)
            repeat(STEPS) { step(listOf(a, b).random(random)) }
            // The network is back: a few comparisons later nothing is left to say.
            repeat(4) { listOf(a, b).forEach { it.sync() } }
            same()
        }

        /** For a red run: every occurrence of both phones and the log. */
        suspend fun state(): String {
            val phones = listOf(a, b).flatMap { p ->
                val all = listOfNotNull(p.repo.openOccurrence(p.id)) + p.repo.recentResolved(p.id, 99)
                listOf("${name(p)} ${p.reminder().schedule}") + all.map { "    ${it.termin} due ${it.dueAt} now ${it.currentAt} ${it.state} ${it.resolution} ${it.resolvedAt}" }
            }
            return (phones + log.done.map { (k, v) -> "${name(k.first)} did ${k.second} ${v?.at}" }).joinToString("\n")
        }

        private fun name(p: Phone) = if (p === a) "A" else "B"

        private suspend fun step(p: Phone) {
            val name = name(p)
            val open = p.repo.openOccurrence(p.id)
            val points = open?.let { o -> p.engine.itemsDone(o.id).map { it.itemId } }.orEmpty()
            when (random.nextInt(11)) {
                0 -> if (open != null) p.done().also { steps += "$name fertig ${open.termin}" }
                1 -> p.repo.lastResolved(p.id)?.let { steps += "$name zurück ${it.termin} ${p.engine.reopen(it.id) is TransitionResult.Ok}" }
                2, 3 -> p.reminder().checklist.filter { it.id !in points }.randomOrNull(random)?.takeIf { open != null }?.let {
                    p.act(Action.CheckItem(it.id))
                    steps += "$name hakt ${it.title} ${open?.termin}"
                }
                4 -> {
                    val new = when (val s = p.reminder().schedule) {
                        is Schedule.Daily -> Schedule.Daily(LocalTime.of(random.nextInt(8, 23), 0)).also { timeMoved = true }
                        is Schedule.Once -> s.copy(at = now.atZone(ZONE).toLocalDate().plusDays(random.nextLong(1, 4)).atTime(12, 0))
                        else -> s
                    }
                    p.edit { it.copy(schedule = new) }
                    steps += "$name $new"
                }
                5 -> {
                    now = now.plusSeconds(random.nextLong(1, 9) * 3600 + 60)
                    listOf(a, b).forEach { it.sim.runUntil(now) }
                    steps += "$now"
                }
                9 -> if (open != null && open.state != OccurrenceState.PLANNED && p.reminder().schedule !is Schedule.Once) {
                    p.act(Action.Postpone(now.atZone(ZONE).toLocalDate().plusDays(1).atTime(19, 0).atZone(ZONE).toInstant()))
                    timeMoved = true
                    steps += "$name verschiebt ${open.termin}"
                }
                6 -> p.send().also { steps += "$name sendet" }
                10 -> random.nextInt(4).let { n -> p.send(lost = n).also { steps += "$name sendet $n ohne Antwort" } }
                else -> p.sync().also { steps += "$name gleicht ab" }
            }
            // Never the same instant twice.
            now = now.plusSeconds(7)
            listOf(a, b).forEach { it.sim.runUntil(now) }
        }

        /** [p] knows [open] of the other phone as resolved, and resolved another one after it. */
        private suspend fun wentOn(p: Phone, open: Occurrence?): Boolean =
            p.repo.recentResolved(p.id, 99).map { it.termin }.let { open != null && open.termin in it && it.first() != open.termin }

        private suspend fun same() {
            val done = log.done.filterValues { it != null }.keys
            for (p in listOf(a, b)) {
                val local = p.engine.shared(p.id)!!
                assertTrue(Shared.changes(p.base, local).isEmpty(), "still something to send")
                assertEquals(done.filter { it.first === p }.map { it.second }.toSet(), local.state.done.keys, "own completions")
                // KRITISCH: what somebody did does not ring any more, and nothing is done that nobody did.
                assertFalse(done.any { it.second == local.open }, "open although done: ${local.open}")
                // After the end of its day nothing opens again (7.31), also if it was taken back over there.
                fun over(o: Occurrence) = Escalation.missedAt(o.currentAt, ZONE, p.sim.settings) <= now.plusSeconds(600)
                p.repo.lastResolved(p.id)?.takeIf { it.resolution == Resolution.BY_OTHER && it.termin != local.open && !over(it) }?.let { last ->
                    val termin = Shared.terminOf(p.repo.events(last.id).last { it.type == com.avlreminder.core.model.EventType.COMPLETED }.detail)
                    // Without anybody's "Fertig" only if all points are ticked, by whomever.
                    val points = p.reminder().checklist.map { it.sharedId }
                    val ticked = log.itemsDone.keys.filter { it.second == termin }.map { it.third }
                    assertTrue(done.any { it.second == termin && it.first !== p } || (points.isNotEmpty() && ticked.containsAll(points)), "done by nobody: $termin")
                }
            }
            assertEquals(a.reminder().schedule, b.reminder().schedule)
            val (x, y) = listOf(a, b).map { it.repo.openOccurrence(it.id) }
            // Only the last one can be taken back: who went on already keeps the earlier one closed.
            // And a time that has passed today means tomorrow, unless it rings already.
            if (a.reminder().schedule !is Schedule.AfterDone && !timeMoved && !wentOn(a, y) && !wentOn(b, x)) assertEquals(x?.termin, y?.termin, "open termin")
            if (x != null && y != null && x.termin == y.termin) {
                val (here, there) = listOf(a to x, b to y).map { (p, o) -> p.engine.itemsDone(o.id).map { d -> p.reminder().checklist.first { it.id == d.itemId }.sharedId }.toSet() }
                assertEquals(here, there, "points")
            }
        }
    }

    private companion object {
        const val SEEDS = 600
        const val STEPS = 25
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
        log.done[anna to slot(27)] = SharedDone(at(27, 9))
        log.done[anna to slot(28)] = SharedDone(at(26, 9))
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
        log.done[anna to slot(26)] = SharedDone(at(27, 0, 1))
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
        log.done[anna to slot(20)] = SharedDone(Instant.parse("2100-01-01T00:00:00Z"))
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
