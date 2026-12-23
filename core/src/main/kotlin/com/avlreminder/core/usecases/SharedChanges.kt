package com.avlreminder.core.usecases

import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.model.severalADay
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedListDone
import com.avlreminder.core.rules.SharedLocal
import com.avlreminder.core.rules.SharedRemote
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.rules.TransitionResult
import java.time.Instant

enum class SharedOutcome {
    /** Everything of the other phone is taken over. */
    APPLIED,
    /** A session or the proof screen is open; the rest follows with a later comparison. */
    PARTLY,
    /** The person changed something meanwhile: send that first, then try again. Nothing was done. */
    CHANGED,
    /** The reminder is gone. */
    GONE,
}

/** What the engine does for a shared reminder (design.md 18). */
internal class SharedChanges(private val c: EngineContext, private val scheduler: Scheduler, private val changes: Changes) {
    private val repo get() = c.repo
    private val zone get() = c.zone
    private fun now() = c.now()

    suspend fun local(reminderId: Long): SharedLocal? {
        val reminder = repo.reminder(reminderId) ?: return null
        val occurrences = listOfNotNull(repo.openOccurrence(reminderId)) + repo.recentResolved(reminderId, Shared.KEEP_COUNT)
        val items = if (reminder.checklist.isEmpty()) emptyList() else repo.itemsDoneOfReminder(reminderId)
        return Shared.local(reminder, occurrences, items, now())
    }

    /** Whether a checklist point has no id for the other phone yet, or the open occurrence no name. */
    suspend fun unprepared(reminderId: Long): Boolean =
        repo.reminder(reminderId)?.checklist.orEmpty().any { it.sharedId == null } || repo.openOccurrence(reminderId)?.let { it.termin == null } == true

    /**
     * Gives new checklist points their id for the other phone and an open occurrence from before
     * schema 15 its name. [first]: the reminder is being shared now; "Nach Erledigung" then starts
     * on the other phone with the day planned here.
     */
    suspend fun prepare(reminderId: Long, first: Boolean, newId: () -> String): SharedLocal? {
        val reminder = repo.reminder(reminderId) ?: return null
        val schedule = reminder.schedule
        val open = repo.openOccurrence(reminderId)
        val prepared = reminder.copy(
            checklist = reminder.checklist.map { if (it.sharedId == null) it.copy(sharedId = newId()) else it },
            schedule = if (first && schedule is Schedule.AfterDone && open != null) schedule.copy(firstOn = open.dueAt.atZone(zone).toLocalDate()) else schedule,
        )
        if (prepared != reminder) repo.saveReminder(prepared)
        if (open != null && open.termin == null) repo.saveOccurrence(open.copy(termin = scheduler.name(prepared, open.dueAt)))
        return local(reminderId)
    }

    /**
     * An accepted invitation: the new [reminder] beginning with the termin [start], open on the
     * other phone. [store] runs in the same transaction.
     */
    suspend fun accept(reminder: Reminder, start: Termin?, store: suspend (Long) -> Unit): SaveResult {
        val result = changes.save(reminder, emptyList())
        if (result is SaveResult.Saved) {
            if (start != null) begin(result.id, start)
            store(result.id)
        }
        return result
    }

    /**
     * KRITISCH: what the other person did before sharing is not sent (backend E-B3e-5); without
     * [start] this phone would ring for it. A [start] far away is not believed.
     */
    private suspend fun begin(reminderId: Long, start: Termin) {
        val reminder = repo.reminder(reminderId)!!
        var open = repo.openOccurrence(reminderId)?.takeIf { it.state == OccurrenceState.PLANNED } ?: return
        if (start is Termin.Slot) {
            var steps = 0
            while (true) {
                val here = open.termin as? Termin.Slot ?: return
                // "Nach Erledigung" can come twice on one planned day.
                if (here >= start || (here.day == start.day && reminder.schedule is Schedule.AfterDone)) break
                if (++steps > MAX_STEPS) return
                open = following(reminder, open) ?: return
            }
            if ((open.termin as Termin.Slot).day == start.day) open = open.copy(termin = maxOf(open.termin as Termin.Slot, start))
        } else {
            open = open.copy(termin = start)
        }
        repo.saveOccurrence(open)
        scheduler.syncReminder(reminder)
    }

    /** The planned occurrence [open], moved on to the time after its own. */
    private suspend fun following(reminder: Reminder, open: Occurrence): Occurrence? =
        scheduler.nextDue(reminder, open)?.let { due -> open.copy(dueAt = due, currentAt = due, arrivedAt = null, termin = scheduler.name(reminder, due, open.termin)) }

    /**
     * Takes over what both phones put together ([remote]); this phone had sent [sent] before.
     * [store] runs in the same transaction with the new shared part, so that what counts as sent
     * and the reminder never differ.
     *
     * KRITISCH: nothing changed here since [sent] gets lost: then nothing is taken over ([SharedOutcome.CHANGED]).
     * Completions come before the alarm is planned anew, so what the other person did does not ring.
     *
     * KRITISCH: [store] gets as agreed only what is in the log. What becomes this person's own only
     * here (the last tick of a list), or was set anew here meanwhile, still has to be sent.
     */
    suspend fun apply(reminderId: Long, sent: SharedReminder, remote: SharedRemote, store: suspend (SharedLocal, SharedOutcome) -> Unit): SharedOutcome {
        val before = local(reminderId) ?: return SharedOutcome.GONE
        if (Shared.changes(sent, before).isNotEmpty()) return SharedOutcome.CHANGED
        // The other person changed an earlier round while this one was set anew here: the newer
        // round counts, on their phone too as soon as it is sent again.
        val outdated = before.state.round.let { mine -> mine != null && remote.round != null && remote.round.number < mine.number }
        val fields = fields(reminderId, if (outdated) remote.copy(schedule = null, round = null) else remote, before.state.round)
        keepDone(reminderId, before.state.done.keys)
        takeBack(reminderId, remote)
        val completions = complete(reminderId, remote)
        repo.reminder(reminderId)?.let { scheduler.syncReminder(it) }
        val outcome = if (fields && completions) SharedOutcome.APPLIED else SharedOutcome.PARTLY
        val after = local(reminderId)!!
        val agreed = after.state.copy(done = before.state.done, itemsDone = before.state.itemsDone)
        store(after.copy(state = if (outdated) agreed.copy(schedule = remote.schedule ?: agreed.schedule, round = remote.round) else agreed), outcome)
        return outcome
    }

    /** Title, "Warum", schedule and points; false if something has to wait or does not fit. [round]: the one here. */
    private suspend fun fields(reminderId: Long, remote: SharedRemote, round: Termin.Round?): Boolean {
        val stored = repo.reminder(reminderId)!!
        val points = stored.checklist.associateBy { it.sharedId }
        val texts = stored.copy(
            title = remote.title ?: stored.title,
            why = if (remote.why == null) stored.why else remote.why.ifEmpty { null },
        )
        val edited = texts.copy(
            schedule = remote.schedule ?: stored.schedule,
            checklist = remote.items.map { points[it.id]?.copy(title = it.title) ?: ChecklistItem(title = it.title, sharedId = it.id) },
        )
        // Set anew for the same time it is a new round all the same.
        val anew = remote.round != null && remote.round != round
        if (edited == stored && !anew) return true
        // A running session keeps its settings and its time (7.11 D7); the rest follows after it.
        val open = repo.openOccurrence(reminderId)
        if (open?.isRunning == true && (edited != texts || anew)) {
            if (texts != stored) changes.save(texts, emptyList(), shared = true)
            return false
        }
        // Done over there and then set anew: it ends as done here before the next round begins.
        if (anew && open != null && !Shared.busy(open, now())) remote.done[open.termin]?.let { close(stored, open.id, open.termin!!, it) }
        if (changes.save(edited, emptyList(), shared = true, round = remote.round) is SaveResult.Saved) return true
        // A weekly goal is personal and may not fit the new schedule: the shared schedule counts.
        return changes.save(edited.copy(weeklyGoal = null), emptyList(), shared = true, round = remote.round) is SaveResult.Saved
    }

    /**
     * The other person moved the time to later on a day this person did it already ([done]): it
     * stays done, the next one follows.
     */
    private suspend fun keepDone(reminderId: Long, done: Set<Termin>) {
        val open = repo.openOccurrence(reminderId)?.takeIf { it.state == OccurrenceState.PLANNED && !it.rangOrMoved && it.termin in done } ?: return
        val reminder = repo.reminder(reminderId)!!
        following(reminder, open)?.let { repo.saveOccurrence(it) }
    }

    /** The other person took back what they did: open again here too, if it still can be. */
    private suspend fun takeBack(reminderId: Long, remote: SharedRemote) {
        val reminder = repo.reminder(reminderId)!!
        while (true) {
            val last = repo.lastResolved(reminderId)?.takeIf { it.resolution == Resolution.BY_OTHER } ?: return
            // Open again already, at a later time of the same day.
            if (repo.openOccurrence(reminderId)?.termin == last.termin) return
            if (!takenBack(reminder, last, remote)) return
            if (changes.reopen(last.id, byOther = true) !is TransitionResult.Ok) return
        }
    }

    /**
     * [last] was closed by the other person's completion, or by their last tick of a list. The
     * second one is taken back with a tick; their completion may never have been sent.
     */
    private suspend fun takenBack(reminder: Reminder, last: Occurrence, remote: SharedRemote): Boolean {
        val termin = repo.events(last.id).lastOrNull { it.type == EventType.COMPLETED }?.let { Shared.terminOf(it.detail) }
        if (termin == null || termin in remote.done) return false
        if (termin != last.termin || reminder.checklist.isEmpty() || reminder.schedule.severalADay) return termin in remote.cleared
        val theirs = remote.itemsDone[termin].orEmpty()
        val rows = repo.itemsDone(last.id).associateBy { it.itemId }
        val listDone = reminder.checklist.all { rows[it.id]?.byOther == false || it.sharedId in theirs }
        val untick = reminder.checklist.any { rows[it.id]?.byOther == true && it.sharedId !in theirs }
        return !listDone && (untick || termin in remote.cleared)
    }

    /**
     * Closes what the other person did, also several in a row (done in advance). False if one has
     * to wait for the session or the proof screen.
     */
    private suspend fun complete(reminderId: Long, remote: SharedRemote): Boolean {
        repeat(MAX_STEPS) {
            val reminder = repo.reminder(reminderId)!!
            val open = repo.openOccurrence(reminderId)
                ?: (if (reminder.active) scheduler.createNext(reminder) else null)
                ?: return true
            val items = open.termin?.let { remote.itemsDone[it] }.orEmpty()
            val lastDoneAt = repo.lastDone(reminderId)?.let { it.firstProgressAt ?: it.resolvedAt }
            val closing = Shared.closing(reminder.schedule, open, remote.done, lastDoneAt, now(), zone)
            if (Shared.busy(open, now())) return closing == null && itemsMatch(reminder, open, items)
            val list = mergeItems(reminder, open, items)
            when {
                closing != null -> close(reminder, open.id, closing.first, closing.second)
                list == null -> return !Shared.laterDone(reminder.schedule, open, remote.done, now())
                list.byMe -> closeOwn(reminder, open.id, list)
                else -> close(reminder, open.id, open.termin!!, SharedDone(list.firstAt), list.lastAt)
            }
        }
        return false
    }

    private suspend fun close(reminder: Reminder, occurrenceId: Long, termin: Termin, done: SharedDone, resolved: Instant = done.at) {
        val resolvedAt = resolvedAt(reminder, resolved)
        scheduler.close(reminder, repo.occurrence(occurrenceId)!!, Action.DoneByOther(termin, minOf(done.at, now()), resolvedAt))
        changes.taskDone(reminder, resolvedAt)
    }

    /** Both ticked the list, this person the last point: their own completion, to be sent next. */
    private suspend fun closeOwn(reminder: Reminder, occurrenceId: Long, list: SharedListDone) {
        val resolvedAt = resolvedAt(reminder, list.lastAt)
        val withProof = repo.itemsDone(occurrenceId).all { it.withProof }
        scheduler.close(reminder, repo.occurrence(occurrenceId)!!, Action.ListDone(resolvedAt, withProof))
        changes.taskDone(reminder, resolvedAt)
    }

    /** Resolved after everything before, also when the other phone's clock is behind; never in the future. */
    private suspend fun resolvedAt(reminder: Reminder, at: Instant): Instant =
        minOf(at, now()).let { maxOf(it, repo.lastResolved(reminder.id)?.resolvedAt?.plusMillis(1) ?: it) }

    private suspend fun itemsMatch(reminder: Reminder, open: Occurrence, theirs: Map<String, Instant>): Boolean {
        val rows = repo.itemsDone(open.id).associateBy { it.itemId }
        return reminder.checklist.filter { rows[it.id]?.byOther != false }.all { (it.id in rows) == (it.sharedId in theirs) }
    }

    /**
     * Adds the points the other person ticked in [open] ([theirs]) and removes those they took back.
     * Returns how the list was completed if their points did it; null otherwise.
     *
     * KRITISCH: a point this person ticked stays theirs, whatever the other phone says.
     */
    private suspend fun mergeItems(reminder: Reminder, open: Occurrence, theirs: Map<String, Instant>): SharedListDone? {
        val here = repo.itemsDone(open.id).associateBy { it.itemId }
        for (item in reminder.checklist) if (here[item.id]?.byOther == true && item.sharedId !in theirs) repo.deleteItemDone(open.id, item.id)
        val new = reminder.checklist.filter { it.id !in here && it.sharedId in theirs }
        if (new.isEmpty()) return null
        val times = theirs.mapValues { minOf(it.value, now()) }
        new.forEach { item ->
            repo.addItemDone(ItemDone(occurrenceId = open.id, itemId = item.id, doneAt = times.getValue(item.sharedId!!), withProof = true, byOther = true))
            repo.addEvent(Event(occurrenceId = open.id, at = now(), type = EventType.ITEM_DONE, detail = item.title))
        }
        repo.saveOccurrence(open.copy(firstProgressAt = (new.map { times.getValue(it.sharedId!!) } + listOfNotNull(open.firstProgressAt)).min()))
        // Several a day one point is the part of its time (VS1): only "erledigt" closes that.
        if (reminder.schedule.severalADay) return null
        val mine = reminder.checklist.mapNotNull { item -> here[item.id]?.takeIf { !it.byOther }?.let { item.sharedId!! to it.doneAt } }.toMap()
        return Shared.listDone(reminder.checklist.map { it.sharedId!! }.toSet(), mine, times)
    }

    private companion object {
        /** More completions in one go are taken over with the next comparison. */
        const val MAX_STEPS = 60
    }
}
