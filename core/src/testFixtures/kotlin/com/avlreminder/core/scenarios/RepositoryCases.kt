package com.avlreminder.core.scenarios

import java.time.LocalDate
import com.avlreminder.core.at
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.DayTarget
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofKind
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Termin
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.ports.ReminderRepository
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Evidence
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.usecases.SaveResult
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Engine cases whose outcome depends on how the repository stores (Review-Lauf 4, E14). They run
 * in core on the fake and in app on Room, so the fake cannot drift from Room unnoticed. Each
 * case throws an [IllegalStateException] when it does not hold. 2026-10-26 is a Monday.
 */
object RepositoryCases {
    val all: List<Pair<String, suspend (Simulation<out ReminderRepository>) -> Unit>> = listOf(
        "item checked, then removed from the list, the rest completes it" to ::removedItemTakesItsProgress,
        "undone after completion, only the completing item is open again" to ::undoKeepsTheItems,
        "deleted with an open occurrence, nothing is left" to ::deleteWithOpenOccurrence,
        "saving an unknown id creates nothing, foreign item ids are new" to ::unknownIdsAreNotTakenOver,
        "a session counts in the week of its start" to ::sessionCountsInItsStartWeek,
        "moves and a counted rest count for the limit per week or month" to ::postponesCountInTheirSpan,
        "one point taken back leaves the others, and its shared id survives the form" to ::pointsKeepTheirSharedId,
        "undone, the ticks of the other person stay, and the name of the termin is kept" to ::undoKeepsTheOthersTicks,
        "the work on a stock is kept with its notes, and goes with its point" to ::stockKeepsItsWork,
        "a day goal comes back as stored, and its days keep their target" to ::dayGoalKeepsItsDays,
    )

    private fun list() = reminder().copy(
        title = "Brunnen",
        checklist = listOf(ChecklistItem(title = "Wohnzimmer"), ChecklistItem(title = "Küche"), ChecklistItem(title = "Bad")),
        proof = ProofSpec(ProofKind.EVIDENCE, textMinChars = 5),
    )

    private fun saved(result: SaveResult) = (result as SaveResult.Saved).id

    /**
     * A stock (7.13 C10): choice, promise, pieces of work and notes come back as they were stored;
     * a point removed takes its work along, "Nein danke" to splitting survives the form.
     */
    suspend fun stockKeepsItsWork(sim: Simulation<out ReminderRepository>) {
        val start = sim.clock.now
        val id = sim.create(
            reminder().copy(
                title = "Doku", session = SessionSpec(goalMinutes = 45), checklistKind = ChecklistKind.STOCK,
                checklist = listOf(ChecklistItem(title = "A"), ChecklistItem(title = "B"), ChecklistItem(title = "C")),
            ),
        )
        val stored = sim.repo.reminder(id)!!
        val (a, b, _) = stored.checklist.map { it.id }
        check(stored.isStock && stored.stockSince == start) { "stock ${stored.checklistKind} since ${stored.stockSince}" }

        sim.runUntil(at(26, 18))
        val o = sim.open(id).id
        sim.engine.startLater(o, 30, listOf(b, a))
        check(sim.open(id).let { it.startPromised && it.picked == listOf(b, a) }) { "promised ${sim.open(id)}" }
        sim.act(id, at(26, 18, 30)) { Action.Start() }
        sim.act(id, at(26, 18, 40)) { Action.Focus(a) }
        check(sim.repo.work(o).map { Triple(it.itemId, it.startedAt, it.endedAt) } == listOf(Triple(b, at(26, 18, 30), at(26, 18, 40)), Triple(a, at(26, 18, 40), null))) {
            "work ${sim.repo.work(o)}"
        }
        sim.act(id, at(26, 19, 20)) { Action.Complete(minimumOnly = false) }
        check(sim.engine.note(o, b, "weiter bei 3")) { "note refused" }
        check(sim.repo.workOfReminder(id).map { it.note } == listOf("weiter bei 3", null)) { "notes ${sim.repo.workOfReminder(id)}" }

        sim.engine.keepWhole(id, b)
        val now = sim.repo.reminder(id)!!
        saved(sim.engine.save(now.copy(checklist = now.checklist.filter { it.id != a }.map { it.copy(keepWhole = false) })))
        check(sim.repo.reminder(id)!!.checklist.first().keepWhole) { "asks to split again" }
        check(sim.repo.workOfReminder(id).map { it.itemId } == listOf(b)) { "work of the removed point kept" }
    }

    /**
     * A day goal (7.37): allowed times with and without a weekend, the target of each day, and what
     * costs a time counts for the limit of the day.
     */
    suspend fun dayGoalKeepsItsDays(sim: Simulation<out ReminderRepository>) {
        fun w(from: Int, until: Int) = TimeWindow(LocalTime.of(from, 0), LocalTime.of(until, 30))
        val goal = Schedule.DayGoal(count = 3, minimum = null, gapMinutes = 120, windows = listOf(w(7, 11), w(14, 22)), weekend = listOf(w(9, 23)), warnMinutes = 20)
        val id = sim.create(reminder(goal).copy(title = "Creme", postponeLimit = 1))
        check(sim.repo.reminder(id)!!.schedule == goal) { "schedule ${sim.repo.reminder(id)!!.schedule}" }
        check(sim.open(id).dayTarget == DayTarget(3, null)) { "target ${sim.open(id).dayTarget}" }

        sim.act(id, at(26, 9)) { Action.Complete(minimumOnly = false) }
        // From 14:00 on two times are easy, from 21:30 on only one is left: that costs the postponement of the day.
        sim.act(id, at(26, 14, 5)) { Action.Postpone(at(26, 15)) }
        sim.act(id, at(26, 15, 5)) { Action.Postpone(at(26, 21, 30)) }
        val view = sim.engine.alarmView(sim.open(id).id)!!
        check(view.postponesLeft == 0 && view.day!!.done == 1) { "left ${view.postponesLeft}, done ${view.day!!.done}" }

        val later = goal.copy(count = 2, minimum = 1, weekend = null)
        saved(sim.engine.save(sim.repo.reminder(id)!!.copy(schedule = later)))
        check(sim.repo.reminder(id)!!.schedule == later) { "schedule ${sim.repo.reminder(id)!!.schedule}" }
        // What was done today counts for the new goal, and what was shifted under the old one is planned anew.
        check(sim.repo.lastDone(id)!!.dayTarget == DayTarget(2, 1)) { "today ${sim.repo.lastDone(id)!!.dayTarget}" }
        check(sim.open(id).let { it.dayTarget == DayTarget(2, 1) && it.currentAt == at(26, 15, 5) }) { "open ${sim.open(id)}" }
    }

    /**
     * A shared reminder (design.md 18): the form knows no shared ids, saving it must not lose them
     * (the other phone would see new points); one point taken back leaves the progress of the rest.
     */
    suspend fun pointsKeepTheirSharedId(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list().copy(proof = ProofSpec(), checklist = listOf(ChecklistItem(title = "Wohnzimmer", sharedId = "w"), ChecklistItem(title = "Küche", sharedId = "k"))))
        val stored = sim.repo.reminder(id)!!
        saved(sim.engine.save(stored.copy(checklist = stored.checklist.map { it.copy(sharedId = null) } + ChecklistItem(title = "Bad"))))
        val items = sim.repo.reminder(id)!!.checklist
        check(items.map { it.sharedId } == listOf("w", "k", null)) { "shared ids ${items.map { it.sharedId }}" }

        sim.act(id, at(26, 18, 1)) { Action.CheckItem(items[0].id) }
        sim.act(id, at(26, 18, 2)) { Action.CheckItem(items[1].id) }
        val o = sim.open(id).id
        sim.repo.deleteItemDone(o, items[0].id)
        check(sim.repo.itemsDone(o).map { it.itemId } == listOf(items[1].id)) { "left ${sim.repo.itemsDone(o)}" }
    }

    /** Shared (design.md 18): undoing takes back the own ticks only; the name stays with the occurrence. */
    suspend fun undoKeepsTheOthersTicks(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list().copy(proof = ProofSpec()))
        val (a, b, _) = sim.repo.reminder(id)!!.checklist
        val o = sim.open(id)
        check(o.termin == Termin.Slot(LocalDate.of(2026, 10, 26))) { "named ${o.termin}" }
        sim.repo.addItemDone(ItemDone(occurrenceId = o.id, itemId = a.id, doneAt = at(26, 18), withProof = false, byOther = true))
        sim.repo.addItemDone(ItemDone(occurrenceId = o.id, itemId = b.id, doneAt = at(26, 18), withProof = false))
        sim.repo.deleteItemsDone(o.id, at(26, 18))
        check(sim.repo.itemsDone(o.id).map { it.itemId to it.byOther } == listOf(a.id to true)) { "left ${sim.repo.itemsDone(o.id)}" }
    }

    /**
     * The first item checked without the asked proof, then taken off the list: with it goes its
     * progress, so the other two with proof complete the occurrence as a goal, not as "no proof".
     */
    suspend fun removedItemTakesItsProgress(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list())
        val (a, b, c) = sim.repo.reminder(id)!!.checklist
        sim.act(id, at(26, 18, 1)) { Action.CheckItem(a.id) }
        val o = sim.open(id).id
        check(sim.engine.save(sim.repo.reminder(id)!!.copy(checklist = listOf(b, c))) is SaveResult.Saved)
        check(sim.repo.itemsDone(o).isEmpty()) { "progress of the removed item kept: ${sim.repo.itemsDone(o)}" }

        sim.act(id, at(26, 18, 5)) { Action.CheckItem(b.id, Evidence(text = "Küche sauber")) }
        val done = sim.act(id, at(26, 18, 6)) { Action.CheckItem(c.id, Evidence(text = "Bad sauber")) }
        check(done.state == OccurrenceState.DONE && done.resolution == Resolution.GOAL) { "completed as ${done.state} ${done.resolution}" }
        check(sim.repo.itemsDone(o).map { it.itemId } == listOf(b.id, c.id)) { "items done: ${sim.repo.itemsDone(o)}" }
    }

    /**
     * "Zurücknehmen" (7.31): the occurrence is open again; the item that completed it is open
     * again too, the ones before stay checked.
     */
    suspend fun undoKeepsTheItems(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list())
        val items = sim.repo.reminder(id)!!.checklist
        items.forEachIndexed { i, item -> sim.act(id, at(26, 18, 1 + i)) { Action.CheckItem(item.id, Evidence(text = "erledigt $i")) } }
        val done = sim.repo.lastResolved(id)!!
        check(done.resolution == Resolution.GOAL) { "not completed: $done" }

        sim.runUntil(at(26, 18, 10))
        check(sim.engine.reopen(done.id) is com.avlreminder.core.rules.TransitionResult.Ok) { "undo rejected" }
        sim.checkInvariants()
        val open = sim.open(id)
        check(open.id == done.id) { "another occurrence is open: $open" }
        check(sim.repo.openOccurrences().count { it.reminderId == id } == 1) { "more than one open occurrence" }
        check(sim.repo.itemsDone(open.id).map { it.itemId } == items.dropLast(1).map { it.id }) { "items done: ${sim.repo.itemsDone(open.id)}" }
    }

    suspend fun deleteWithOpenOccurrence(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list())
        val first = sim.repo.reminder(id)!!.checklist.first()
        sim.act(id, at(26, 18, 1)) { Action.CheckItem(first.id) }
        val o = sim.open(id).id

        sim.engine.delete(id)
        sim.checkInvariants()

        check(sim.repo.reminder(id) == null) { "reminder still there" }
        check(sim.repo.occurrence(o) == null) { "occurrence still there" }
        check(sim.repo.itemsDone(o).isEmpty()) { "items done still there" }
        check(o !in sim.alarms.set) { "alarm still set" }
    }

    suspend fun unknownIdsAreNotTakenOver(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(list())
        val other = sim.create(list().copy(title = "Fenster"))
        val foreign = sim.repo.reminder(other)!!.checklist.first()

        check(sim.repo.saveReminder(list().copy(id = 999)) == 999L)
        check(sim.repo.reminder(999) == null) { "unknown id was created" }

        val mine = sim.repo.reminder(id)!!
        saved(sim.engine.save(mine.copy(checklist = mine.checklist + foreign)))
        val items = sim.repo.reminder(id)!!.checklist
        check(items.size == 4 && items.last().id != foreign.id) { "foreign item id taken over: $items" }
        check(sim.repo.reminder(other)!!.checklist.first() == foreign) { "the other list changed" }
    }

    /**
     * Review-Lauf 4, Frage 4: started Sunday 23:20, answered Monday 0:10. The repository counts
     * it in the week of the start (`countedAt`), which the weekly limit and goal read.
     */
    suspend fun sessionCountsInItsStartWeek(sim: Simulation<out ReminderRepository>) {
        val id = sim.create(
            reminder(Schedule.Once(LocalDateTime.of(2026, 11, 1, 23, 0))).copy(session = SessionSpec(minimumMinutes = 20)),
        )
        val o = sim.open(id)
        sim.clock.now = o.dueAt
        checkNotNull(sim.engine.onAlarm(o.id)) { "does not ring" }
        sim.clock.now = at(1, 23, 20, month = 11)
        check(sim.engine.start(o.id) is com.avlreminder.core.rules.TransitionResult.Ok) { "start rejected" }
        sim.clock.now = at(2, 0, 10, month = 11)
        check(sim.engine.act(o.id, Action.Complete(minimumOnly = false)) is com.avlreminder.core.rules.TransitionResult.Ok) { "answer rejected" }

        val startWeek = sim.repo.countResolved(id, Resolution.GOAL, at(26, 0), at(2, 0, month = 11))
        val nextWeek = sim.repo.countResolved(id, Resolution.GOAL, at(2, 0, month = 11), at(9, 0, month = 11))
        check(startWeek == 1 && nextWeek == 0) { "counted $startWeek in the start week, $nextWeek in the next" }
    }

    /**
     * The limit per week or month (Z2b) counts "Verschieben" and a "Rest auf morgen" that counted,
     * by when it happened (Review-Lauf 7, E32). The mark "counted" is a suffix of the event's
     * detail ([Lifecycle.COUNTED]); Room filters with `LIKE`, the fake with `endsWith`.
     */
    suspend fun postponesCountInTheirSpan(sim: Simulation<out ReminderRepository>) {
        val repo = sim.repo
        val t0 = at(27, 12)
        val id = repo.saveReminder(reminder())
        val other = repo.saveReminder(reminder())
        val o1 = repo.saveOccurrence(Occurrence(reminderId = id, dueAt = t0))
        val o2 = repo.saveOccurrence(Occurrence(reminderId = id, dueAt = t0.plusSeconds(86_400)))
        val x = repo.saveOccurrence(Occurrence(reminderId = other, dueAt = t0))
        val to = t0.plusSeconds(90_000).toString()
        repo.addEvent(Event(occurrenceId = o1, at = t0, type = EventType.POSTPONED, detail = to))
        repo.addEvent(Event(occurrenceId = o2, at = t0.plusSeconds(60), type = EventType.DEFERRED, detail = to + Lifecycle.COUNTED))
        // Not counted: a free "Rest auf morgen", a snooze, another reminder, outside the span.
        repo.addEvent(Event(occurrenceId = o2, at = t0.plusSeconds(120), type = EventType.DEFERRED, detail = to))
        repo.addEvent(Event(occurrenceId = o1, at = t0.plusSeconds(180), type = EventType.SNOOZED, detail = "10 min"))
        repo.addEvent(Event(occurrenceId = x, at = t0, type = EventType.POSTPONED, detail = to))
        repo.addEvent(Event(occurrenceId = o1, at = t0.plusSeconds(3600), type = EventType.POSTPONED, detail = to))

        val counts = listOf(
            repo.countPostponed(id, t0, t0.plusSeconds(3600)),
            repo.countPostponed(id, t0.plusSeconds(61), t0.plusSeconds(7200)),
            repo.countPostponed(other, t0, t0.plusSeconds(3600)),
        )
        check(counts == listOf(2, 1, 1)) { "counted $counts instead of [2, 1, 1]" }
    }
}
