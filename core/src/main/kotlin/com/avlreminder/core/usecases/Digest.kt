package com.avlreminder.core.usecases

import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.rules.DayPlan
import com.avlreminder.core.rules.DayStatus
import com.avlreminder.core.rules.GoalDay
import com.avlreminder.core.rules.ScheduleRules
import com.avlreminder.core.rules.WeekStatus
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A silent notification with the day at a glance (Anf. O1, design 12.3 point 8). */
data class Digest(val title: String, val lines: List<String>)

object Digests {
    private val time = DateTimeFormatter.ofPattern("HH:mm")

    /** What is still due today; several times a day each time still to come (VS1), a day goal in one line ([goals], see [goalLines]). */
    fun morning(today: Today, zone: ZoneId, goals: List<String> = emptyList()): Digest {
        val day = { e: Entry -> e.occurrence.currentAt.atZone(zone).toLocalDate() }
        val later = today.dueNow.flatMap { e -> times(e, day(e), zone).drop(1).map { it to e } } +
            today.laterToday.flatMap { e -> times(e, day(e), zone).map { it to e } }
        val lines = today.dueNow.filter { it.reminder.schedule !is Schedule.DayGoal }.map { "jetzt: ${it.reminder.title}" } +
            goals +
            today.overdue.map { "überfällig: ${it.reminder.title}" } +
            later.sortedBy { it.first }.map { (at, e) -> "${time.format(at.atZone(zone))} ${e.reminder.title}" } +
            today.waiting.map { "zuhause: ${it.reminder.title}" }
        val reminders = (today.dueNow + today.overdue + today.laterToday + today.waiting).map { it.reminder.id }.distinct()
        val title = when (val n = reminders.size) {
            0 -> "Heute steht nichts an"
            1 -> "Heute: 1 Reminder"
            else -> "Heute: $n Reminder"
        }
        return Digest(title, lines)
    }

    /** Looking back on today, the weekly goals and what comes tomorrow. */
    fun evening(
        today: Today, weeks: List<Pair<Reminder, WeekStatus>>, now: Instant, zone: ZoneId, goals: List<String> = emptyList(),
    ): Digest {
        val done = today.resolved.count { it.occurrence.isOwnDone }
        val missed = today.resolved.count { it.occurrence.resolution == Resolution.MISSED }
        val open = today.dueNow.size + today.laterToday.size
        val title = buildList {
            add("Heute $done erledigt")
            if (missed > 0) add("$missed verpasst")
            if (open > 0) add("$open offen")
        }.joinToString(", ")
        val tomorrow = now.atZone(zone).toLocalDate().plusDays(1)
        val next = (today.dueNow + today.laterToday + today.upcoming).flatMap { e -> times(e, tomorrow, zone).map { it to e } }
        val lines = goals + weeks.map { (r, w) -> "${r.title}: ${week(w)}" } +
            next.sortedBy { it.first }.map { (at, e) -> "morgen ${time.format(at.atZone(zone))} ${e.reminder.title}" }
        return Digest(title, lines)
    }

    /** The day goals of the overview, a line each. */
    fun goalLines(goals: List<Pair<Reminder, DayStatus>>, now: Instant): List<String> = goals.map { (r, s) -> "${r.title}: ${day(s, now)}" }

    /** "2 von 5 · noch 45 min Luft" (7.37): a day goal on "Heute" and in the overview. */
    fun day(s: DayStatus, now: Instant): String {
        val plan = s.plan
        val next = s.next
        val today = next != null && next.atZone(plan.zone).toLocalDate() == plan.day
        val detail = when {
            plan.missing == 0 -> "geschafft"
            s.ended || !today -> if (plan.done >= plan.goal.target.success) "Minimum geschafft" else "heute nicht mehr"
            next > now -> "nächstes ab ${time.format(next.atZone(plan.zone))}"
            else -> plan.slack(now)?.let { "noch ${minutes(it)} Luft" }
        }
        return listOfNotNull(count(plan), detail, if (today && !s.ended) atMost(plan, maxOf(now, next)) else null).joinToString(" · ")
    }

    /**
     * "2 von 5 · spätestens 16:00" for the notification. A time of day, as "noch 30 min" would stay
     * there and be wrong soon.
     */
    fun notice(plan: DayPlan, now: Instant): String =
        listOfNotNull(count(plan), plan.latestAt(now)?.let { "spätestens ${time.format(it.atZone(plan.zone))}" }, atMost(plan, now)).joinToString(" · ")

    private fun count(plan: DayPlan) = "${plan.done} von ${plan.goal.count}"

    /** Only once the goal is out of reach. */
    private fun atMost(plan: DayPlan, at: Instant) = plan.possible(at).takeIf { it < plan.goal.count }?.let { "heute höchstens $it" }

    /** "45 min", "2 h", "2 h 5 min"; begun minutes count, so at the end it says 1 min, not 0. */
    private fun minutes(d: Duration): String {
        val m = d.plusSeconds(59).toMinutes()
        return listOfNotNull("${m / 60} h".takeIf { m >= 60 }, "${m % 60} min".takeIf { m % 60 != 0L || m == 0L }).joinToString(" ")
    }

    /** "diese Woche 4 von 7 Tagen geschafft": the days of the week that are over or made (7.37 F1). */
    fun days(days: List<GoalDay>): String? {
        val counted = days.filter { it.made || it.failed }
        return if (counted.isEmpty()) null else "${counted.count { it.made }} von ${counted.size} ${if (counted.size == 1) "Tag" else "Tagen"} geschafft"
    }

    /**
     * The times of [e] on [day], from its open occurrence on: once a day just that one, several
     * times a day also the following ones from the schedule (VS1).
     */
    private fun times(e: Entry, day: LocalDate, zone: ZoneId): List<Instant> =
        if (e.reminder.schedule is Schedule.DayGoal) emptyList()
        else generateSequence(e.occurrence.currentAt) { ScheduleRules.nextTime(e.reminder.schedule, it, zone) }
            .takeWhile { it.atZone(zone).toLocalDate() <= day }
            .filter { it.atZone(zone).toLocalDate() == day }
            .toList()

    /** "2 von 3–4, Minimum erreicht". */
    fun week(w: WeekStatus): String {
        val target = if (w.goal.max > w.goal.target) "${w.goal.target}–${w.goal.max}" else "${w.goal.target}"
        val state = when {
            w.reached -> "Ziel erreicht"
            w.minimumReached -> "Minimum erreicht"
            w.tight -> "knapp"
            else -> null
        }
        return listOfNotNull("${w.done} von $target", state).joinToString(", ")
    }
}
