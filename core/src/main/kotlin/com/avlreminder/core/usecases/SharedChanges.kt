package com.avlreminder.core.usecases

import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.severalADay
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedLocal
import com.avlreminder.core.rules.SharedRemote
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.rules.TransitionResult
import java.time.Instant
import java.time.LocalDateTime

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
        return Shared.local(reminder, occurrences, items, now(), zone)
    }

    /** Whether a checklist point has no id for the other phone yet. */
    suspend fun unprepared(reminderId: Long): Boolean = repo.reminder(reminderId)?.checklist.orEmpty().any { it.sharedId == null }

    /**
     * Gives new checklist points their id for the other phone. [first]: the reminder is being
     * shared now; "Nach Erledigung" then starts on the other phone with the day planned here.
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
        return local(reminderId)
    }

    /**
     * Takes over what both phones put together ([remote]); this phone had sent [sent] before.
     * [store] runs in the same transaction with the new shared part, so that what counts as sent
     * and the reminder never differ.
     *
     * KRITISCH: nothing changed here since [sent] gets lost: then nothing is taken over ([SharedOutcome.CHANGED]).
     * Completions come before the alarm is planned anew, so what the other person did does not ring.
     */
    suspend fun apply(reminderId: Long, sent: SharedReminder, remote: SharedRemote, store: suspend (SharedLocal, SharedOutcome) -> Unit): SharedOutcome {
        val before = local(reminderId) ?: return SharedOutcome.GONE
        if (Shared.changes(sent, before).isNotEmpty()) return SharedOutcome.CHANGED
        val fields = fields(reminderId, remote)
        takeBack(reminderId, remote.cleared)
        val completions = complete(reminderId, remote)
        repo.reminder(reminderId)?.let { scheduler.syncReminder(it) }
        val outcome = if (fields && completions) SharedOutcome.APPLIED else SharedOutcome.PARTLY
        store(local(reminderId)!!, outcome)
        return outcome
    }

    /** Title, "Warum", schedule and points; false if something has to wait or does not fit. */
    private suspend fun fields(reminderId: Long, remote: SharedRemote): Boolean {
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
        if (edited == stored) return true
        // A running session keeps its settings and its time (7.11 D7); the rest follows after it.
        if (repo.openOccurrence(reminderId)?.isRunning == true && edited != texts) {
            if (texts != stored) changes.save(texts, emptyList(), shared = true)
            return false
        }
        if (changes.save(edited, emptyList(), shared = true) is SaveResult.Saved) return true
        // A weekly goal is personal and may not fit the new schedule: the shared schedule counts.
        return changes.save(edited.copy(weeklyGoal = null), emptyList(), shared = true) is SaveResult.Saved
    }

    /** The other person took back what they did: open again here too, if it still can be. */
    private suspend fun takeBack(reminderId: Long, cleared: Set<LocalDateTime>) {
        while (true) {
            val last = repo.lastResolved(reminderId)?.takeIf { it.resolution == Resolution.BY_OTHER } ?: return
            val termin = repo.events(last.id).lastOrNull { it.type == EventType.COMPLETED }?.let { Shared.terminOf(it.detail) }
            if (termin !in cleared) return
            if (changes.reopen(last.id, byOther = true) !is TransitionResult.Ok) return
        }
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
            val items = remote.itemsDone[Shared.termin(reminder.schedule, open, zone)].orEmpty()
            val lastDoneAt = repo.lastDone(reminderId)?.let { it.firstProgressAt ?: it.resolvedAt }
            val closing = Shared.closing(reminder.schedule, open, remote.done, lastDoneAt, now(), zone)
            if (Shared.busy(open, now())) return closing == null && itemsMatch(reminder, open, items)
            val last = mergeItems(reminder, open, items)
            val (termin, done) = closing ?: last?.let { Shared.termin(reminder.schedule, open, zone) to SharedDone(it) }
                ?: return !Shared.laterDone(reminder.schedule, remote.done, now())
            close(reminder, open.id, termin, done)
        }
        return false
    }

    private suspend fun close(reminder: Reminder, occurrenceId: Long, termin: LocalDateTime, done: SharedDone) {
        val at = minOf(done.at, now())
        // Resolved after everything before, also when the other phone's clock is behind.
        val resolvedAt = maxOf(at, repo.lastResolved(reminder.id)?.resolvedAt?.plusMillis(1) ?: at)
        scheduler.close(reminder, repo.occurrence(occurrenceId)!!, Action.DoneByOther(termin, at, resolvedAt))
        changes.taskDone(reminder, resolvedAt)
    }

    private suspend fun itemsMatch(reminder: Reminder, open: Occurrence, wanted: Map<String, Instant>): Boolean {
        val shared = reminder.checklist.associate { it.id to it.sharedId }
        val here = repo.itemsDone(open.id).mapNotNull { shared[it.itemId] }.toSet()
        return here == wanted.keys.intersect(shared.values.filterNotNull().toSet())
    }

    /**
     * The points done in [open] as both phones put them together. Returns when the last one was
     * done if the other person's points completed the list; null otherwise.
     */
    private suspend fun mergeItems(reminder: Reminder, open: Occurrence, wanted: Map<String, Instant>): Instant? {
        val here = repo.itemsDone(open.id).associateBy { it.itemId }
        for (item in reminder.checklist) if (item.id in here && item.sharedId !in wanted) repo.deleteItemDone(open.id, item.id)
        val new = reminder.checklist.filter { it.id !in here && it.sharedId in wanted }
        if (new.isEmpty()) return null
        val times = new.map { minOf(wanted.getValue(it.sharedId!!), now()) }
        new.zip(times).forEach { (item, at) ->
            repo.addItemDone(ItemDone(occurrenceId = open.id, itemId = item.id, doneAt = at, withProof = true))
            repo.addEvent(Event(occurrenceId = open.id, at = now(), type = EventType.ITEM_DONE, detail = item.title))
        }
        repo.saveOccurrence(open.copy(firstProgressAt = (times + listOfNotNull(open.firstProgressAt)).min()))
        // Several a day one point is the part of its time (VS1): only "erledigt" closes that.
        val all = !reminder.schedule.severalADay && reminder.checklist.all { it.sharedId in wanted }
        return if (all) times.max() else null
    }

    private companion object {
        /** More completions in one go are taken over with the next comparison. */
        const val MAX_STEPS = 60
    }
}
