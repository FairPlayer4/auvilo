package com.avlreminder.core.usecases

import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.Termin
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.model.severalADay
import com.avlreminder.core.ports.AlarmKind
import com.avlreminder.core.ports.PlaceResult
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.ArrivalWindow
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.core.rules.Deadlines
import com.avlreminder.core.rules.Escalation
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.rules.Limits
import com.avlreminder.core.rules.PreNotices
import com.avlreminder.core.rules.ScheduleRules
import com.avlreminder.core.rules.SkipReasons
import com.avlreminder.core.rules.TerminNames
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.rules.WeeklyGoals
import com.avlreminder.core.rules.Weeks
import java.time.Duration
import java.time.Instant

/**
 * Time: creates the next occurrence, plans its alarm, fires, escalates and ends the day. The
 * facade for the engine; places and arrivals ([Arrivals]) and the timer of a running session
 * ([SessionTimer]) are parts of their own (Review-Lauf 5, E20).
 */
internal class Scheduler(private val c: EngineContext, private val views: AlarmViews) {
    private val repo get() = c.repo
    private val zone get() = c.zone
    private fun now() = c.now()
    private val arrivals = Arrivals(c, views, this)
    private val sessions = SessionTimer(c, views, this)
    private val stock = StockWork(c)

    /** An alarm fired. Returns what rings, or null if nothing (stale alarm). */
    suspend fun onAlarm(occurrenceId: Long): Ring? {
        val occurrence = repo.occurrence(occurrenceId) ?: return null
        if (!occurrence.isOpen) return null
        val reminder = repo.reminder(occurrence.reminderId) ?: return null
        if (!reminder.active) return null
        val now = now()
        if (occurrence.state == OccurrenceState.PLANNED) {
            if (occurrence.awaitsArrival) {
                awaitArrival(reminder, occurrence)
                return null
            }
            if (occurrence.currentAt > now.plus(ReminderEngine.EARLY_TOLERANCE)) {
                plan(reminder, occurrence)
                return null
            }
            return fire(reminder, occurrence)
        }
        if (occurrence.state == OccurrenceState.RUNNING) return sessions.onAlarm(reminder, occurrence)
        val paused = occurrence.pausedUntil
        if (paused != null && paused > now.plus(ReminderEngine.EARLY_TOLERANCE)) {
            plan(reminder, occurrence)
            return null
        }
        if (now >= views.missedAt(reminder, occurrence)) {
            endDay(reminder, occurrence)
            return null
        }
        val escalated = apply(reminder, occurrence, Action.Escalate)
        plan(reminder, escalated)
        return views.ring(reminder, escalated)
    }

    suspend fun sync(): List<Ring> {
        val rings = repo.reminders().mapNotNull { syncReminder(it) }
        watchPlaces()
        return rings
    }

    suspend fun resume(): List<Ring> {
        val rings = sync().toMutableList()
        for (open in repo.openOccurrences()) {
            if (open.state == OccurrenceState.PLANNED || rings.any { it.occurrence.id == open.id }) continue
            val reminder = repo.reminder(open.reminderId) ?: continue
            if (views.strictness(reminder, open) == null) continue
            onAlarm(open.id)?.let { rings += it }
        }
        return rings
    }

    /** Arrived at [placeId], reported by the geofence or the WLAN connection. */
    suspend fun onArrival(placeId: Long): List<Ring> = arrivals.onArrival(placeId)

    /** The check alarm of [placeId] (7.29 OZ2), see [Arrivals.onPlaceCheck]. */
    suspend fun onPlaceCheck(placeId: Long, plannedAt: Instant?): List<Ring> = arrivals.onPlaceCheck(placeId, plannedAt)

    suspend fun checkPlaces(): List<Ring> = arrivals.checkPlaces()

    /** The next check of each place; runs at the end of every command (design.md 6). */
    suspend fun planChecks() = arrivals.planChecks()

    suspend fun arriveIfThere(reminder: Reminder): Ring? = arrivals.arriveIfThere(reminder)

    suspend fun watchPlaces() = arrivals.watchPlaces()

    suspend fun syncReminder(reminder: Reminder): Ring? {
        var open = repo.openOccurrence(reminder.id)
        if (!reminder.active) {
            open?.let { cancel(it) }
            return null
        }
        // A stock without open points rests (7.13 C10a): neutral, and new points plan it again. A running
        // session ends on its own.
        if (open != null && !open.isRunning && stock.isEmpty(reminder)) {
            close(reminder, open, Action.Skip(SkipReasons.LIST_EMPTY))
            return null
        }
        if (open == null) {
            open = createNext(reminder) ?: return null
        }
        val now = now()
        return when {
            // Waits for the arrival, has no alarm of its own.
            open.state == OccurrenceState.PLANNED && reminder.schedule == Schedule.OnArrival -> {
                cancel(open)
                null
            }
            open.state == OccurrenceState.PLANNED && open.awaitsArrival -> {
                awaitArrival(reminder, open)
                null
            }
            // A session is not missed at the end of the day; it ends through an answer or its maximum (7.11 D7).
            open.state == OccurrenceState.RUNNING -> sessions.onAlarm(reminder, open)
            open.state == OccurrenceState.PLANNED && open.currentAt < now.minus(ReminderEngine.GRACE) -> {
                repo.addEvent(Event(occurrenceId = open.id, at = now, type = EventType.MISSED_DETECTED, detail = open.currentAt.toString()))
                if (now >= views.missedAt(reminder, open)) {
                    endDay(reminder, open)
                    null
                } else {
                    fire(reminder, open)
                }
            }
            open.state != OccurrenceState.PLANNED && now >= views.missedAt(reminder, open) -> {
                endDay(reminder, open)
                null
            }
            else -> {
                plan(reminder, open)
                null
            }
        }
    }

    /**
     * The planned time is reached. With "sonst entfällt" the position decides: not at the place
     * drops the occurrence; an unknown position rings, so nothing is lost. Snoozed or postponed it
     * rang already and the decision is made (7.29 OZ5): only "there" rings, away or unknown waits
     * for the arrival until the end of the day. After an arrival it rings wherever one is now (OZ4).
     */
    suspend fun fire(reminder: Reminder, occurrence: Occurrence): Ring? {
        val arrival = reminder.arrival
        // A rescue reminder rings wherever one is.
        if (arrival?.whenAway == WhenAway.DROP && occurrence.arrivedAt == null && !views.isRescue(reminder, occurrence)) {
            val place = repo.places().firstOrNull { it.id == arrival.placeId }
            if (place != null) {
                val check = c.check(place, fallback = true)
                c.log("place check place=${place.id} ${ArrivalWindow.describe(check)} at the time of r${reminder.id}")
                val here = check.result
                if (occurrence.rangOrMoved && here != PlaceResult.AT) {
                    awaitArrival(reminder, apply(reminder, occurrence, Action.AwaitArrival))
                    return null
                }
                if (!occurrence.rangOrMoved && here == PlaceResult.AWAY) {
                    close(reminder, occurrence, Action.Drop)
                    createNext(reminder)?.let { plan(reminder, it) }
                    return null
                }
            }
        }
        val fired = apply(reminder, occurrence, Action.Fire)
        plan(reminder, fired)
        return views.ring(reminder, fired)
    }

    /** Waiting for the arrival: no alarm but the end of the day, then it is missed. */
    private suspend fun awaitArrival(reminder: Reminder, occurrence: Occurrence) {
        if (now() >= views.missedAt(reminder, occurrence)) endDay(reminder, occurrence) else plan(reminder, occurrence)
    }

    suspend fun arrive(reminder: Reminder, occurrence: Occurrence): Ring {
        val arrived = apply(reminder, occurrence, Action.Arrive)
        plan(reminder, arrived)
        return views.ring(reminder, arrived)
    }

    /**
     * The end of the day passed without completion. A checklist with an item done that day comes
     * back the next day with the rest (C3, does not count as postponing); anything else is missed.
     */
    private suspend fun endDay(reminder: Reminder, occurrence: Occurrence) {
        // Today it rings no more: missed, or quiet until its next window or tomorrow (Review-Lauf 5, Frage 3).
        c.end(occurrence.id)
        val schedule = reminder.schedule
        val missedAt = views.missedAt(reminder, occurrence)
        if (schedule is Schedule.Deadline) {
            // A window ended: quiet until the next one before the deadline, an overdue one until done.
            // Found late inside a running window (phone off), it rings there after the interval.
            val next = Deadlines.firstDue(schedule, now(), zone)
            if (Deadlines.isOverdue(schedule, occurrence, zone) || next < Deadlines.dueAt(schedule, zone)) {
                plan(reminder, apply(reminder, occurrence, Action.CloseWindow(next)))
                return
            }
            // The deadline passed: missed, and it stays to be done as overdue.
            close(reminder, occurrence, Action.Miss)
            createNext(reminder)?.let { plan(reminder, it) }
            return
        }
        if (schedule is Schedule.DayGoal) {
            // The window ended, the day did not: quiet until the next one (7.37). At most one is missed per day.
            val today = views.dayPlan(reminder, occurrence)!!
            today.allowedFrom(maxOf(today.allowedFrom(now()) ?: today.end, now().plus(ReminderEngine.GRACE)))?.let { next ->
                plan(reminder, apply(reminder, occurrence, Action.CloseWindow(next)))
                return
            }
        }
        val day = missedAt.atZone(zone).toLocalDate()
        // Several a day: the next time takes over, the rest is not carried to tomorrow (VS1).
        // Nor of a stock: its points are not of this day (7.13 C10a).
        if (reminder.checklist.isNotEmpty() && !reminder.isStock && !reminder.schedule.severalADay) {
            val limits = views.limits(reminder, occurrence, day)
            if (limits.itemDoneToday) {
                val time = occurrence.dueAt.atZone(zone).toLocalTime()
                val to = maxOf(day.plusDays(1).atTime(time).atZone(zone).toInstant(), now().plus(ReminderEngine.GRACE))
                plan(reminder, apply(reminder, occurrence, Action.DeferRest(to), limits))
                return
            }
        }
        // With the weekly target reached a further offer that was not taken up is no miss;
        // neither is one left open while all alarms were paused by hand (PS7) – paused before it
        // was due and still at the end of the day, not when that is handled (phone off over night).
        val reached = views.weekStatus(reminder, occurrence.dueAt.atZone(zone).toLocalDate())?.reached == true
        val action = when {
            c.settings().excusedByPause(occurrence.dueAt, missedAt) -> Action.Skip(SkipReasons.EMERGENCY)
            reached -> Action.Skip(SkipReasons.GOAL_REACHED)
            else -> Action.Miss
        }
        close(reminder, occurrence, action)
        createNext(reminder)?.let { plan(reminder, it) }
    }

    /**
     * Sets the alarm for an open occurrence: its time if planned; else the end of a running proof
     * or the next round, at most the miss deadline.
     */
    suspend fun plan(reminder: Reminder, occurrence: Occurrence) {
        if (occurrence.state == OccurrenceState.RUNNING) {
            sessions.plan(reminder, occurrence)
            return
        }
        val now = now()
        val missedAt = views.missedAt(reminder, occurrence)
        val goalDay = views.dayPlan(reminder, occurrence)
        val settings = c.settings()
        val at = if (occurrence.state == OccurrenceState.PLANNED && occurrence.awaitsArrival) {
            missedAt
        } else if (occurrence.state == OccurrenceState.PLANNED) {
            occurrence.currentAt
        } else if (views.strictness(reminder, occurrence) == null) {
            // Weekly target reached: no further rounds, only the end of the day; a day goal rings once time is short.
            minOf(goalDay?.warnFrom(now) ?: missedAt, missedAt)
        } else if (settings.alarmsPaused(now)) {
            // Paused by hand: no rounds; when the pause ends it rings as usual (PS7).
            minOf(settings.alarmsPausedUntil!!, missedAt)
        } else {
            val paused = occurrence.pausedUntil
            // KRITISCH: The next round counts from the last ring or checked item, not from now. plan() also runs
            // on every sync (app start, time change, reboot); counting from now would push the
            // round further with each sync, and a phone used often would never ring again.
            val rang = lastRound(occurrence) ?: now
            // A deadline rings again after its interval.
            val round = (reminder.schedule as? Schedule.Deadline)?.let { rang.plus(Duration.ofMinutes(it.intervalMinutes.toLong())) }
            // A round missed (phone off) rings right away.
            val next = if (paused != null && paused > now) paused else maxOf(round ?: Escalation.nextRound(rang), now)
            // KRITISCH: a time of a day goal is lost at "spätestens"; from then on it is silent again.
            minOf(next, missedAt, goalDay?.latestAt(now) ?: missedAt)
        }
        // The next alarm in the status bar is one that rings, not a silent notice.
        val silent = goalDay != null && !goalDay.tight(at)
        val kind = if (reminder.strictness == Strictness.RELAXED || silent) AlarmKind.EXACT else AlarmKind.ALARM_CLOCK
        c.alarms.set(occurrence.id, at, kind)
        val notice = PreNotices.at(reminder, occurrence, zone)
        if (notice != null && notice > now && notice < occurrence.currentAt) c.preNotices.set(occurrence.id, notice)
        else c.preNotices.cancel(occurrence.id)
    }

    /** When the occurrence last rang or progressed; null: never. */
    private suspend fun lastRound(occurrence: Occurrence): Instant? =
        repo.events(occurrence.id).filter { it.type in ROUND_EVENTS }.maxOfOrNull { it.at }

    /** No alarm and no notice before for the occurrence. */
    fun cancel(occurrence: Occurrence) {
        c.alarms.cancel(occurrence.id)
        c.preNotices.cancel(occurrence.id)
    }

    suspend fun createNext(reminder: Reminder): Occurrence? {
        // KRITISCH: an empty stock plans nothing, wherever the next occurrence is asked for (7.13 C10a).
        if (stock.isEmpty(reminder)) return null
        val due = nextDue(reminder, repo.lastResolved(reminder.id)) ?: return null
        val draft = Occurrence(
            reminderId = reminder.id, dueAt = due, termin = name(reminder, due), dayTarget = (reminder.schedule as? Schedule.DayGoal)?.target,
        )
        val id = repo.saveOccurrence(draft)
        repo.addEvent(Event(occurrenceId = id, at = now(), type = EventType.CREATED))
        return draft.copy(id = id)
    }

    /** The name of the reminder's occurrence due at [due]; [open]: the name it has so far, if it is only moved. */
    suspend fun name(reminder: Reminder, due: Instant, open: Termin? = null): Termin? =
        TerminNames.of(reminder.schedule, due, zone, open, repo.lastResolved(reminder.id))

    suspend fun nextDue(reminder: Reminder, last: Occurrence?): Instant? {
        (reminder.schedule as? Schedule.DayGoal)?.let { goal ->
            val resolved = repo.recentResolved(reminder.id, DayGoals.DAY_HISTORY)
            val status = DayGoals.status(goal, null, resolved, now(), zone)
            return DayGoals.nextDue(goal, now(), zone, status.plan.done, status.plan.lastDoneAt, status.ended)
        }
        // Closed because the stock was empty: it goes on from now, also with the time it was planned for (7.13 C10a).
        val previous = last?.takeUnless { it.resolution == Resolution.SKIPPED && it.note == SkipReasons.LIST_EMPTY && !it.hasFired }
        // A checklist counts from its first done item (C5b).
        val lastDoneAt = repo.lastDone(reminder.id)?.let { it.firstProgressAt ?: it.resolvedAt }
        fun next(after: Instant) = ScheduleRules.nextDue(
            schedule = reminder.schedule,
            now = after,
            zone = zone,
            previousDueAt = previous?.dueAt,
            lastDoneAt = lastDoneAt,
            // After a session the next time not yet begun follows; times passed during it do not count extra (7.11 D7).
            previousWasDone = previous?.state == OccurrenceState.DONE || previous?.startedAt != null,
            previousMissed = previous?.resolution == Resolution.MISSED,
        )
        val now = now()
        val due = next(now) ?: return null
        val week = views.weekStatus(reminder) ?: return due
        val nextMonday = Weeks.range(now, zone).second
        return when {
            // Done as often as allowed: the next offer comes next week.
            week.full && due < nextMonday -> next(nextMonday.minusMillis(1))
            // Still at 0 at the weekend: a rescue reminder before the next offer.
            !week.minimumReached -> listOfNotNull(due, WeeklyGoals.nextRescue(reminder.schedule, now, zone, previous?.dueAt)).min()
            else -> due
        }
    }

    suspend fun apply(reminder: Reminder, occurrence: Occurrence, action: Action, limits: Limits? = null): Occurrence {
        val result = Lifecycle.transition(reminder, occurrence, action, now(), limits ?: views.limits(reminder, occurrence))
        check(result is TransitionResult.Ok) { "internal transition $action rejected: $result" }
        repo.saveOccurrence(result.occurrence)
        repo.addEvent(result.event)
        return result.occurrence
    }

    /** Closed, also by the system (missed, dropped, the end of a session): nothing of it rings any more (E17). */
    suspend fun close(reminder: Reminder, occurrence: Occurrence, action: Action) {
        apply(reminder, occurrence, action)
        if (occurrence.isRunning) stock.end(reminder, occurrence)
        cancel(occurrence)
        c.end(occurrence.id)
    }
}

/** Events the next round counts from (see [Scheduler.plan]): a ring, a checked item, "Zurücknehmen". */
private val ROUND_EVENTS = setOf(EventType.DUE, EventType.ESCALATED, EventType.ITEM_DONE, EventType.REOPENED)
