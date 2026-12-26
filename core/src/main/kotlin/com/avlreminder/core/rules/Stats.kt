package com.avlreminder.core.rules

import com.avlreminder.core.model.Character
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** How occurrences ended in one period (Anf. P1); [early] were done before the reminder (V5). */
data class Counts(
    val goal: Int = 0,
    val minimum: Int = 0,
    val noProof: Int = 0,
    val skipped: Int = 0,
    val missed: Int = 0,
    val dropped: Int = 0,
    val early: Int = 0,
    /** Sessions aborted (7.11 D3). */
    val aborted: Int = 0,
) {
    val done: Int get() = goal + minimum
}

enum class StreakUnit { DAYS, WEEKS, TIMES }

/** [current] includes a running week that already reached its minimum. */
data class Streak(val unit: StreakUnit, val current: Int, val best: Int)

data class ReminderStats(
    val week: Counts,
    val month: Counts,
    val year: Counts,
    val total: Counts,
    /** null for one-off reminders. */
    val streak: Streak?,
    /** The days of this week, only with a day goal (7.37 F1). */
    val days: List<GoalDay>? = null,
)

object Stats {

    /** A reminder with only one occurrence has neither numbers nor a streak (P1c). */
    fun exist(reminder: Reminder): Boolean = !reminder.schedule.single

    /** Where the numbers say something: shown at the top of the form, otherwise under "Mehr" (P1c, 2026-12-26). */
    fun prominent(reminder: Reminder): Boolean = exist(reminder) &&
        (reminder.character == Character.OVERCOME || reminder.weeklyGoal != null || reminder.session != null || reminder.schedule is Schedule.DayGoal)

    /** [resolved]: the reminder's resolved occurrences, in any order. */
    fun of(reminder: Reminder, resolved: List<Occurrence>, now: Instant, zone: ZoneId): ReminderStats {
        val own = resolved.filter { it.reminderId == reminder.id && !it.isOpen && it.resolvedAt != null }
        val today = now.atZone(zone).toLocalDate()
        fun since(from: LocalDate) = counts(own.filter { !it.countedAt!!.atZone(zone).toLocalDate().isBefore(from) })
        return ReminderStats(
            week = since(Weeks.start(today)),
            month = since(today.withDayOfMonth(1)),
            year = since(today.withDayOfYear(1)),
            total = counts(own),
            streak = streak(reminder, own, now, zone),
            days = if (reminder.schedule is Schedule.DayGoal) DayGoals.days(own, now, zone).filter { it.date in Weeks.start(today)..today } else null,
        )
    }

    fun counts(occurrences: List<Occurrence>): Counts = Counts(
        goal = occurrences.count { it.resolution == Resolution.GOAL },
        minimum = occurrences.count { it.resolution == Resolution.MINIMUM },
        noProof = occurrences.count { it.resolution == Resolution.NO_PROOF },
        skipped = occurrences.count { it.resolution == Resolution.SKIPPED },
        missed = occurrences.count { it.resolution == Resolution.MISSED },
        dropped = occurrences.count { it.resolution == Resolution.DROPPED },
        early = occurrences.count { it.isOwnDone && it.resolvedAt!! < it.dueAt },
        aborted = occurrences.count { it.resolution == Resolution.ABORTED },
    )

    /**
     * Serien (design 12.3, point 6; Anf. P1b). Goal and minimum extend the series; skipped,
     * dropped and done without proof keep it. A miss uses the joker of its period (week for days,
     * month for weeks and times), a second one in the same period ends the series.
     */
    fun streak(reminder: Reminder, resolved: List<Occurrence>, now: Instant, zone: ZoneId): Streak? {
        val goal = reminder.weeklyGoal
        return when {
            goal != null -> weekStreak(reminder, resolved, now, zone)
            // Per day too, with its own minimum; "Heute nicht mehr" keeps the series (7.37 F1, F3).
            reminder.schedule is Schedule.DayGoal ->
                run(StreakUnit.DAYS, DayGoals.days(resolved, now, zone).mapNotNull { day ->
                    val outcome = when (day.result) {
                        null -> return@mapNotNull null
                        DayResult.GOAL, DayResult.MINIMUM -> Outcome.COUNT
                        DayResult.MISSED -> Outcome.MISS
                        DayResult.SKIPPED, DayResult.NEUTRAL -> Outcome.KEEP
                    }
                    Step(outcome, Weeks.start(day.date))
                })
            // Per day: one time done is enough, a day only misses if nothing counted (VS1).
            reminder.schedule is Schedule.Daily || reminder.schedule is Schedule.Weekdays ->
                run(StreakUnit.DAYS, resolved.groupBy { it.dueAt.atZone(zone).toLocalDate() }.toSortedMap().map { (day, list) ->
                    val outcomes = list.map { outcome(it.resolution) }
                    val outcome = when {
                        Outcome.COUNT in outcomes -> Outcome.COUNT
                        Outcome.MISS in outcomes -> Outcome.MISS
                        else -> Outcome.KEEP
                    }
                    Step(outcome, Weeks.start(day))
                })
            reminder.schedule is Schedule.AfterDone ->
                run(StreakUnit.TIMES, resolved.sortedBy { it.dueAt }.map { o ->
                    val due = o.dueAt.atZone(zone).toLocalDate()
                    val late = o.isOwnDone &&
                        ChronoUnit.DAYS.between(due, o.resolvedAt!!.atZone(zone).toLocalDate()) > 1
                    Step(if (late) Outcome.MISS else outcome(o.resolution), due.withDayOfMonth(1))
                })
            else -> null
        }
    }

    private enum class Outcome { COUNT, KEEP, MISS }

    /** One unit of a series and the period its joker belongs to. */
    private data class Step(val outcome: Outcome, val period: LocalDate)

    private fun outcome(resolution: Resolution?) = when (resolution) {
        Resolution.GOAL, Resolution.MINIMUM -> Outcome.COUNT
        // An aborted session breaks the series like a miss (design.md 3.1).
        Resolution.MISSED, Resolution.ABORTED -> Outcome.MISS
        else -> Outcome.KEEP
    }

    /** Weeks with the minimum count; a week below it with a miss is a miss, otherwise neutral. */
    private fun weekStreak(reminder: Reminder, resolved: List<Occurrence>, now: Instant, zone: ZoneId): Streak {
        val goal = reminder.weeklyGoal!!
        val thisWeek = Weeks.start(now.atZone(zone).toLocalDate())
        val byWeek = resolved.groupBy { Weeks.start(it.countedAt!!.atZone(zone).toLocalDate()) }
        val steps = byWeek.keys.sorted().mapNotNull { week ->
            val list = byWeek.getValue(week)
            val done = list.count { it.resolution == Resolution.GOAL || it.resolution == Resolution.MINIMUM }
            when {
                done >= goal.minimum -> Step(Outcome.COUNT, week.withDayOfMonth(1))
                // The running week can still make it.
                week == thisWeek -> null
                list.any { it.resolution == Resolution.MISSED || it.resolution == Resolution.ABORTED } -> Step(Outcome.MISS, week.withDayOfMonth(1))
                else -> Step(Outcome.KEEP, week.withDayOfMonth(1))
            }
        }
        return run(StreakUnit.WEEKS, steps)
    }

    private fun run(unit: StreakUnit, steps: List<Step>): Streak {
        var current = 0
        var best = 0
        var jokerUsedIn: LocalDate? = null
        for (step in steps) {
            when (step.outcome) {
                Outcome.COUNT -> current++
                Outcome.KEEP -> {}
                Outcome.MISS -> if (jokerUsedIn != step.period) jokerUsedIn = step.period else current = 0
            }
            best = maxOf(best, current)
        }
        return Streak(unit, current, best)
    }
}
