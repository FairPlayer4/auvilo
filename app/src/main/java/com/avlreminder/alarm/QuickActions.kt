package com.avlreminder.alarm

import android.content.Context
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.usecases.ReminderEngine
import com.avlreminder.graph
import com.avlreminder.system.Diag

/**
 * An action without the alarm screen: a button of the notification or of a card on "Heute" (7.38
 * UX7, UX8). Both do the same: the engine ends the ringing, or leaves it when the action was
 * rejected (E17); what stays of the notification is the same, too.
 */
object QuickActions {
    /** [from]: where it was tapped, for the diagnostic log. */
    suspend fun act(context: Context, occurrenceId: Long, action: Action, from: String): TransitionResult {
        val (result, next) = context.graph.withEngine { e ->
            val acted = e.act(occurrenceId, action)
            Diag.log("$from occ=$occurrenceId ${action::class.simpleName} → ${acted::class.simpleName}")
            val o = (acted as? TransitionResult.Ok)?.occurrence
            // Still open after an item: offer the next one, quietly.
            acted to if (action is Action.CheckItem && o != null) rest(e, o) else null
        }
        val o = (result as? TransitionResult.Ok)?.occurrence ?: return result
        when {
            next != null -> Notifications.show(context, next, quiet = true)
            // Done: "Rückgängig" for a minute (Anf. 7.31).
            // A session started or going on shows its own notification (SessionService).
            o.state != OccurrenceState.RUNNING -> Undo.offer(context, o)
        }
        return result
    }

    /** A point ticked on "Heute" by mistake is open again; the quiet notification offers it again. */
    suspend fun untick(context: Context, occurrenceId: Long, itemId: Long, from: String): Boolean {
        val graph = context.graph
        val (done, next) = graph.withEngine { e ->
            val done = e.untickItem(occurrenceId, itemId)
            Diag.log("$from occ=$occurrenceId untick → $done")
            done to if (done) graph.repository.occurrence(occurrenceId)?.let { rest(e, it) } else null
        }
        if (next != null) Notifications.show(context, next, quiet = true)
        return done
    }

    private suspend fun rest(e: ReminderEngine, o: Occurrence): AlarmInfo? =
        if (o.state != OccurrenceState.DUE && o.state != OccurrenceState.ESCALATING) null else e.alarmView(o.id)?.let(AlarmInfo::of)
}
