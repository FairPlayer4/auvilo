package com.avlreminder.core.usecases

import java.time.Duration
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.severalADay
import com.avlreminder.core.rules.AlarmLevel
import com.avlreminder.core.rules.Blockers
import com.avlreminder.core.rules.Checklists
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.core.rules.DayPlan
import com.avlreminder.core.rules.Deadlines
import com.avlreminder.core.rules.Escalation
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.rules.PostponePeriods
import com.avlreminder.core.rules.Limits
import com.avlreminder.core.rules.Prep
import com.avlreminder.core.rules.ScheduleRules
import com.avlreminder.core.rules.SessionAnswer
import com.avlreminder.core.rules.Sessions
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.WeekStatus
import com.avlreminder.core.rules.WeeklyGoals
import com.avlreminder.core.rules.Weeks
import java.time.Instant
import java.time.LocalDate

/** Reads what applies to a reminder now: limits, the week, how strict, and what the alarm shows. */
internal class AlarmViews(private val c: EngineContext) {
    private val repo get() = c.repo
    private val zone get() = c.zone
    private fun now() = c.now()
    private val stock = StockWork(c)

    /** Limits that apply to [reminder] right now; with [occurrence] also its checklist progress on [day]. */
    suspend fun limits(reminder: Reminder, occurrence: Occurrence?, day: LocalDate): Limits {
        // A running session counts in the week and on the day of its start (7.11 D7, 2026-11-12).
        val counted = occurrence?.takeIf { it.isRunning }?.startedAt ?: now()
        val (from, until) = Weeks.range(counted, zone)
        val done = occurrence?.let { checklistDone(reminder, it) }.orEmpty()
        val deadline = (reminder.schedule as? Schedule.Deadline)
            ?.takeIf { d -> occurrence == null || !Deadlines.isOverdue(d, occurrence, zone) }
            ?.let { Deadlines.dueAt(it, zone) }
        val since = repo.lastResolved(reminder.id)?.resolvedAt ?: reminder.createdAt
        val goalDay = occurrence?.let { dayPlan(reminder, it) }
        // Several a day: a day with the minimum counts once (VS1).
        val minimumDays = if (!reminder.schedule.severalADay) null else
            repo.recentResolved(reminder.id, MINIMUM_HISTORY)
                .filter { o -> o.resolution == Resolution.MINIMUM && o.countedAt.let { it != null && it >= from && it < until } }
                .map { it.countedAt!!.atZone(zone).toLocalDate() }.toSet()
        return Limits(
            minimumsThisWeek = minimumDays?.size ?: repo.countResolved(reminder.id, Resolution.MINIMUM, from, until),
            minimumToday = minimumDays?.contains(counted.atZone(zone).toLocalDate()) == true,
            lastProofText = repo.lastProofText(reminder.id),
            itemsDone = done.associate { it.itemId to it.withProof },
            // A stock keeps its points for good: only those of this session are its achievement.
            ownItemDone = done.any { !it.byOther && (!reminder.isStock || it.occurrenceId == occurrence?.id) },
            itemDoneToday = done.any { it.doneAt.atZone(zone).toLocalDate() == day },
            deadline = deadline,
            blockerSolved = reminder.solvedBlockerIsMinimum && Blockers.solvedSince(repo.blockers(reminder.id), since),
            nextTime = occurrence?.let { ScheduleRules.nextTime(reminder.schedule, it.dueAt, zone) } ?: goalDay?.end,
            proofCarried = occurrence != null && proofCarried(reminder, occurrence),
            // Counted when postponed, also for a running session (Z2b).
            postponesInPeriod = postponePeriod(reminder)?.let { (start, end) -> repo.countPostponed(reminder.id, start, end) } ?: 0,
            day = goalDay,
        )
    }

    /** The span of a limit per week or month; "pro Termin" means per day for a day goal (7.37 F2). */
    private fun postponePeriod(reminder: Reminder): Pair<Instant, Instant>? =
        PostponePeriods.range(reminder.postponePeriod, now(), zone) ?: if (reminder.schedule !is Schedule.DayGoal) null else {
            val today = now().atZone(zone).toLocalDate()
            today.atStartOfDay(zone).toInstant() to today.plusDays(1).atStartOfDay(zone).toInstant()
        }

    /** The day [occurrence] of a day goal belongs to, with what is done on it; null for every other schedule. */
    suspend fun dayPlan(reminder: Reminder, occurrence: Occurrence): DayPlan? {
        val goal = reminder.schedule as? Schedule.DayGoal ?: return null
        return DayGoals.plan(goal, dayOf(occurrence), repo.recentResolved(reminder.id, DayGoals.DAY_HISTORY), zone)
    }

    private fun dayOf(occurrence: Occurrence): LocalDate = occurrence.dueAt.atZone(zone).toLocalDate()

    /**
     * Taken back after a completion whose proof was complete (Anf. 7.31): its photo, text or
     * audio stays with the occurrence and counts again; the text check would otherwise find it
     * "the same as last time".
     */
    private suspend fun proofCarried(reminder: Reminder, occurrence: Occurrence): Boolean {
        if (!occurrence.isOpen || !reminder.proof.needsEvidence) return false
        val back = repo.events(occurrence.id).lastOrNull { it.type == EventType.REOPENED } ?: return false
        return back.detail == Resolution.GOAL.name || back.detail == Resolution.MINIMUM.name
    }

    suspend fun limits(reminder: Reminder, occurrence: Occurrence? = null): Limits =
        limits(reminder, occurrence, now().atZone(zone).toLocalDate())

    /**
     * The items of [occurrence]'s list that are done: in the occurrence; several times a day
     * since the list was last complete, over all times (VS1); of a stock ever (C10a).
     */
    private suspend fun checklistDone(reminder: Reminder, occurrence: Occurrence): List<ItemDone> = when {
        reminder.checklist.isEmpty() -> emptyList()
        reminder.isStock -> Stock.done(reminder, repo.itemsDoneOfReminder(reminder.id))
        reminder.schedule.severalADay -> Checklists.round(reminder.checklist, repo.itemsDoneOfReminder(reminder.id))
        else -> repo.itemsDone(occurrence.id)
    }

    /** The week of [day] for a reminder with a weekly goal; offers counted from [day] on. */
    suspend fun weekStatus(reminder: Reminder, day: LocalDate = now().atZone(zone).toLocalDate()): WeekStatus? {
        val goal = reminder.weeklyGoal ?: return null
        val (from, until) = Weeks.range(day, zone)
        return WeeklyGoals.status(
            goal, reminder.schedule,
            goals = repo.countResolved(reminder.id, Resolution.GOAL, from, until),
            minimums = repo.countResolved(reminder.id, Resolution.MINIMUM, from, until),
            day = day,
        )
    }

    fun isRescue(reminder: Reminder, occurrence: Occurrence): Boolean =
        reminder.weeklyGoal != null && WeeklyGoals.isRescueDay(reminder.schedule, occurrence.dueAt.atZone(zone).toLocalDate())

    /** How strict the occurrence rings with its weekly goal; null = silently, without rounds. */
    suspend fun strictness(reminder: Reminder, occurrence: Occurrence): Strictness? {
        (reminder.schedule as? Schedule.Deadline)?.let { d ->
            // The last window day and overdue ring one step stricter.
            val last = Deadlines.isOverdue(d, occurrence, zone) ||
                occurrence.currentAt.atZone(zone).toLocalDate() == Deadlines.lastWindowDay(d, zone)
            return if (last) stricter(reminder.strictness) else reminder.strictness
        }
        // A day goal only shows a notice until time gets short (7.37); between two losses it is silent again.
        dayPlan(reminder, occurrence)?.let { day -> return reminder.strictness.takeIf { day.tight(now()) } }
        val week = weekStatus(reminder, occurrence.dueAt.atZone(zone).toLocalDate()) ?: return reminder.strictness
        // A promised start rings at least as strict as the reminder, also in a week already reached (7.13 C10c).
        return WeeklyGoals.strictness(reminder.strictness, week, isRescue(reminder, occurrence))
            ?: reminder.strictness.takeIf { occurrence.startPromised }
    }

    private fun stricter(s: Strictness) = when (s) {
        Strictness.RELAXED -> Strictness.CLEAR
        Strictness.CLEAR -> Strictness.NORMAL
        Strictness.NORMAL, Strictness.STRICT -> Strictness.STRICT
    }

    /**
     * When an unanswered occurrence counts as missed: the end of the day, or of a deadline's window.
     * Several times a day: at the latest when the next time starts (VS1). A day goal: the end of its
     * window; the end of the day in the settings does not matter for it.
     */
    fun missedAt(reminder: Reminder, occurrence: Occurrence): Instant {
        (reminder.schedule as? Schedule.DayGoal)?.let { return DayPlan(it, dayOf(occurrence), zone).windowEnd(occurrence.currentAt) }
        val dayEnd = Escalation.missedAt(occurrence.currentAt, zone, c.settings())
        val d = reminder.schedule as? Schedule.Deadline
            ?: return ScheduleRules.nextTime(reminder.schedule, occurrence.dueAt, zone)?.let { minOf(it, dayEnd) } ?: dayEnd
        val end = Deadlines.windowEnd(d, occurrence.currentAt, zone)
        return if (Deadlines.isOverdue(d, occurrence, zone)) end else minOf(end, Deadlines.dueAt(d, zone))
    }

    /** The reminder's snooze buttons that do not pass the end of the day. */
    fun snoozeOptions(reminder: Reminder, occurrence: Occurrence): List<Int> =
        Escalation.snoozeOptions(reminder.snoozeMinutes, now(), missedAt(reminder, occurrence))

    /** Current "Startklar" answers, the newest per question. */
    suspend fun prep(reminderId: Long): Map<Int, PrepAnswer> = Prep.latest(repo.prepAnswers(reminderId))

    /** "Auf morgen" for a deadline; null if it is no deadline or no window before it is left. */
    fun tomorrow(reminder: Reminder, occurrence: Occurrence): Instant? {
        val d = reminder.schedule as? Schedule.Deadline ?: return null
        return Deadlines.tomorrow(d, now(), zone, Deadlines.isOverdue(d, occurrence, zone))
    }

    /** It got stuck [com.avlreminder.core.rules.AlertSettings.askBlockerAfter] times in a row and was not asked yet (S8). */
    suspend fun askBlocker(reminder: Reminder, occurrence: Occurrence): Boolean {
        if (reminder.character != Character.OVERCOME || reminder.prepFor != null) return false
        // A day goal asks with its own card (7.37 F4).
        if (reminder.schedule is Schedule.DayGoal) return false
        if (repo.events(occurrence.id).any { it.type == EventType.BLOCKER_ASKED }) return false
        val history = listOf(occurrence) + repo.recentResolved(reminder.id, ASK_HISTORY)
        val streak = Blockers.stuckStreak(history.map { o -> o to repo.events(o.id).count { it.type == EventType.SNOOZED } })
        return streak >= c.settings().askBlockerAfter
    }

    /** What the alarm shows and allows; [early] = opened before it is due ("vorab erledigen"). */
    suspend fun alarmView(reminder: Reminder, occurrence: Occurrence, early: Boolean = false): AlarmView {
        val limits = limits(reminder, occurrence)
        val missedAt = missedAt(reminder, occurrence)
        return AlarmView(
            reminder = reminder,
            occurrence = occurrence,
            minimumAllowed = Lifecycle.canUseMinimum(reminder, limits),
            minimumsLeft = Lifecycle.minimumsLeft(reminder, limits),
            canPostpone = Lifecycle.canPostpone(reminder, occurrence, limits),
            postponesLeft = Lifecycle.postponesLeft(reminder, occurrence, limits),
            postponeAgainAt = postponePeriod(reminder)
                // With a limit of 0 a new period brings nothing back (Review 2026-11-18).
                ?.takeIf { reminder.postponeLimit != 0 && !Lifecycle.canPostpone(reminder, occurrence, limits) }?.second,
            // At a promised start "Später" is a postponement and needs one left (7.13 C10c).
            snooze = snoozeOptions(reminder, occurrence).filter {
                Lifecycle.canSnooze(reminder, occurrence, limits, now(), now().plus(Duration.ofMinutes(it.toLong())))
            },
            prep = prep(reminder.id),
            lastProofText = limits.lastProofText,
            early = early,
            done = limits.itemsDone.keys,
            doneByOther = checklistDone(reminder, occurrence).filter { it.byOther }.map { it.itemId }.toSet(),
            // Doing an item today makes "Rest auf morgen" free; otherwise it is a postponement.
            canDeferRest = reminder.checklist.isNotEmpty() && !reminder.isStock && limits.nextTime == null &&
                (limits.itemDoneToday || Lifecycle.canPostpone(reminder, occurrence, limits)),
            week = weekStatus(reminder, occurrence.dueAt.atZone(zone).toLocalDate()),
            blockerSolved = Lifecycle.canUseSolvedBlocker(reminder, limits),
            askBlocker = !early && askBlocker(reminder, occurrence),
            tomorrow = if (early) null else tomorrow(reminder, occurrence),
            deadline = limits.deadline,
            nextTime = limits.nextTime,
            day = limits.day,
            dayText = limits.day?.let { Digests.notice(it, now()) },
            blockers = repo.blockers(reminder.id).filter { it.isOpen },
            proofCarried = limits.proofCarried,
            missedAt = missedAt,
            canStart = Sessions.canStart(reminder, occurrence),
            session = sessionView(reminder, occurrence),
            canComplete = Lifecycle.canComplete(reminder, occurrence, now()),
            stock = if (reminder.isStock) stock.view(reminder) else null,
            startLater = if (!early && Lifecycle.canStartLater(reminder, occurrence, limits)) {
                Escalation.snoozeOptions(Stock.START_LATER, now(), missedAt)
            } else {
                emptyList()
            },
        )
    }

    /** The running session; null if it does not run. */
    suspend fun sessionView(reminder: Reminder, occurrence: Occurrence): SessionView? {
        val spec = reminder.session ?: return null
        val started = occurrence.startedAt?.takeIf { occurrence.isRunning } ?: return null
        val now = now()
        val maxAt = Sessions.maxAt(spec, started)
        return SessionView(
            startedAt = started,
            maxAt = maxAt,
            // The last alarm may come a little early; its view is the last reminder all the same.
            final = occurrence.finalCallAt != null || now >= maxAt.minus(ReminderEngine.EARLY_TOLERANCE),
            suggestion = if (reminder.isStock && Sessions.goalReached(spec, started, now)) SessionAnswer.DONE else Sessions.suggestion(spec, started, now),
            average = average(reminder.id),
            checkMinutes = spec.checkMinutes,
            current = if (reminder.isStock) stock.current(occurrence) else null,
        )
    }

    /** The average duration of the last sessions done (D6). */
    suspend fun average(reminderId: Long): Duration? =
        Sessions.average(repo.recentResolved(reminderId, SESSION_HISTORY))

    /** The occurrence rings now: how loud, with what it shows; it rings once the command is stored. */
    suspend fun ring(reminder: Reminder, occurrence: Occurrence): Ring {
        val view = alarmView(reminder, occurrence)
        val session = view.session
        // A check rings with its own strictness, the last reminder as strict as possible (7.11 D3, D5).
        val strictness = when {
            session == null -> strictness(reminder, occurrence)
            session.final -> Strictness.STRICT
            else -> reminder.session?.checkStrictness ?: reminder.strictness
        }
        val now = now()
        val level = if (strictness == null || c.settings().alarmsPaused(now)) AlarmLevel.SILENT else Escalation.level(
            strictness, now.atZone(zone).toLocalTime(), c.settings().on(now.atZone(zone).toLocalDate()),
            c.device.isDoNotDisturb(), reminder.ignoreDnd,
            // Every check of a session is a new question; a due occurrence gets the clear signal once an hour.
            clearDue = session != null || strictness != Strictness.CLEAR ||
                Escalation.clearDue(lastClearSignal(occurrence), occurrence.currentAt, now, ReminderEngine.EARLY_TOLERANCE),
        )
        if (session == null && level == AlarmLevel.CLEAR) repo.addEvent(Event(occurrenceId = occurrence.id, at = now, type = EventType.CLEAR_SIGNAL))
        return Ring(view, level).also { c.pending += it }
    }

    private suspend fun lastClearSignal(occurrence: Occurrence): Instant? =
        repo.events(occurrence.id).filter { it.type == EventType.CLEAR_SIGNAL }.maxOfOrNull { it.at }

    companion object {
        /** Resolved occurrences looked at for the stuck streak (S8). */
        private const val ASK_HISTORY = 10
        /** Enough resolved occurrences for a week of six times a day. */
        private const val MINIMUM_HISTORY = 60
        /** Resolved occurrences looked at for the average session (D6); not every one was a session. */
        private const val SESSION_HISTORY = 30
    }
}
