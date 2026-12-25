package com.avlreminder.core.rules

import com.avlreminder.core.model.DayTarget
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * One [day] of a day goal (Anf. 7.37, design.md 10.3): its allowed times and how often it was [done]
 * that day. Everything follows from these; nothing of it is stored. A time is lost from the moment
 * it is reached: at 16:00 sharp "spätestens 16:00" is over.
 */
data class DayPlan(
    val goal: Schedule.DayGoal,
    val day: LocalDate,
    val zone: ZoneId,
    val done: Int = 0,
    /** The last time it was done, also on another day: the gap counts from here. */
    val lastDoneAt: Instant? = null,
) {
    /** The allowed times as [from, until]; the hour missing in March may move a beginning past its end. */
    val windows: List<Pair<Instant, Instant>> = goal.windowsOn(day.dayOfWeek)
        .map { w -> day.atTime(w.from).atZone(zone).toInstant().let { it to maxOf(it, day.atTime(w.until).atZone(zone).toInstant()) } }
        .sortedBy { it.first }

    /** The first allowed time of the day. */
    val begin: Instant get() = windows.first().first

    /** The day is over at the end of the last window, whatever the end of the day in the settings is. */
    val end: Instant get() = windows.maxOf { it.second }

    private val gap: Duration get() = Duration.ofMinutes(goal.gapMinutes.toLong())

    /** How often it still has to be done. */
    val missing: Int get() = (goal.count - done).coerceAtLeast(0)

    /** [at], in a quiet time its end; null after the last window. */
    fun allowedFrom(at: Instant): Instant? = windows.firstOrNull { at < it.second }?.let { maxOf(at, it.first) }

    /** The end of the window [at] lies in, of the next one in a quiet time, of the last one after it. */
    fun windowEnd(at: Instant): Instant = windows.firstOrNull { at < it.second }?.second ?: end

    /**
     * The latest time to start so that [times] times still fit: a gap back each from the end; in a
     * quiet time its beginning. Null if so many never fit.
     */
    fun latest(times: Int): Instant? {
        var at = end
        repeat(times - 1) {
            val before = at.minus(gap)
            at = windows.lastOrNull { it.first <= before }?.let { minOf(before, it.second) } ?: return null
        }
        return at
    }

    /** How many of the missing times still fit after [at]. */
    fun left(at: Instant): Int = (missing downTo 1).firstOrNull { n -> latest(n)?.let { it > at } == true } ?: 0

    /** How often it can be done that day at most, those done included. */
    fun possible(at: Instant): Int = done + left(at)

    /** "spätestens": until then nothing more is lost; null if nothing is possible any more. */
    fun latestAt(at: Instant): Instant? = left(at).takeIf { it > 0 }?.let(::latest)

    /** From then on it rings instead of only showing a notice. */
    fun warnFrom(at: Instant): Instant? = latestAt(at)?.minus(Duration.ofMinutes(goal.warn.toLong()))

    /** Time is short: it rings with the strictness of the reminder. */
    fun tight(at: Instant): Boolean = warnFrom(at)?.let { at >= it } == true

    /** "noch 45 min Luft": the time until something is lost. */
    fun slack(at: Instant): Duration? = latestAt(at)?.let { Duration.between(at, it) }

    /** Going on at [to] instead of [from] costs one time or more. */
    fun costs(from: Instant, to: Instant): Boolean = left(to) < left(from)

    /** Done [now] it is sooner than the gap: how long ago the last time was; null if it is not. */
    fun tooSoon(now: Instant): Duration? = lastDoneAt?.takeIf { now < it.plus(gap) }?.let { Duration.between(it, now) }
}

/** How a day of a day goal ended (F1, F3). */
enum class DayResult {
    GOAL, MINIMUM,
    /** Not reached. */
    MISSED,
    /** "Heute nicht mehr" below the minimum: keeps the series, but is no success. */
    SKIPPED,
    /** Says nothing: the first day, a pause, or done often enough but without proof. */
    NEUTRAL,
}

/** One day of a day goal, looking back; [result] null: it is still running. */
data class GoalDay(val date: LocalDate, val done: Int, val target: DayTarget, val result: DayResult?) {
    val made: Boolean get() = result == DayResult.GOAL || result == DayResult.MINIMUM
    val failed: Boolean get() = result == DayResult.MISSED || result == DayResult.SKIPPED
}

/**
 * "Passt das Ziel noch?" (F4): [failed] of the last [of] days were not made, usually it is done
 * [usual] times. What fits as an answer: a [lower] goal, an earlier warning ([warn] minutes) or one
 * step [stricter]; null if there is nothing to offer.
 */
data class DayGoalHint(
    val reminder: Reminder,
    val failed: Int,
    val of: Int,
    val usual: Int,
    val lower: Schedule.DayGoal?,
    val warn: Schedule.DayGoal?,
    val stricter: Strictness?,
)

/** What the card was answered with; [TIMES] opens the form at the allowed times. */
enum class DayGoalAnswer { LOWER, TIMES, WARN, STRICTER, KEEP }

/**
 * Where a day goal stands today: "Heute", the overview. [plan] is today's, [ended]: nothing more
 * today ("Heute nicht mehr", missed); [next]: when the open occurrence is due, null without one.
 */
data class DayStatus(val plan: DayPlan, val ended: Boolean, val next: Instant?)

/** Day goals (T1e, 7.37): when it is due next, and how the days went. */
object DayGoals {
    /** What the form starts with. */
    val DEFAULT = Schedule.DayGoal(count = 3, minimum = 2, gapMinutes = 180, windows = listOf(TimeWindow(LocalTime.of(8, 0), LocalTime.of(22, 0))))

    /** This many of the last [HINT_DAYS] days not made bring the card. */
    const val HINT_FAILED = 3
    const val HINT_DAYS = 7
    /** Every answer keeps the card away this long. */
    const val QUIET_DAYS = 14L
    /** Resolved occurrences that surely hold a day: twelve times and what was changed. */
    const val DAY_HISTORY = 60
    /** The same for the days of the card. */
    const val HINT_HISTORY = 200

    /**
     * When it is due next: a gap after [lastDoneAt], in a quiet time at its end; the next day once
     * the goal is reached or the day has [ended].
     */
    fun nextDue(goal: Schedule.DayGoal, now: Instant, zone: ZoneId, doneToday: Int, lastDoneAt: Instant?, ended: Boolean): Instant {
        val today = now.atZone(zone).toLocalDate()
        val earliest = maxOf(now, lastDoneAt?.plus(Duration.ofMinutes(goal.gapMinutes.toLong())) ?: now)
        return generateSequence(if (ended || doneToday >= goal.count) today.plusDays(1) else today) { it.plusDays(1) }
            .firstNotNullOf { DayPlan(goal, it, zone).allowedFrom(earliest) }
    }

    /** How often it was done on [day]; done without proof counts here, as it must not be done again so soon. */
    fun doneOn(resolved: List<Occurrence>, day: LocalDate, zone: ZoneId): Int =
        resolved.count { it.isOwnDone && it.dayDone(zone) == day }

    /** [day] is over: missed at its end or "Heute nicht mehr". Doing it once more does not begin it again. */
    fun ended(resolved: List<Occurrence>, day: LocalDate, zone: ZoneId): Boolean = resolved.any {
        it.dayTarget != null && it.state == OccurrenceState.CLOSED && it.dayDue(zone) == day && it.note !in RESTARTS
    }

    /** Today of a day goal, from its [open] occurrence and the [resolved] ones. */
    fun status(goal: Schedule.DayGoal, open: Occurrence?, resolved: List<Occurrence>, now: Instant, zone: ZoneId): DayStatus {
        val today = now.atZone(zone).toLocalDate()
        return DayStatus(plan(goal, today, resolved, zone), ended(resolved, today, zone), open?.currentAt)
    }

    /** [day] with what was done on it. */
    fun plan(goal: Schedule.DayGoal, day: LocalDate, resolved: List<Occurrence>, zone: ZoneId): DayPlan =
        DayPlan(goal, day, zone, doneOn(resolved, day, zone), resolved.filter { it.isOwnDone }.mapNotNull { it.resolvedAt }.maxOrNull())

    /**
     * The days of a day goal, oldest first, from its [resolved] occurrences. KRITISCH: with the
     * target each day had, so that a lowered goal does not turn old failures into successes.
     */
    fun days(resolved: List<Occurrence>, now: Instant, zone: ZoneId): List<GoalDay> {
        val own = resolved.filter { it.dayTarget != null && it.resolvedAt != null }.sortedBy { it.resolvedAt }
        val today = now.atZone(zone).toLocalDate()
        val byDay = own.groupBy { if (it.isOwnDone) it.dayDone(zone)!! else it.dayDue(zone) }.toSortedMap()
        // A pause covers every day from the time left open to the day it was switched on again.
        val paused = own.filter { it.note == SkipReasons.PAUSED && !it.isOwnDone }.map { it.dayDue(zone)..it.dayDone(zone)!! }
        return byDay.map { (day, list) ->
            val target = list.last().dayTarget!!
            val done = list.count { it.isOwnDone }
            val counted = list.count { it.resolution == Resolution.GOAL || it.resolution == Resolution.MINIMUM }
            val closed = list.filter { !it.isOwnDone }
            val result = when {
                counted >= target.count -> DayResult.GOAL
                counted >= target.success -> DayResult.MINIMUM
                day >= today && !ended(list, day, zone) -> null
                done >= target.success || day == byDay.firstKey() || paused.any { day in it } -> DayResult.NEUTRAL
                closed.any { it.resolution == Resolution.SKIPPED && it.note == SkipReasons.EMERGENCY } -> DayResult.NEUTRAL
                closed.any { it.resolution == Resolution.SKIPPED && it.note !in SkipReasons.SYSTEM } -> DayResult.SKIPPED
                // Also without a missed occurrence: after the last time nothing fitted any more.
                else -> DayResult.MISSED
            }
            GoalDay(day, done, target, result)
        }
    }

    /**
     * The card for [reminder], or null. Only days after [Reminder.hintQuietUntil] count, so an
     * answer starts the count anew.
     */
    fun hint(reminder: Reminder, resolved: List<Occurrence>, now: Instant, zone: ZoneId): DayGoalHint? {
        val goal = reminder.schedule as? Schedule.DayGoal ?: return null
        val quiet = reminder.hintQuietUntil
        if (!reminder.active || (quiet != null && now < quiet)) return null
        val last = days(resolved, now, zone)
            .filter { (it.made || it.failed) && (quiet == null || it.date >= quiet.atZone(zone).toLocalDate()) }
            .takeLast(HINT_DAYS)
        val failed = last.count { it.failed }
        if (failed < HINT_FAILED) return null
        val usual = last.map { it.done }.sorted()[last.size / 2]
        val fewer = usual.coerceAtLeast(Schedule.DayGoal.MIN_COUNT)
        val longer = minOf(goal.warnMinutes * 2, Schedule.DayGoal.MAX_WARN)
        return DayGoalHint(
            reminder, failed, last.size, usual,
            lower = if (fewer < goal.count) goal.copy(count = fewer, minimum = goal.minimum?.coerceAtMost(fewer)) else null,
            warn = goal.copy(warnMinutes = longer).takeIf { it.warn > goal.warn },
            stricter = Strictness.entries.getOrNull(reminder.strictness.ordinal + 1)
                ?.takeIf { Validation.problems(reminder.copy(strictness = it)).isEmpty() },
        )
    }

    // --- For the form ----------------------------------------------------------------------

    /** Suggested minimum for [count]: a bit more than half (5 → 3). */
    fun suggestedMinimum(count: Int): Int = count / 2 + 1

    /** [count] in the form: a suggested minimum follows it, an own one only stays within it. */
    fun withCount(goal: Schedule.DayGoal, count: Int): Schedule.DayGoal = goal.copy(
        count = count,
        minimum = goal.minimum?.let { if (it == suggestedMinimum(goal.count)) suggestedMinimum(count) else minOf(it, count) },
    )

    /** "+ Ruhephase": an hour in the middle of the longest window; null if there is no room or enough of them. */
    fun withQuiet(windows: List<TimeWindow>): List<TimeWindow>? {
        val longest = windows.maxByOrNull { Duration.between(it.from, it.until) } ?: return null
        if (windows.size >= Schedule.DayGoal.MAX_WINDOWS || Duration.between(longest.from, longest.until) < Duration.ofHours(3)) return null
        val middle = longest.from.plus(Duration.between(longest.from, longest.until).dividedBy(2)).withMinute(0)
        return windows.flatMap { if (it == longest) listOf(TimeWindow(it.from, middle), TimeWindow(middle.plusHours(1), it.until)) else listOf(it) }
    }

    /** How often it fits into [windows] with the gap of [goal]. */
    fun fits(goal: Schedule.DayGoal, windows: List<TimeWindow>): Int =
        generateSequence(1) { it + 1 }.takeWhile { sample(goal, windows).latest(it) != null }.count()

    /** Until when the first time of the day must be done; null if the goal does not fit. */
    fun firstLatest(goal: Schedule.DayGoal, windows: List<TimeWindow>): LocalTime? =
        sample(goal, windows).latest(goal.count)?.atZone(ZoneOffset.UTC)?.toLocalTime()

    /** Some day without a clock change. */
    private fun sample(goal: Schedule.DayGoal, windows: List<TimeWindow>) =
        DayPlan(goal.copy(windows = windows, weekend = null), LocalDate.EPOCH, ZoneOffset.UTC)

    /** Problems that prevent saving (F5: what does not go with it in the first version). */
    fun problems(reminder: Reminder, goal: Schedule.DayGoal): List<String> = buildList {
        val g = Schedule.DayGoal
        if (goal.count !in g.MIN_COUNT..g.MAX_COUNT) add("Tagesziel ${g.MIN_COUNT} bis ${g.MAX_COUNT} Mal")
        if (goal.minimum != null && goal.minimum !in 1..goal.count) add("Minimum 1 bis zum Tagesziel")
        if (goal.gapMinutes !in g.MIN_GAP..g.MAX_GAP) add("Mindestabstand ${g.MIN_GAP} min bis ${g.MAX_GAP / 60} h")
        if (goal.warnMinutes !in g.MIN_WARN..g.MAX_WARN) add("Alarm ${g.MIN_WARN} bis ${g.MAX_WARN} min vorher")
        val times = listOf("" to goal.windows) + listOfNotNull(goal.weekend?.let { " am Wochenende" to it })
        times.forEach { (name, windows) ->
            if (windows.size !in 1..g.MAX_WINDOWS) add("Ein bis ${g.MAX_WINDOWS} erlaubte Zeiträume$name")
            else if (windows.any { it.until <= it.from }) add("Erlaubte Zeiten$name: Ende nach dem Beginn")
            else if (windows.zipWithNext().any { (a, b) -> b.from <= a.until }) add("Erlaubte Zeiten$name: nacheinander, mit Ruhe dazwischen")
        }
        if (isEmpty()) times.forEach { (name, windows) ->
            fits(goal, windows).let { if (it < goal.count) add("In die erlaubten Zeiten$name passen mit diesem Abstand nur $it Mal") }
        }
        val without = listOfNotNull(
            "Sitzung".takeIf { reminder.session != null }, "Vorrat".takeIf { reminder.isStock },
            "Ankunft".takeIf { reminder.arrival != null }, "Vorab-Reminder".takeIf { reminder.preNotice != null },
            "Teilschritt".takeIf { reminder.minimum != null || reminder.solvedBlockerIsMinimum },
        )
        if (without.isNotEmpty()) add("Tagesziel noch nicht mit: ${without.joinToString(", ")}")
    }

    /** After these the day goes on: the open occurrence only made place for a new one. */
    private val RESTARTS = setOf(SkipReasons.PAUSED, SkipReasons.SCHEDULE_CHANGED)

    private fun Occurrence.dayDone(zone: ZoneId): LocalDate? = countedAt?.atZone(zone)?.toLocalDate()
    private fun Occurrence.dayDue(zone: ZoneId): LocalDate = dueAt.atZone(zone).toLocalDate()
}

/** The allowed times on this weekday. */
fun Schedule.DayGoal.windowsOn(day: DayOfWeek): List<TimeWindow> = weekend?.takeIf { day in AlertSettings.WEEKEND } ?: windows
