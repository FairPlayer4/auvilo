package com.avlreminder.core.usecases

import com.avlreminder.core.model.Blocker
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.rules.AlarmLevel
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.rules.SessionAnswer
import com.avlreminder.core.rules.Sessions
import com.avlreminder.core.rules.StockItem
import com.avlreminder.core.rules.StockView
import java.time.Duration
import com.avlreminder.core.rules.WeekStatus
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Everything the alarm screen and the notification show about an open occurrence, with the
 * limits already evaluated: one place for what one may do now.
 */
data class AlarmView(
    val reminder: Reminder,
    val occurrence: Occurrence,
    val minimumAllowed: Boolean,
    /** null = unlimited. */
    val minimumsLeft: Int?,
    val canPostpone: Boolean,
    /** null = unlimited. */
    val postponesLeft: Int?,
    /** Snooze buttons that stay before the end of the day. */
    val snooze: List<Int> = emptyList(),
    /** Current "Startklar" answers. */
    val prep: Map<Int, PrepAnswer> = emptyMap(),
    val lastProofText: String? = null,
    /** Opened before the reminder is due ("vorab erledigen"): only done and minimum. */
    val early: Boolean = false,
    /** Checklist items done: in this occurrence; several times a day over the times (VS1). */
    val done: Set<Long> = emptySet(),
    /** Those of [done] the other person of a shared reminder ticked. */
    val doneByOther: Set<Long> = emptySet(),
    /** "Rest auf morgen": free after an item today, otherwise a postponement; not several times a day. */
    val canDeferRest: Boolean = false,
    /** The week so far, for a reminder with a weekly goal. */
    val week: WeekStatus? = null,
    /** "Blocker gelöst" may close it as the minimum (S7). */
    val blockerSolved: Boolean = false,
    /** It got stuck several times in a row: ask "Was hält dich gerade ab?" (S8). */
    val askBlocker: Boolean = false,
    /** A deadline's next window from tomorrow on ("Auf morgen", not a postponement). */
    val tomorrow: Instant? = null,
    /** A deadline not yet passed: postponing must stay before it. */
    val deadline: Instant? = null,
    /** Several times a day (VS1): postponing must stay before the next time. */
    val nextTime: Instant? = null,
    /** Open blockers of the reminder. */
    val blockers: List<Blocker> = emptyList(),
    /** When it would count as missed (end of the day, next time, end of the window): "heute später" stays before (7.32 VB2). */
    val missedAt: Instant? = null,
    /** Taken back after a completion with complete proof: done again without a new one (Anf. 7.31). */
    val proofCarried: Boolean = false,
    /** "Ich starte jetzt" is offered (Anf. 7.11 D1), also before it is due (7.20 V2). */
    val canStart: Boolean = false,
    /** The running session; the alarm is then a check or the last reminder. */
    val session: SessionView? = null,
    /** A limit per week or month is used up: from then on postponing works again (Z2b). */
    val postponeAgainAt: Instant? = null,
    /** "Fertig"/"Erledigt" is possible; with a stock only in a session of the goal duration (7.13 C10i). */
    val canComplete: Boolean = true,
    /** The points of a stock (7.13 C10); null for every other checklist. */
    val stock: StockView? = null,
    /** "Ich starte in … min" (7.13 C10c); empty if it is not possible or past the end of the day. */
    val startLater: List<Int> = emptyList(),
) {
    /** Tomorrow (counted from [now]) at the time of day the occurrence was due: "Rest auf morgen", "Morgen". */
    fun tomorrowAtDueTime(now: Instant, zone: ZoneId): Instant =
        now.atZone(zone).toLocalDate().plusDays(1).atTime(occurrence.dueAt.atZone(zone).toLocalTime()).atZone(zone).toInstant()

    /**
     * Where "Verschieben" can move the occurrence at [now]. In advance (7.32 VB2) +30 min, +1 and
     * +2 h from the planned time (18:00 "+1 Std" is 19:00, whenever one taps), each only before
     * it would count as missed; otherwise in an hour and this evening at [EVENING] if that is more
     * than half an hour ahead. Always tomorrow at the time it was due ([tomorrowAtDueTime]). Only
     * targets after [now], before the [deadline] and before the [nextTime].
     */
    fun postponeTargets(now: Instant, zone: ZoneId): List<PostponeTarget> = buildList {
        if (early) {
            listOf(PostponeTarget.Kind.PLUS_30 to 30L, PostponeTarget.Kind.PLUS_60 to 60L, PostponeTarget.Kind.PLUS_120 to 120L)
                .forEach { (kind, minutes) ->
                    val at = occurrence.currentAt.plus(Duration.ofMinutes(minutes))
                    if (missedAt == null || at < missedAt) add(PostponeTarget(kind, at))
                }
        } else {
            add(PostponeTarget(PostponeTarget.Kind.IN_AN_HOUR, now.plus(Duration.ofHours(1))))
            val evening = now.atZone(zone).toLocalDate().atTime(EVENING).atZone(zone).toInstant()
            if (evening > now.plus(Duration.ofMinutes(30))) add(PostponeTarget(PostponeTarget.Kind.EVENING, evening))
        }
        add(PostponeTarget(PostponeTarget.Kind.TOMORROW, tomorrowAtDueTime(now, zone)))
    }.filter { it.at > now && (deadline == null || it.at < deadline) && (nextTime == null || it.at < nextTime) }

    /** The first open checklist item; a stock is worked on in sessions, not ticked off one by one. */
    val nextItem: ChecklistItem? get() = if (stock != null) null else reminder.checklist.firstOrNull { it.id !in done }

    /** The points of the stock a start now would take: those chosen before, otherwise the suggested one (C10b). */
    val chosen: List<StockItem>
        get() = stock?.let { s -> occurrence.picked.mapNotNull { s.item(it) }.filter { !it.done }.ifEmpty { listOfNotNull(s.suggested) } }.orEmpty()

    /**
     * No photo, text or audio to give, which only the alarm screen can take: without it (notification,
     * watch) "done" would always count as without proof.
     */
    val withoutProof: Boolean get() = !reminder.proof.needsEvidence

    /** Done without the alarm screen. */
    val quickDone: Boolean get() = withoutProof && canComplete

    /** "Teilschritt" without the alarm screen: allowed and no proof to give (Review-Lauf 6). */
    val quickMinimum: Boolean get() = minimumAllowed && withoutProof

    /** The reminder has a minimum, but its weekly limit is used up. */
    val minimumUsedUp: Boolean get() = reminder.hasMinimum && !minimumAllowed

    /**
     * The answers of the running session ([Sessions.answers]); "Teilschritt" with a minimum even
     * when its weekly limit is used up – the screen shows it, [minimumAllowed] says whether it works.
     */
    val sessionAnswers: List<SessionAnswer>
        get() = session?.let { Sessions.answers(it.final, it.suggestion, reminder.hasMinimum, canComplete) }.orEmpty()

    /**
     * [sessionAnswers] at [now], for the screen that stays open: with a stock "Fertig" appears the
     * moment the goal duration is reached. The others keep the order they were opened with.
     */
    fun sessionAnswers(now: Instant): List<SessionAnswer> = session.let {
        if (it == null || stock == null || !Lifecycle.canComplete(reminder, occurrence, now)) sessionAnswers
        else Sessions.answers(it.final, SessionAnswer.DONE, reminder.hasMinimum)
    }

    /** "Ich starte um …" (C10c): the next [time] after [now]; null if that is past the end of the day. */
    fun startAt(time: LocalTime, now: Instant, zone: ZoneId): Instant? {
        val today = now.atZone(zone).toLocalDate()
        val at = listOf(today, today.plusDays(1)).map { it.atTime(time).atZone(zone).toInstant() }.first { it > now }
        return at.takeIf { missedAt == null || it < missedAt }
    }

    companion object {
        /** "Heute Abend" when postponing. */
        val EVENING: LocalTime = LocalTime.of(20, 30)
    }
}

/** A running session as the check, the session screen and its notification show it (7.11). */
data class SessionView(
    val startedAt: Instant,
    /** When the maximum duration is reached (D5). */
    val maxAt: Instant,
    /** The last reminder: only the answers that end it (D5). */
    val final: Boolean,
    /** The answer the durations suggest (D4). */
    val suggestion: SessionAnswer,
    /** The average of the last sessions done (D6); null without any. */
    val average: Duration?,
    /** Its interval: "Noch dran" asks again after it. */
    val checkMinutes: Int,
    /** The point of the stock worked on; null without a stock or between two points. */
    val current: Long? = null,
)

/** Something that has to ring now, and how loud. */
/** A target of "Verschieben" ([AlarmView.postponeTargets]); the screen names it. */
data class PostponeTarget(val kind: Kind, val at: Instant) {
    enum class Kind { PLUS_30, PLUS_60, PLUS_120, IN_AN_HOUR, EVENING, TOMORROW }
}

data class Ring(val view: AlarmView, val level: AlarmLevel) {
    val reminder: Reminder get() = view.reminder
    val occurrence: Occurrence get() = view.occurrence
    val snooze: List<Int> get() = view.snooze
    val nextItem: ChecklistItem? get() = view.nextItem
    val week: WeekStatus? get() = view.week
    val blockerSolved: Boolean get() = view.blockerSolved
    val askBlocker: Boolean get() = view.askBlocker
    val tomorrow: Instant? get() = view.tomorrow
}

/**
 * What the user notices of an alarm: the engine rings and ends it, once the command is stored
 * (design.md 1, Review-Lauf 5, E17). Nobody else stops a ringing alarm or removes its notification.
 */
fun interface RingPort {
    fun ring(ring: Ring)

    /**
     * [occurrenceId] rings no more: stop the sound and take its notification away. After an
     * action on it, when it is closed (also by the system: missed, the end of the day, the end of
     * a session), deleted or paused. Not for one that rings again in the same command.
     */
    fun end(occurrenceId: Long) {}
}
