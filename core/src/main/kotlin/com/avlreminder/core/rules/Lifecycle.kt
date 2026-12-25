package com.avlreminder.core.rules

import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState.CLOSED
import com.avlreminder.core.model.OccurrenceState.DONE
import com.avlreminder.core.model.OccurrenceState.DUE
import com.avlreminder.core.model.OccurrenceState.ESCALATING
import com.avlreminder.core.model.OccurrenceState.PLANNED
import com.avlreminder.core.model.OccurrenceState.RUNNING
import com.avlreminder.core.model.PostponePeriod
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.model.severalADay
import java.time.Duration
import java.time.Instant

sealed interface Action {
    /** The planned time was reached. */
    data object Fire : Action
    /** Arrived at the trigger's place: due now, before the planned time. */
    data object Arrive : Action
    /** Not at the trigger's place at the planned time: the chance did not come (neutral). */
    data object Drop : Action
    /** Snoozed or postponed and not at the place at the new time: waits for the arrival (7.29 OZ5). */
    data object AwaitArrival : Action
    /**
     * Arrived in the window or while waiting for it (7.29 OZ1, OZ4): stays planned and rings at
     * [at], after the buffer or at the latest time when already there at the start (F2).
     */
    data class Arrived(val at: Instant) : Action
    /** Another ringing round without reaction. */
    data object Escalate : Action
    data class Snooze(val duration: Duration) : Action
    data class Postpone(val to: Instant) : Action
    /** The proof screen opened: the alarm pauses until [until]. */
    data class StartProof(val until: Instant) : Action
    /** The proof screen was left without completing: the escalation goes on at [until]. */
    data class AbortProof(val until: Instant) : Action
    /**
     * Incomplete [evidence] for a reminder that asks for proof resolves as [Resolution.NO_PROOF].
     * [blockerSolved]: a solved blocker counts as the minimum (S7), without proof.
     */
    data class Complete(
        val minimumOnly: Boolean,
        val evidence: Evidence = Evidence(),
        val note: String? = null,
        val blockerSolved: Boolean = false,
    ) : Action
    data class Skip(val reason: String?) : Action
    data object Miss : Action
    /** One checklist item done; the last one completes the occurrence. */
    data class CheckItem(val itemId: Long, val evidence: Evidence = Evidence()) : Action
    /** The open checklist items come back at [to]. */
    data class DeferRest(val to: Instant) : Action
    /** A deadline's window ended: quiet until the next window at [to]; not a postponement. */
    data class CloseWindow(val to: Instant) : Action
    /**
     * "Zurücknehmen" (Anf. 7.31): a done or skipped occurrence is open again and rings at [at].
     * Not a postponement; whether it may happen at all decides [com.avlreminder.core.usecases.ReminderEngine.reopen].
     * [byOther]: the other person of a shared reminder takes back what they did.
     */
    data class Reopen(val at: Instant, val byOther: Boolean = false) : Action

    /**
     * The other person of a shared reminder did it at [doneAt] as their [termin].
     * [resolvedAt]: when it counts as resolved here, after everything resolved before.
     */
    data class DoneByOther(val termin: Termin, val doneAt: Instant, val resolvedAt: Instant) : Action

    /**
     * Both persons together ticked all points of a shared list, this one the last: it is their own
     * completion. [withProof]: every point ticked here had its proof.
     */
    data class ListDone(val resolvedAt: Instant, val withProof: Boolean) : Action

    /**
     * "Ich starte jetzt" (Anf. 7.11 D1): the session runs, the alarm ends; also before it is due (7.20 V2).
     * [items]: the points of a stock chosen for it (C10b), the first one is worked on; empty: the one suggested.
     */
    data class Start(val items: List<Long> = emptyList()) : Action
    /**
     * "Ich starte in 30 min" (C10c): quiet until [at], then it rings for the promised start with the
     * chosen [items]. The first time like snoozing, from then on a postponement.
     */
    data class StartLater(val at: Instant, val items: List<Long> = emptyList()) : Action
    /** The running session goes on with this point of the stock; one not chosen before is added (C10b). */
    data class Focus(val itemId: Long) : Action
    /** "Noch dran" (D3): the next check after the interval. */
    data object StillOn : Action
    /** "Abbruch ohne Minimalziel" (D3): not successful, honest in the statistics. */
    data object Abort : Action
    /** A check rings (D3); unanswered it asks again at [again]. */
    data class AskCheck(val again: Instant) : Action
    /** The last reminder rings (D5); only [audible] its time to react starts, it asks again at [again]. */
    data class FinalCall(val audible: Boolean, val again: Instant) : Action
    /**
     * No answer to the last reminder, or the maximum reached during the pause by hand (D5, D7):
     * checklist items done count as the minimum, otherwise missed – [paused]: aborted.
     */
    data class EndSession(val paused: Boolean) : Action
}

/** Facts beyond the occurrence itself that limit what is allowed. */
data class Limits(
    val minimumsThisWeek: Int = 0,
    /** Several times a day the limit counts days: the minimum was already used today (VS1). */
    val minimumToday: Boolean = false,
    /** The previous text proof of this reminder; the same text again does not count. */
    val lastProofText: String? = null,
    /**
     * Checklist items already done in this occurrence (several a day: in the list's round; a stock:
     * ever) → whether their proof was complete.
     */
    val itemsDone: Map<Long, Boolean> = emptyMap(),
    /** At least one of them is this person's own (not only the other's of a shared reminder); with a stock done in this occurrence. */
    val ownItemDone: Boolean = itemsDone.isNotEmpty(),
    /** An item was done today: deferring the rest then does not count as postponing (C5c). */
    val itemDoneToday: Boolean = false,
    /** A deadline not yet passed: postponing must stay before it. */
    val deadline: Instant? = null,
    /** A blocker was solved since the last occurrence and may count as the minimum (S7). */
    val blockerSolved: Boolean = false,
    /** Several times a day: the next time; postponing must stay before it (VS1). */
    val nextTime: Instant? = null,
    /** Taken back after a completion with complete proof: that proof counts again (Anf. 7.31). */
    val proofCarried: Boolean = false,
    /** Postponements of the reminder in the current week or month, for a limit per period (Z2b). */
    val postponesInPeriod: Int = 0,
    /** The day of a day goal: a new time that costs one counts as a postponement (7.37 F2). */
    val day: DayPlan? = null,
)

sealed interface TransitionResult {
    data class Ok(val occurrence: Occurrence, val event: Event) : TransitionResult
    data class Rejected(val reason: String) : TransitionResult
}

object Lifecycle {
    /** Note of an occurrence closed with a solved blocker as the minimum. */
    const val BLOCKER_SOLVED = "Blocker gelöst"

    /**
     * Done in any way, skipped by hand (not by the system: goal reached, pause, …), or a session
     * aborted (2026-11-12; it goes on only before its maximum duration); missed and dropped stay.
     * What the other person of a shared reminder did, only they take back.
     */
    fun canReopen(occurrence: Occurrence): Boolean =
        occurrence.isOwnDone ||
            (occurrence.state == CLOSED && occurrence.resolution == Resolution.SKIPPED && occurrence.note !in SkipReasons.SYSTEM) ||
            (occurrence.state == CLOSED && occurrence.resolution == Resolution.ABORTED && occurrence.startedAt != null)

    /** As [canReopen], and an aborted session only before its maximum duration, as [transition] decides (Review-Lauf 5). */
    fun canReopen(reminder: Reminder, occurrence: Occurrence, now: Instant): Boolean {
        if (!canReopen(occurrence)) return false
        if (occurrence.resolution != Resolution.ABORTED) return true
        val spec = reminder.session ?: return false
        val started = occurrence.startedAt ?: return false
        return now < Sessions.maxAt(spec, started)
    }

    fun canPostpone(reminder: Reminder, occurrence: Occurrence, limits: Limits): Boolean =
        reminder.postponeLimit == null || postponesUsed(reminder, occurrence, limits) < reminder.postponeLimit

    fun postponesLeft(reminder: Reminder, occurrence: Occurrence, limits: Limits): Int? =
        reminder.postponeLimit?.let { (it - postponesUsed(reminder, occurrence, limits)).coerceAtLeast(0) }

    /** Per occurrence its own count, for a day goal per day; per week or month all of the reminder's in that span (Z2b). */
    private fun postponesUsed(reminder: Reminder, occurrence: Occurrence, limits: Limits): Int =
        if (reminder.postponePeriod == PostponePeriod.OCCURRENCE && reminder.schedule !is Schedule.DayGoal) occurrence.postponeCount else limits.postponesInPeriod

    /** Marks the detail of the snoozing that promised a start (C10c). */
    const val PROMISED = "Zusage "

    /**
     * May the start be put off to later today (C10c)? Something must ring; the first promise is
     * free like snoozing, a further one is a postponement.
     */
    fun canStartLater(reminder: Reminder, occurrence: Occurrence, limits: Limits): Boolean =
        reminder.session != null && (occurrence.state == DUE || occurrence.state == ESCALATING) &&
            (!occurrence.startPromised || canPostpone(reminder, occurrence, limits))

    /**
     * "Später" until [to]: free, but at a promised start a postponement; otherwise it would be the
     * way around it (C10c). So it is with a day goal if it costs a time (7.37 F2).
     */
    fun canSnooze(reminder: Reminder, occurrence: Occurrence, limits: Limits, now: Instant, to: Instant): Boolean =
        !snoozeCounts(occurrence, limits, now, to) || canPostpone(reminder, occurrence, limits)

    private fun snoozeCounts(occurrence: Occurrence, limits: Limits, now: Instant, to: Instant): Boolean =
        occurrence.startPromised || costs(occurrence, limits, now, to)

    /** Going on at [to] costs a time of the day goal; one still planned counts from its time on. */
    fun costs(occurrence: Occurrence, limits: Limits, now: Instant, to: Instant): Boolean =
        limits.day?.costs(if (occurrence.state == PLANNED) maxOf(now, occurrence.currentAt) else now, to) == true

    /**
     * "Fertig" counts as the goal. With a stock only a running session of the goal duration does
     * (C10i): small points and an early end are no goal.
     */
    fun canComplete(reminder: Reminder, occurrence: Occurrence, now: Instant): Boolean {
        if (!reminder.isStock) return true
        val spec = reminder.session ?: return true
        val started = occurrence.startedAt?.takeIf { occurrence.state == RUNNING } ?: return false
        return Sessions.goalReached(spec, started, now)
    }

    /** Marks the detail of a "Rest auf morgen" that counted as a postponement (Z2b). */
    const val COUNTED = " counted"

    /** A minimum as text, or as a duration of the session (7.11 D4). */
    fun canUseMinimum(reminder: Reminder, limits: Limits): Boolean =
        reminder.hasMinimum && minimumLeft(reminder, limits)

    /** A solved blocker as the minimum (S7); the weekly limit for the minimum applies. */
    fun canUseSolvedBlocker(reminder: Reminder, limits: Limits): Boolean =
        reminder.solvedBlockerIsMinimum && limits.blockerSolved && minimumLeft(reminder, limits)

    private fun minimumLeft(reminder: Reminder, limits: Limits): Boolean =
        reminder.minimumLimitPerWeek == null || limits.minimumsThisWeek < reminder.minimumLimitPerWeek || limits.minimumToday

    fun minimumsLeft(reminder: Reminder, limits: Limits): Int? =
        reminder.minimumLimitPerWeek?.let { (it - limits.minimumsThisWeek).coerceAtLeast(0) }

    fun transition(
        reminder: Reminder,
        occurrence: Occurrence,
        action: Action,
        now: Instant,
        limits: Limits = Limits(),
    ): TransitionResult {
        fun ok(o: Occurrence, type: EventType, detail: String? = null) = TransitionResult.Ok(
            // A session that ended keeps its start (its duration, D6) but has no next check.
            if (o.state == RUNNING) o else o.copy(nextCheckAt = null),
            Event(occurrenceId = occurrence.id, at = now, type = type, detail = detail),
        )
        if (action is Action.Reopen) {
            val allowed = if (action.byOther) occurrence.resolution == Resolution.BY_OTHER else canReopen(occurrence)
            if (!allowed) return TransitionResult.Rejected("only a done occurrence or one skipped by hand can be taken back")
            if (action.at <= now) return TransitionResult.Rejected("must ring again in the future")
            if (occurrence.resolution == Resolution.ABORTED) {
                // Aborted by a misclick: the session goes on with its old start, the next check
                // after the interval, the last reminder at the maximum (Review-Lauf 4, Frage 2).
                val spec = reminder.session
                val started = occurrence.startedAt
                if (spec == null || started == null || now >= Sessions.maxAt(spec, started)) {
                    return TransitionResult.Rejected("maximum duration reached")
                }
                return ok(
                    occurrence.copy(
                        state = RUNNING, resolution = null, resolvedAt = null, note = null, pausedUntil = null, finalCallAt = null,
                        nextCheckAt = Sessions.nextCheck(reminder, spec, started, now),
                    ),
                    EventType.REOPENED, Resolution.ABORTED.name,
                )
            }
            // What the completion itself set goes back: its first progress, its note.
            val progress = occurrence.firstProgressAt?.takeIf { it != occurrence.resolvedAt && !action.byOther }
            return ok(
                occurrence.copy(
                    state = PLANNED, currentAt = action.at, resolution = null, resolvedAt = null, note = null,
                    pausedUntil = null, awaitsArrival = false, arrivedAt = null, firstProgressAt = progress,
                    startedAt = null, finalCallAt = null,
                ),
                EventType.REOPENED, occurrence.resolution?.name,
            )
        }
        if (!occurrence.isOpen) return TransitionResult.Rejected("occurrence is already resolved")
        // KRITISCH: a running session ends only through an answer or its maximum duration (7.11 D7):
        // no snoozing, no end of the day, no window closing, no miss.
        if (occurrence.state == RUNNING && action.notWhileRunning()) return TransitionResult.Rejected("läuft gerade")
        val spec = reminder.session
        val started = occurrence.startedAt

        // "Schieben" and "Dieses Mal auslassen" of a day goal are one action (7.37 F2): free as long as
        // nothing is lost, also with the limit used up; a time in a quiet time means its end.
        fun shift(day: DayPlan, asked: Instant): TransitionResult {
            if (asked <= now) return TransitionResult.Rejected("postpone target must lie in the future")
            val to = day.allowedFrom(asked) ?: return TransitionResult.Rejected("postpone target after the end of the day")
            val moved = occurrence.copy(state = PLANNED, currentAt = to, pausedUntil = null)
            return when {
                !costs(occurrence, limits, now, to) -> ok(moved, EventType.SNOOZED, to.toString())
                !canPostpone(reminder, occurrence, limits) -> TransitionResult.Rejected("postpone limit reached")
                // KRITISCH: only this event counts against the limit (countPostponed).
                else -> ok(moved.copy(postponeCount = occurrence.postponeCount + 1), EventType.POSTPONED, to.toString())
            }
        }

        return when (action) {
            Action.Fire ->
                if (occurrence.state != PLANNED) TransitionResult.Rejected("only a planned occurrence can fire")
                else ok(occurrence.copy(state = DUE, firedAt = occurrence.firedAt ?: now, awaitsArrival = false, arrivedAt = null), EventType.DUE)

            Action.Arrive ->
                if (occurrence.state != PLANNED) TransitionResult.Rejected("only a planned occurrence can fire")
                else ok(
                    occurrence.copy(state = DUE, currentAt = now, firedAt = occurrence.firedAt ?: now, awaitsArrival = false, arrivedAt = null),
                    EventType.DUE, "Ankunft",
                )

            // Once it rang the chance has come: snoozed or postponed it is not dropped any more (7.29 OZ5).
            Action.Drop ->
                if (occurrence.state != PLANNED || occurrence.rangOrMoved) TransitionResult.Rejected("only a planned occurrence that never rang or moved can be dropped")
                else ok(
                    occurrence.copy(state = CLOSED, resolution = Resolution.DROPPED, resolvedAt = now),
                    EventType.DROPPED,
                )

            is Action.Arrived -> when {
                occurrence.state != PLANNED -> TransitionResult.Rejected("only a planned occurrence can arrive")
                occurrence.arrivedAt != null -> TransitionResult.Rejected("the first arrival counts")
                else -> ok(
                    occurrence.copy(currentAt = action.at, arrivedAt = now, awaitsArrival = false),
                    EventType.ARRIVED, action.at.toString(),
                )
            }

            Action.AwaitArrival ->
                if (occurrence.state != PLANNED || !occurrence.rangOrMoved) TransitionResult.Rejected("only a snoozed or postponed occurrence awaits the arrival")
                else ok(occurrence.copy(awaitsArrival = true), EventType.AWAITING_ARRIVAL)

            Action.Escalate ->
                if (occurrence.state == PLANNED) TransitionResult.Rejected("a planned occurrence cannot escalate")
                else ok(occurrence.copy(state = ESCALATING, pausedUntil = null), EventType.ESCALATED)

            is Action.Snooze -> when {
                occurrence.state == PLANNED -> TransitionResult.Rejected("nothing to snooze yet")
                !canSnooze(reminder, occurrence, limits, now, now.plus(action.duration)) -> TransitionResult.Rejected("postpone limit reached")
                else -> now.plus(action.duration).let { at ->
                    val snoozed = occurrence.copy(state = PLANNED, currentAt = at, pausedUntil = null, awaitsArrival = false, arrivedAt = null)
                    if (snoozeCounts(occurrence, limits, now, at)) ok(snoozed.copy(postponeCount = occurrence.postponeCount + 1), EventType.POSTPONED, at.toString())
                    else ok(snoozed, EventType.SNOOZED, "${action.duration.toMinutes()} min")
                }
            }

            is Action.StartLater -> when {
                spec == null -> TransitionResult.Rejected("no session for this reminder")
                occurrence.state == PLANNED -> TransitionResult.Rejected("nothing rings yet")
                !canStartLater(reminder, occurrence, limits) -> TransitionResult.Rejected("postpone limit reached")
                action.at <= now -> TransitionResult.Rejected("the start must lie in the future")
                limits.deadline != null && action.at >= limits.deadline -> TransitionResult.Rejected("start after the deadline")
                limits.nextTime != null && action.at >= limits.nextTime -> TransitionResult.Rejected("start after the next time")
                else -> {
                    val promised = occurrence.copy(
                        state = PLANNED, currentAt = action.at, pausedUntil = null, awaitsArrival = false, arrivedAt = null,
                        startPromised = true, picked = Stock.pick(reminder, action.items, limits.itemsDone.keys).ifEmpty { occurrence.picked },
                    )
                    // KRITISCH: only the first promise is free; a further one counts like "Verschieben".
                    if (occurrence.startPromised) ok(promised.copy(postponeCount = occurrence.postponeCount + 1), EventType.POSTPONED, action.at.toString())
                    else ok(promised, EventType.SNOOZED, PROMISED + action.at)
                }
            }

            is Action.Postpone -> if (limits.day != null) shift(limits.day, action.to) else when {
                !canPostpone(reminder, occurrence, limits) -> TransitionResult.Rejected("postpone limit reached")
                action.to <= now -> TransitionResult.Rejected("postpone target must lie in the future")
                limits.deadline != null && action.to >= limits.deadline -> TransitionResult.Rejected("postpone target after the deadline")
                limits.nextTime != null && action.to >= limits.nextTime -> TransitionResult.Rejected("postpone target after the next time")
                else -> ok(
                    occurrence.copy(
                        state = PLANNED, currentAt = action.to, postponeCount = occurrence.postponeCount + 1, pausedUntil = null, awaitsArrival = false, arrivedAt = null,
                    ),
                    EventType.POSTPONED, action.to.toString(),
                )
            }

            is Action.StartProof -> when {
                occurrence.state == PLANNED -> TransitionResult.Rejected("nothing rings yet")
                action.until <= now -> TransitionResult.Rejected("proof window must lie in the future")
                else -> ok(occurrence.copy(pausedUntil = action.until), EventType.PROOF_STARTED, action.until.toString())
            }

            is Action.AbortProof ->
                if (occurrence.state == PLANNED || occurrence.pausedUntil == null) {
                    TransitionResult.Rejected("no proof running")
                } else {
                    ok(occurrence.copy(pausedUntil = action.until), EventType.PROOF_ABORTED)
                }

            is Action.Complete -> {
                if (action.blockerSolved) {
                    if (!canUseSolvedBlocker(reminder, limits)) return TransitionResult.Rejected("no solved blocker")
                    return ok(
                        occurrence.copy(state = DONE, resolution = Resolution.MINIMUM, resolvedAt = now, note = action.note ?: BLOCKER_SOLVED),
                        EventType.COMPLETED, Resolution.MINIMUM.name,
                    )
                }
                if (action.minimumOnly && !canUseMinimum(reminder, limits)) {
                    return TransitionResult.Rejected("minimum not available")
                }
                if (!action.minimumOnly && !canComplete(reminder, occurrence, now)) return TransitionResult.Rejected(Stock.GOAL_OPEN)
                val proofMissing = !limits.proofCarried && ProofCheck.problems(reminder.proof, action.evidence, limits.lastProofText).isNotEmpty()
                val resolution = when {
                    proofMissing -> Resolution.NO_PROOF
                    action.minimumOnly -> Resolution.MINIMUM
                    else -> Resolution.GOAL
                }
                // A stock goes on over many sessions: the next one counts from the end of this one.
                val progress = if (reminder.checklist.isEmpty() || reminder.isStock) occurrence.firstProgressAt else occurrence.firstProgressAt ?: now
                ok(
                    occurrence.copy(state = DONE, resolution = resolution, resolvedAt = now, note = action.note, firstProgressAt = progress),
                    EventType.COMPLETED, resolution.name,
                )
            }

            // The next one counts from when it was really done (firstProgressAt, as for a checklist, C5b).
            is Action.DoneByOther -> ok(
                occurrence.copy(
                    state = DONE, resolution = Resolution.BY_OTHER, resolvedAt = action.resolvedAt, firstProgressAt = action.doneAt,
                    pausedUntil = null, awaitsArrival = false,
                ),
                EventType.COMPLETED, Shared.detail(action.termin),
            )

            is Action.ListDone -> (if (action.withProof) Resolution.GOAL else Resolution.NO_PROOF).let {
                ok(
                    occurrence.copy(state = DONE, resolution = it, resolvedAt = action.resolvedAt, pausedUntil = null, awaitsArrival = false),
                    EventType.COMPLETED, it.name,
                )
            }

            is Action.CheckItem -> {
                val item = reminder.checklist.firstOrNull { it.id == action.itemId }
                    ?: return TransitionResult.Rejected("unknown checklist item")
                if (item.id in limits.itemsDone) return TransitionResult.Rejected("item already done")
                val withProof = limits.proofCarried || ProofCheck.problems(reminder.proof, action.evidence, limits.lastProofText).isEmpty()
                val done = limits.itemsDone + (item.id to withProof)
                // A point of a stock never completes the occurrence (F3), except the last one in a session (C10i).
                if (reminder.isStock) {
                    val quiet = occurrence.copy(pausedUntil = null)
                    if (occurrence.state != RUNNING || !Stock.isEmpty(reminder, done.keys)) return ok(quiet, EventType.ITEM_DONE, item.title)
                    val resolution = if (withProof) Resolution.GOAL else Resolution.NO_PROOF
                    return ok(quiet.copy(state = DONE, resolution = resolution, resolvedAt = now), EventType.COMPLETED, resolution.name)
                }
                val progressed = occurrence.copy(firstProgressAt = occurrence.firstProgressAt ?: now, pausedUntil = null)
                // Several times a day one item is the part of this time; the rest comes at the next (VS1).
                val several = reminder.schedule.severalADay
                if (several || reminder.checklist.all { it.id in done }) {
                    val proofs = if (several) listOf(withProof) else done.values
                    val resolution = if (proofs.all { it }) Resolution.GOAL else Resolution.NO_PROOF
                    ok(progressed.copy(state = DONE, resolution = resolution, resolvedAt = now), EventType.COMPLETED, resolution.name)
                } else {
                    ok(progressed, EventType.ITEM_DONE, item.title)
                }
            }

            is Action.DeferRest -> {
                val counts = !limits.itemDoneToday
                when {
                    reminder.checklist.isEmpty() || reminder.isStock -> TransitionResult.Rejected("no checklist")
                    reminder.schedule.severalADay -> TransitionResult.Rejected("no rest for tomorrow several times a day")
                    action.to <= now -> TransitionResult.Rejected("defer target must lie in the future")
                    counts && !canPostpone(reminder, occurrence, limits) -> TransitionResult.Rejected("postpone limit reached")
                    else -> ok(
                        occurrence.copy(
                            state = PLANNED, currentAt = action.to, pausedUntil = null, awaitsArrival = false, arrivedAt = null,
                            postponeCount = occurrence.postponeCount + if (counts) 1 else 0,
                        ),
                        EventType.DEFERRED, action.to.toString() + if (counts) COUNTED else "",
                    )
                }
            }

            is Action.CloseWindow ->
                if (action.to <= now) TransitionResult.Rejected("next window must lie in the future")
                else ok(
                    // A new window is a new day: a start promised in the old one is over.
                    occurrence.copy(
                        state = PLANNED, currentAt = action.to, pausedUntil = null, awaitsArrival = false, arrivedAt = null, startPromised = false,
                    ),
                    EventType.WINDOW_CLOSED, action.to.toString(),
                )

            is Action.Skip ->
                // "Heute nicht mehr" of a day goal ends its day (7.37 F3); the first time of tomorrow is no time of today.
                if (limits.day != null && action.reason !in SkipReasons.SYSTEM && now.atZone(limits.day.zone).toLocalDate() != limits.day.day) {
                    TransitionResult.Rejected("not due today")
                } else ok(
                    occurrence.copy(state = CLOSED, resolution = Resolution.SKIPPED, resolvedAt = now, note = action.reason),
                    EventType.SKIPPED, action.reason,
                )

            Action.Miss -> ok(
                occurrence.copy(state = CLOSED, resolution = Resolution.MISSED, resolvedAt = now),
                EventType.MISSED,
            )

            is Action.Start -> {
                val picked = Stock.pick(reminder, action.items, limits.itemsDone.keys)
                when {
                    spec == null -> TransitionResult.Rejected("no session for this reminder")
                    !Sessions.canStart(reminder, occurrence) -> TransitionResult.Rejected("already running")
                    reminder.isStock && picked.isEmpty() -> TransitionResult.Rejected("no open point")
                    else -> ok(
                        occurrence.copy(
                            state = RUNNING, startedAt = now, nextCheckAt = Sessions.nextCheck(reminder, spec, now, now),
                            pausedUntil = null, awaitsArrival = false, finalCallAt = null, picked = picked,
                        ),
                        EventType.STARTED,
                    )
                }
            }

            is Action.Focus -> {
                val item = reminder.checklist.firstOrNull { it.id == action.itemId }
                when {
                    !reminder.isStock || occurrence.state != RUNNING -> TransitionResult.Rejected("no session running")
                    item == null -> TransitionResult.Rejected("unknown checklist item")
                    item.id in limits.itemsDone -> TransitionResult.Rejected("item already done")
                    else -> ok(occurrence.copy(picked = (occurrence.picked + item.id).distinct()), EventType.ITEM_STARTED, item.title)
                }
            }

            Action.StillOn -> when {
                spec == null || started == null || occurrence.state != RUNNING -> TransitionResult.Rejected("no session running")
                // At the maximum only an answer that ends it is left (D5).
                occurrence.finalCallAt != null || now >= Sessions.maxAt(spec, started) -> TransitionResult.Rejected("maximum duration reached")
                // KRITISCH: no check after the maximum – the last reminder comes there (D5).
                else -> ok(
                    occurrence.copy(nextCheckAt = Sessions.nextCheck(reminder, spec, started, now), pausedUntil = null),
                    EventType.CHECK_ANSWERED,
                )
            }

            Action.Abort ->
                if (occurrence.state != RUNNING) TransitionResult.Rejected("no session running")
                else ok(occurrence.copy(state = CLOSED, resolution = Resolution.ABORTED, resolvedAt = now), EventType.ABORTED, Resolution.ABORTED.name)

            is Action.AskCheck ->
                if (occurrence.state != RUNNING) TransitionResult.Rejected("no session running")
                else ok(occurrence.copy(nextCheckAt = action.again), EventType.CHECK_ASKED)

            is Action.FinalCall ->
                if (occurrence.state != RUNNING) TransitionResult.Rejected("no session running")
                else ok(
                    occurrence.copy(nextCheckAt = action.again, finalCallAt = if (action.audible) now else null),
                    EventType.FINAL_CALL, if (action.audible) null else "still",
                )

            is Action.EndSession -> {
                if (occurrence.state != RUNNING) return TransitionResult.Rejected("no session running")
                // D5: items already done count as the minimum, also beyond its weekly limit – the system ends it.
                // Not those of the other person: that is no achievement of this one.
                val resolution = when {
                    limits.ownItemDone -> Resolution.MINIMUM
                    action.paused -> Resolution.ABORTED
                    else -> Resolution.MISSED
                }
                val state = if (resolution == Resolution.MINIMUM) DONE else CLOSED
                val type = when (resolution) {
                    Resolution.MINIMUM -> EventType.COMPLETED
                    Resolution.MISSED -> EventType.MISSED
                    else -> EventType.ABORTED
                }
                ok(occurrence.copy(state = state, resolution = resolution, resolvedAt = now), type, resolution.name)
            }
        }
    }

    /** What a running session does not allow (7.11 D7); completing, checklist items and the proof screen stay. */
    private fun Action.notWhileRunning(): Boolean = when (this) {
        Action.Escalate, is Action.Snooze, is Action.Postpone, is Action.Skip, Action.Miss,
        is Action.DeferRest, is Action.CloseWindow, is Action.DoneByOther, is Action.ListDone, is Action.StartLater,
        -> true
        else -> false
    }
}
