package com.avlreminder.core.rules

import com.avlreminder.core.model.Strictness
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** "Laut ab" and the end of the day for Saturday and Sunday (VS2). */
data class DayTimes(val loudFrom: LocalTime, val dayEnd: LocalTime) {
    init { require(loudFrom < dayEnd) { "loud must start before the end of the day" } }
}

/**
 * Global alert settings. Quiet times come from the phone's "do not disturb";
 * [dayEnd] is when an unanswered occurrence counts as missed.
 */
data class AlertSettings(
    val loudFrom: LocalTime = LocalTime.of(18, 0),
    val dayEnd: LocalTime = LocalTime.of(23, 0),
    /** After this many stuck occurrences in a row the alarm asks what keeps one from it (S8). */
    val askBlockerAfter: Int = 2,
    /** Other times on Saturday and Sunday; null = the same as on weekdays (VS2). */
    val weekend: DayTimes? = null,
    /** All alarms paused by hand until then (PS7); null = not paused. */
    val alarmsPausedUntil: Instant? = null,
    /** When that pause was switched on; null = not known (paused before V1.3a3). */
    val alarmsPausedFrom: Instant? = null,
) {
    init {
        require(loudFrom < dayEnd) { "loud must start before the end of the day" }
        require(askBlockerAfter in 1..5) { "ask after 1..5 stuck occurrences" }
    }

    fun isLoud(time: LocalTime) = time >= loudFrom

    fun alarmsPaused(now: Instant): Boolean = alarmsPausedUntil?.let { now < it } == true

    /**
     * Left open because of the pause (PS7): it held at [missedAt] and began before [dueAt].
     * A pause switched on only when the occurrence already rang does not excuse it.
     */
    fun excusedByPause(dueAt: Instant, missedAt: Instant): Boolean =
        alarmsPaused(missedAt) && (alarmsPausedFrom == null || alarmsPausedFrom <= dueAt)

    /** The settings that apply on [date]: on a weekend day its own times, if set. */
    fun on(date: LocalDate): AlertSettings =
        if (weekend != null && date.dayOfWeek in WEEKEND) copy(loudFrom = weekend.loudFrom, dayEnd = weekend.dayEnd) else this

    companion object {
        val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        /** "Bis ich es wieder einschalte". */
        val PAUSED_FOR_GOOD: Instant = Instant.parse("9999-01-01T00:00:00Z")
    }
}

/** How long "Notaus" pauses all alarms (PS7). */
enum class PauseLength {
    HOUR, MORNING, FOR_GOOD;

    /**
     * When a pause switched on at [now] ends: in an hour, at the next [MORNING_AT] (today before
     * six, tomorrow otherwise) or [AlertSettings.PAUSED_FOR_GOOD].
     */
    fun until(now: Instant, zone: ZoneId): Instant = when (this) {
        HOUR -> now.plus(Duration.ofHours(1))
        MORNING -> {
            val local = now.atZone(zone)
            val day = if (local.toLocalTime() < MORNING_AT) local.toLocalDate() else local.toLocalDate().plusDays(1)
            day.atTime(MORNING_AT).atZone(zone).toInstant()
        }
        FOR_GOOD -> AlertSettings.PAUSED_FOR_GOOD
    }

    companion object {
        /** "Bis morgen früh". */
        val MORNING_AT: LocalTime = LocalTime.of(6, 0)
    }
}

enum class AlarmLevel {
    /** Notification without sound or vibration. */
    SILENT,
    /** Heads-up notification with vibration. */
    BANNER,
    /** Heads-up notification with the pattern of a full-screen alarm for [Escalation.CLEAR_SIGNAL]. */
    CLEAR,
    /** Full screen with looping vibration. */
    FULLSCREEN,
    /** Full screen, vibration and alarm tone. */
    FULLSCREEN_LOUD,
}

object Escalation {
    /** How long one ringing round lasts without reaction. */
    val ROUND: Duration = Duration.ofMinutes(3)
    /** Pause between two rounds; also while "do not disturb" keeps them silent. */
    val REPEAT: Duration = Duration.ofMinutes(10)
    /** After leaving the proof the escalation goes on this much later. */
    val PROOF_GRACE: Duration = Duration.ofMinutes(1)
    /** How long the signal of [Strictness.CLEAR] vibrates (7.39 DS2; Kevin tries out what fits). */
    val CLEAR_SIGNAL: Duration = Duration.ofSeconds(5)
    /** Without reaction the clear signal comes again this much later; the rounds in between are [AlarmLevel.BANNER]. */
    val CLEAR_REPEAT: Duration = Duration.ofHours(1)

    /**
     * [doNotDisturb]: the phone is on "do not disturb"; [ignoreDnd]: the reminder rings anyway.
     * [clearDue]: for [Strictness.CLEAR], whether this round is one with the clear signal.
     */
    fun level(
        strictness: Strictness,
        time: LocalTime,
        settings: AlertSettings,
        doNotDisturb: Boolean = false,
        ignoreDnd: Boolean = false,
        clearDue: Boolean = true,
    ): AlarmLevel {
        if (doNotDisturb && !ignoreDnd) return AlarmLevel.SILENT
        return when (strictness) {
            Strictness.RELAXED -> AlarmLevel.BANNER
            Strictness.CLEAR -> if (clearDue) AlarmLevel.CLEAR else AlarmLevel.BANNER
            Strictness.NORMAL -> AlarmLevel.FULLSCREEN
            Strictness.STRICT -> if (settings.isLoud(time)) AlarmLevel.FULLSCREEN_LOUD else AlarmLevel.FULLSCREEN
        }
    }

    /**
     * Whether the clear signal is due at [now] (7.39 DS2): not given yet for the time agreed on
     * ([currentAt], so anew after snoozing), or [CLEAR_REPEAT] after the [last] one. Only audible
     * ones count: one kept silent by "do not disturb" is made up for in the next audible round.
     * [tolerance]: how much too early an alarm may come.
     */
    fun clearDue(last: Instant?, currentAt: Instant, now: Instant, tolerance: Duration): Boolean =
        last == null || last <= currentAt.minus(tolerance) || now >= last.plus(CLEAR_REPEAT).minus(tolerance)

    /** When to ring again for an open, already fired occurrence. */
    fun nextRound(now: Instant): Instant = now.plus(REPEAT)

    /**
     * An occurrence without reaction counts as missed at the end of the day it is due, with the
     * end of that day (weekend or weekday, VS2). Due at 02:00 → 23:00 the same day; due at 23:30 →
     * 23:00 the next day.
     */
    fun missedAt(currentAt: Instant, zone: ZoneId, settings: AlertSettings): Instant {
        val local = currentAt.atZone(zone)
        val day = local.toLocalDate()
        val date = if (local.toLocalTime() < settings.on(day).dayEnd) day else day.plusDays(1)
        return date.atTime(settings.on(date).dayEnd).atZone(zone).toInstant()
    }

    /** The snooze buttons that stay before the end of the day; a later one would dodge "missed". */
    fun snoozeOptions(minutes: List<Int>, now: Instant, missedAt: Instant): List<Int> =
        minutes.filter { now.plus(Duration.ofMinutes(it.toLong())) < missedAt }
}
