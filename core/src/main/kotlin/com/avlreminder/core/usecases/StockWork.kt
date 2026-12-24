package com.avlreminder.core.usecases

import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.StockView

/**
 * The time worked on the points of a stock (Anf. 7.13 C10d, design.md 8.1): which point a session is
 * at, as pieces of work. At most one piece of an occurrence is open, and only while its session runs.
 */
internal class StockWork(private val c: EngineContext) {
    private val repo get() = c.repo

    suspend fun view(reminder: Reminder): StockView =
        Stock.view(reminder, repo.itemsDoneOfReminder(reminder.id), repo.workOfReminder(reminder.id), c.now())

    /** No point is open: the reminder rests, without occurrences (C10a). */
    suspend fun isEmpty(reminder: Reminder): Boolean =
        reminder.isStock && Stock.isEmpty(reminder, Stock.done(reminder, repo.itemsDoneOfReminder(reminder.id)).map { it.itemId }.toSet())

    /** The point worked on right now; null between two points. */
    suspend fun current(occurrence: Occurrence): Long? = piece(occurrence)?.itemId

    /** What [action] changed for the work: [before] is the occurrence as it was, [after] as it is stored now. */
    suspend fun changed(reminder: Reminder, before: Occurrence, after: Occurrence, action: Action) {
        if (!reminder.isStock) return
        when {
            action is Action.Start -> after.picked.firstOrNull()?.let { begin(after, it) }
            !before.isRunning -> {}
            !after.isRunning -> end(reminder, before)
            action is Action.Focus -> if (current(after) != action.itemId) {
                end(reminder, before)
                begin(after, action.itemId)
            }
            // The point worked on is done: on with the next one chosen, so no time is lost (C10i).
            action is Action.CheckItem -> if (current(after) == action.itemId) {
                end(reminder, before)
                val view = view(reminder)
                after.picked.firstOrNull { view.item(it)?.done == false }?.let { begin(after, it) }
            }
        }
    }

    /** Closes the open piece of [occurrence]; every end of a session comes here. */
    suspend fun end(reminder: Reminder, occurrence: Occurrence) {
        val open = piece(occurrence) ?: return
        val at = Stock.workEnd(reminder.session, occurrence.startedAt, c.now())
        repo.saveWork(open.copy(endedAt = maxOf(at, open.startedAt)))
    }

    /** An aborted session goes on after "Rückgängig" (7.31): so does the piece its end closed. */
    suspend fun resume(aborted: Occurrence) {
        val last = repo.work(aborted.id).lastOrNull { it.endedAt != null && it.endedAt == aborted.resolvedAt } ?: return
        repo.saveWork(last.copy(endedAt = null))
    }

    /** The note for next time (C10g), kept with the last piece of the point in this session. False: it was not worked on. */
    suspend fun note(occurrenceId: Long, itemId: Long, text: String?, audio: String?): Boolean {
        val piece = repo.work(occurrenceId).lastOrNull { it.itemId == itemId } ?: return false
        repo.saveWork(piece.copy(note = text?.trim()?.ifEmpty { null }, noteAudio = audio))
        return true
    }

    private suspend fun begin(occurrence: Occurrence, itemId: Long) {
        repo.saveWork(ItemWork(occurrenceId = occurrence.id, itemId = itemId, startedAt = c.now()))
    }

    private suspend fun piece(occurrence: Occurrence): ItemWork? = repo.work(occurrence.id).lastOrNull { it.endedAt == null }
}
