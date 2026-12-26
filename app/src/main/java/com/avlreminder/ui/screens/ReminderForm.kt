package com.avlreminder.ui.screens

import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.PreNotice
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.PostponePeriod
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.WeeklyGoal
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.core.rules.Presets
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class ScheduleKind { ONCE, DAILY, WEEKDAYS, AFTER_DONE, ON_ARRIVAL, DEADLINE, DAY_GOAL }

/** What the form folds away under "Mehr" unless it is set (UX5), in the order shown. */
enum class FormPart(val label: String) {
    CHARACTER("Charakter"), PREP("Startklar"), WEEK("Wochenziel"), GOAL("Ziel und Minimum"), PRE_NOTICE("Vorab-Reminder"),
    BLOCKER("Blocker"), SESSION("Sitzung"), PROOF("Nachweis"), WHY("Warum"), FINE("Feineinstellungen"), SHARE("Teilen"),
}

enum class PreNoticeKind { NONE, EVENING, BEFORE }

/** One "Startklar" answer while editing. */
data class PrepDraft(val text: String = "", val unknown: Boolean = false) : java.io.Serializable {
    val answered: Boolean get() = unknown || text.isNotBlank()
}

/**
 * Editable state of the "Reminder anlegen" screen. Keeps all schedule fields so switching kinds loses
 * nothing. Serializable: the draft survives the activity being recreated (Review-Lauf 5).
 */
data class ReminderForm(
    val id: Long = 0,
    val createdAt: Instant? = null,
    val active: Boolean = true,
    val title: String = "",
    val why: String = "",
    // The start values of every new reminder (Presets.newReminder).
    val character: Character = Presets.DEFAULT_CHARACTER,
    val strictness: Strictness = Presets.DEFAULT_STRICTNESS,
    /** Most new reminders are one-offs (UX1); a template brings its own. */
    val kind: ScheduleKind = ScheduleKind.ONCE,
    val date: LocalDate,
    val time: LocalTime,
    /** DAILY/WEEKDAYS: the further times a day (VS1); empty = one time. */
    val moreTimes: List<LocalTime> = emptyList(),
    val days: Set<DayOfWeek> = WORKDAYS,
    val intervalDays: Int = 14,
    val goal: String = "",
    val minimum: String = "",
    val proof: ProofSpec = Presets.of(Presets.DEFAULT_STRICTNESS).proof,
    val postponeLimit: Int? = Presets.of(Presets.DEFAULT_STRICTNESS).postponeLimit,
    /** The presets count per occurrence (Z2b). */
    val postponePeriod: PostponePeriod = PostponePeriod.OCCURRENCE,
    val minimumLimitPerWeek: Int? = Presets.of(Presets.DEFAULT_STRICTNESS).minimumLimitPerWeek,
    val ignoreDnd: Boolean = false,
    val snoozeMinutes: List<Int> = listOf(10),
    val motivationAudio: String? = null,
    /** Question 1..4 → answer; only answered ones are saved. */
    val prep: Map<Int, PrepDraft> = emptyMap(),
    /** Ring on arrival at [placeId] in the window before the time instead of only at the time (Anf. 7.29). */
    val atHome: Boolean = false,
    val whenAway: WhenAway = WhenAway.DROP,
    /** The place of the arrival; for a new reminder "Zuhause" if it is set. */
    val placeId: Long? = null,
    /** Window before the latest time; 0 = any arrival before the time, as before 7.29. */
    val lead: Int = Arrival.DEFAULT_LEAD,
    val buffer: Int = Arrival.DEFAULT_BUFFER,
    val check: Int = Arrival.DEFAULT_CHECK,
    /** Items keep their id while editing; empty ones are dropped on save. */
    val checklist: List<ChecklistItem> = emptyList(),
    /** "Vorrat": points done do not come back (7.13 C10a); only with a session. */
    val stock: Boolean = false,
    /** Weekly goal (only daily or on weekdays); the numbers are kept when it is switched off. */
    val weekly: Boolean = false,
    val weekTarget: Int = 3,
    val weekMax: Int = 4,
    val weekMinimum: Int = 1,
    /** DEADLINE: [date] and [time] are the deadline, [days] the window days. */
    val windowFrom: LocalTime = LocalTime.of(9, 0),
    val windowUntil: LocalTime = LocalTime.of(17, 0),
    val remindEvery: Int = 60,
    /** DAY_GOAL: number, gap and allowed times (Anf. 7.37). */
    val dayGoal: Schedule.DayGoal = DayGoals.DEFAULT,
    val preNotice: PreNoticeKind = PreNoticeKind.NONE,
    val preNoticeEvening: LocalTime = LocalTime.of(19, 0),
    val preNoticeBefore: Int = 30,
    val solvedBlockerIsMinimum: Boolean = false,
    /** Kept for a preparation task; not editable. */
    val prepFor: Long? = null,
    /** Session with timer (Anf. 7.11); the numbers are kept when it is switched off. */
    val session: Boolean = false,
    val sessionCheck: Int = SessionSpec.DEFAULT_CHECK,
    val sessionCheckStrictness: Strictness = Strictness.RELAXED,
    val sessionGoal: Int? = null,
    val sessionMinimum: Int? = null,
    val sessionMax: Int = SessionSpec.DEFAULT_MAX,
    val sessionFinal: Int = SessionSpec.DEFAULT_FINAL,
) : java.io.Serializable {
    /** Several times a day are possible for these kinds only (VS1). */
    val timesPossible: Boolean get() = kind == ScheduleKind.DAILY || kind == ScheduleKind.WEEKDAYS

    /** All times of the day, ascending. */
    val times: List<LocalTime> get() = if (timesPossible) (listOf(time) + moreTimes).distinct().sorted() else listOf(time)

    val severalADay: Boolean get() = times.size > 1

    /** A weekly goal fits only schedules with offer days, and one time a day. */
    val weeklyPossible: Boolean get() = timesPossible && !severalADay

    /** Filled with what was said (7.35 SR9): one-off without a proof, as "Anlegen" there saves it. */
    fun spoken(title: String, at: LocalDateTime): ReminderForm =
        copy(title = title, kind = ScheduleKind.ONCE, date = at.toLocalDate(), time = at.toLocalTime(), proof = ProofSpec.NONE)

    /**
     * The parts with something set, so that the form shows them without opening "Mehr" (UX5). What the
     * strictness brings along does not count: its line under "Wie streng?" says it already.
     */
    fun partsSet(openBlockers: Int = 0, shared: Boolean = false): Set<FormPart> {
        val preset = Presets.of(strictness)
        return buildSet {
            if (character == Character.OVERCOME) add(FormPart.CHARACTER)
            if (character == Character.OVERCOME || prep.values.any { it.answered }) add(FormPart.PREP)
            if (weekly && weeklyPossible) add(FormPart.WEEK)
            if (!isDayGoal && (goal.isNotBlank() || minimum.isNotBlank())) add(FormPart.GOAL)
            if (!isDayGoal && kind != ScheduleKind.ON_ARRIVAL && preNotice != PreNoticeKind.NONE) add(FormPart.PRE_NOTICE)
            if (openBlockers > 0 || (solvedBlockerIsMinimum && !isDayGoal)) add(FormPart.BLOCKER)
            if (session && !isDayGoal) add(FormPart.SESSION)
            if (proof != preset.proof) add(FormPart.PROOF)
            if (why.isNotBlank() || motivationAudio != null) add(FormPart.WHY)
            if (ignoreDnd || postponeLimit != preset.postponeLimit || (postponeLimit != null && postponePeriod != PostponePeriod.OCCURRENCE) ||
                snoozeMinutes != listOf(10) || (hasWindow && (buffer != Arrival.DEFAULT_BUFFER || check != Arrival.DEFAULT_CHECK))
            ) add(FormPart.FINE)
            if (shared) add(FormPart.SHARE)
        }
    }

    /** Picking a strictness resets proof and limits to the preset; each can be changed afterwards. */
    fun withStrictness(s: Strictness): ReminderForm {
        val p = Presets.of(s)
        return copy(
            strictness = s, proof = p.proof, postponeLimit = p.postponeLimit, postponePeriod = PostponePeriod.OCCURRENCE,
            minimumLimitPerWeek = p.minimumLimitPerWeek,
        )
    }

    val schedule: Schedule?
        get() = when (kind) {
            ScheduleKind.ONCE -> Schedule.Once(LocalDateTime.of(date, time))
            ScheduleKind.DAILY -> Schedule.Daily(times)
            ScheduleKind.WEEKDAYS -> if (days.isEmpty()) null else Schedule.Weekdays(times, days)
            ScheduleKind.AFTER_DONE -> if (intervalDays < 1) null else Schedule.AfterDone(intervalDays, time, firstOn = date)
            ScheduleKind.ON_ARRIVAL -> Schedule.OnArrival
            ScheduleKind.DEADLINE ->
                if (days.isEmpty()) null else Schedule.Deadline(LocalDateTime.of(date, time), days, windowFrom, windowUntil, remindEvery)
            ScheduleKind.DAY_GOAL -> dayGoal
        }

    /** The arrival has a window with buffer and checks (not for "wenn ich ankomme"). */
    val hasWindow: Boolean get() = atHome && placePossible && kind != ScheduleKind.ON_ARRIVAL && lead > 0

    /** A deadline rings in its windows only, so it has no arrival; nor do several times a day. */
    val placePossible: Boolean get() = kind != ScheduleKind.DEADLINE && !severalADay && !isDayGoal

    /** Has no session, no notice before and no minimum as text; the form hides them and keeps what was set (7.37 F5). */
    val isDayGoal: Boolean get() = kind == ScheduleKind.DAY_GOAL

    /** Waiting for the arrival needs no time; the arrival option of the other kinds is then implied. */
    val arrival: Arrival?
        get() = when {
            kind == ScheduleKind.ON_ARRIVAL -> Arrival(placeId ?: 0, WhenAway.RING, lead, buffer, check)
            atHome && placePossible -> Arrival(placeId ?: 0, whenAway, lead, buffer, check)
            else -> null
        }

    /** A minimum as text, or the minimum duration of a session (Review-Lauf 5, 6b). */
    val hasMinimum: Boolean get() = !isDayGoal && (minimum.isNotBlank() || (session && sessionMinimum != null))

    /** The reminder to save, or null if the schedule is incomplete. */
    fun toReminder(now: Instant): Reminder? {
        val schedule = schedule ?: return null
        val minimum = minimum.trim().ifEmpty { null }.takeIf { !isDayGoal }
        return Reminder(
            id = id,
            title = title.trim(),
            why = why.trim().ifEmpty { null },
            character = character,
            strictness = strictness,
            schedule = schedule,
            goal = goal.trim().ifEmpty { null },
            minimum = minimum,
            // Without a minimum a weekly limit means nothing; the minimum duration of a session counts too.
            minimumLimitPerWeek = if (hasMinimum) minimumLimitPerWeek else null,
            proof = proof,
            postponeLimit = postponeLimit,
            postponePeriod = postponePeriod,
            active = active,
            createdAt = createdAt ?: now,
            ignoreDnd = ignoreDnd,
            snoozeMinutes = snoozeMinutes,
            motivationAudio = motivationAudio,
            // Without a place the engine says what is missing instead of dropping it (Review-Lauf 5).
            arrival = arrival,
            checklist = checklist.map { it.copy(title = it.title.trim()) }.filter { it.title.isNotEmpty() },
            // Kept when the session is switched off: the engine says what is missing. Silently a round again,
            // the points done would all be open.
            checklistKind = if (stock) ChecklistKind.STOCK else ChecklistKind.ROUND,
            weeklyGoal = if (weekly && weeklyPossible) WeeklyGoal(weekTarget, weekMax, weekMinimum) else null,
            preNotice = if (isDayGoal) null else when (preNotice) {
                PreNoticeKind.NONE -> null
                PreNoticeKind.EVENING -> PreNotice.Evening(preNoticeEvening)
                PreNoticeKind.BEFORE -> PreNotice.Before(preNoticeBefore)
            },
            prepFor = prepFor,
            solvedBlockerIsMinimum = solvedBlockerIsMinimum && !isDayGoal,
            session = if (session && !isDayGoal) {
                SessionSpec(sessionCheck, sessionCheckStrictness, sessionGoal, sessionMinimum, sessionMax, sessionFinal)
            } else {
                null
            },
        )
    }

    /** Answered questions; the engine stores only what changed. */
    fun prepAnswers(now: Instant): List<PrepAnswer> = prep.filterValues { it.answered }.map { (q, d) ->
        PrepAnswer(reminderId = id, question = q, text = d.text.trim().ifEmpty { null }, unknown = d.unknown, at = now)
    }

    companion object {
        val WORKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

        /** A new reminder: next full hour today. */
        fun new(now: Instant, zone: ZoneId, placeId: Long? = null): ReminderForm {
            val next = now.atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.HOURS).plusHours(1)
            return ReminderForm(date = next.toLocalDate(), time = next.toLocalTime(), placeId = placeId)
        }

        fun of(r: Reminder, today: LocalDate, prep: Map<Int, PrepAnswer> = emptyMap(), placeId: Long? = null): ReminderForm {
            val base = ReminderForm(
                id = r.id, createdAt = r.createdAt, active = r.active, title = r.title, why = r.why.orEmpty(),
                character = r.character, strictness = r.strictness, date = today, time = LocalTime.of(18, 0),
                goal = r.goal.orEmpty(), minimum = r.minimum.orEmpty(), proof = r.proof,
                postponeLimit = r.postponeLimit, postponePeriod = r.postponePeriod, minimumLimitPerWeek = r.minimumLimitPerWeek,
                ignoreDnd = r.ignoreDnd, snoozeMinutes = r.snoozeMinutes, motivationAudio = r.motivationAudio,
                prep = prep.mapValues { (_, a) -> PrepDraft(a.text.orEmpty(), a.unknown) },
                atHome = r.arrival != null && r.schedule != Schedule.OnArrival,
                whenAway = r.arrival?.whenAway ?: WhenAway.DROP,
                placeId = r.arrival?.placeId ?: placeId,
                lead = r.arrival?.leadMinutes ?: Arrival.DEFAULT_LEAD,
                buffer = r.arrival?.bufferMinutes ?: Arrival.DEFAULT_BUFFER,
                check = r.arrival?.checkMinutes ?: Arrival.DEFAULT_CHECK,
                checklist = r.checklist,
                stock = r.isStock,
                weekly = r.weeklyGoal != null,
                weekTarget = r.weeklyGoal?.target ?: 3,
                weekMax = r.weeklyGoal?.max ?: 4,
                weekMinimum = r.weeklyGoal?.minimum ?: 1,
                preNotice = when (r.preNotice) {
                    null -> PreNoticeKind.NONE
                    is PreNotice.Evening -> PreNoticeKind.EVENING
                    is PreNotice.Before -> PreNoticeKind.BEFORE
                },
                preNoticeEvening = (r.preNotice as? PreNotice.Evening)?.time ?: LocalTime.of(19, 0),
                preNoticeBefore = (r.preNotice as? PreNotice.Before)?.minutes ?: 30,
                solvedBlockerIsMinimum = r.solvedBlockerIsMinimum,
                prepFor = r.prepFor,
                session = r.session != null,
                sessionCheck = r.session?.checkMinutes ?: SessionSpec.DEFAULT_CHECK,
                sessionCheckStrictness = r.session?.checkStrictness ?: Strictness.RELAXED,
                sessionGoal = r.session?.goalMinutes,
                sessionMinimum = r.session?.minimumMinutes,
                sessionMax = r.session?.maxMinutes ?: SessionSpec.DEFAULT_MAX,
                sessionFinal = r.session?.finalMinutes ?: SessionSpec.DEFAULT_FINAL,
            )
            return when (val s = r.schedule) {
                is Schedule.Once -> base.copy(kind = ScheduleKind.ONCE, date = s.at.toLocalDate(), time = s.at.toLocalTime())
                is Schedule.Daily -> base.copy(kind = ScheduleKind.DAILY, time = s.time, moreTimes = s.times.drop(1))
                is Schedule.Weekdays -> base.copy(kind = ScheduleKind.WEEKDAYS, time = s.time, moreTimes = s.times.drop(1), days = s.days)
                is Schedule.AfterDone -> base.copy(kind = ScheduleKind.AFTER_DONE, time = s.time, intervalDays = s.intervalDays, date = s.firstOn ?: today)
                Schedule.OnArrival -> base.copy(kind = ScheduleKind.ON_ARRIVAL)
                is Schedule.Deadline -> base.copy(
                    kind = ScheduleKind.DEADLINE, date = s.due.toLocalDate(), time = s.due.toLocalTime(), days = s.days,
                    windowFrom = s.from, windowUntil = s.until, remindEvery = s.intervalMinutes,
                )
                is Schedule.DayGoal -> base.copy(kind = ScheduleKind.DAY_GOAL, dayGoal = s)
            }
        }
    }
}
