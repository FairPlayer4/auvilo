package com.avlreminder.ui

import java.time.Duration
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.rules.SharedStalled
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** German texts for model values; kept in one place so screens and widget say the same. */
object Format {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_MONTH = DateTimeFormatter.ofPattern("dd.MM.")
    private val LONG_DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN)
    private val FULL_WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.GERMAN)
    private val DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    private val WEEKDAYS = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

    fun time(at: Instant, zone: ZoneId): String = TIME.format(at.atZone(zone))
    fun time(at: LocalTime): String = TIME.format(at)
    /** The time of day as the clock dialog takes it, in whole minutes. */
    fun localTime(at: Instant, zone: ZoneId): LocalTime = at.atZone(zone).let { LocalTime.of(it.hour, it.minute) }
    fun date(date: LocalDate): String = DATE.format(date)
    fun longDay(date: LocalDate): String = LONG_DAY.format(date)
    fun weekday(d: DayOfWeek): String = WEEKDAYS[d.value - 1]

    /** "Sa 24.10." */
    fun shortDay(date: LocalDate): String = "${weekday(date.dayOfWeek)} ${DAY_MONTH.format(date)}"

    /** "Montag"; "24.10." if the weekday alone would be another one. */
    fun since(s: SharedStalled): String = if (s.thisWeek) FULL_WEEKDAY.format(s.day) else DAY_MONTH.format(s.day)

    /** "Heute, Sa 24.10.", "Fr 23.10." */
    fun day(date: LocalDate, today: LocalDate): String =
        if (date == today) "Heute, ${shortDay(date)}" else shortDay(date)

    /** Time, prefixed with the day if it is not today. */
    fun moment(at: Instant, zone: ZoneId, today: LocalDate): String {
        val date = at.atZone(zone).toLocalDate()
        return when (date) {
            today -> time(at, zone)
            today.plusDays(1) -> "morgen ${time(at, zone)}"
            else -> "${shortDay(date)} ${time(at, zone)}"
        }
    }

    /** The session timer (Anf. 7.11 D2): "12:34", from an hour on "1:02:03". */
    fun elapsed(d: Duration): String {
        val s = d.seconds.coerceAtLeast(0)
        val (h, m, sec) = Triple(s / 3600, s % 3600 / 60, s % 60)
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }

    /** "45 min", "1 h", "1 h 30 min". */
    fun minutes(m: Int): String = when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }

    /** A duration in whole minutes, rounded: "42 min". */
    fun duration(d: Duration): String = minutes(((d.seconds + 30) / 60).toInt())

    /**
     * How [duration] compares with the [average] (D6): "6 min schneller als im Schnitt", "3 min
     * länger als im Schnitt", within a minute "wie im Schnitt".
     */
    fun pace(duration: Duration, average: Duration): String {
        val diff = ((duration.seconds - average.seconds) / 60.0).let { kotlin.math.round(it).toInt() }
        return when {
            diff == 0 -> "wie im Schnitt"
            diff < 0 -> "${minutes(-diff)} schneller als im Schnitt"
            else -> "${minutes(diff)} länger als im Schnitt"
        }
    }

    fun strictness(s: Strictness) = when (s) {
        Strictness.RELAXED -> "locker"
        Strictness.CLEAR -> "deutlich"
        Strictness.NORMAL -> "normal"
        Strictness.STRICT -> "streng"
    }

    fun resolution(r: Resolution) = when (r) {
        Resolution.GOAL -> "Ziel"
        Resolution.MINIMUM -> "Minimum"
        Resolution.NO_PROOF -> "ohne Nachweis"
        Resolution.SKIPPED -> "ausgelassen"
        Resolution.MISSED -> "verpasst"
        Resolution.DROPPED -> "entfallen"
        Resolution.ABORTED -> "abgebrochen"
        // With the name where it is known ([ResultBadge]).
        Resolution.BY_OTHER -> "erledigt"
    }

    fun schedule(s: Schedule): String = when (s) {
        is Schedule.Once -> "einmalig ${shortDay(s.at.toLocalDate())} ${time(s.at.toLocalTime())}"
        is Schedule.Daily -> "täglich ${time(s.time)}"
        is Schedule.Weekdays -> {
            val days = if (s.days.size == 7) "täglich" else s.days.sorted().joinToString(", ") { weekday(it) }
            "$days ${time(s.time)}"
        }
        is Schedule.AfterDone -> "alle ${s.intervalDays} Tage nach Erledigung, ${time(s.time)}"
        Schedule.OnArrival -> "wenn ich zuhause bin"
        is Schedule.DayGoal -> "${s.count}× am Tag, ${minutes(s.gapMinutes)} Abstand, ${windows(s.windows)}" + (s.weekend?.let { ", Sa–So ${windows(it)}" } ?: "")
        is Schedule.Deadline -> "bis ${shortDay(s.due.toLocalDate())} ${time(s.due.toLocalTime())} · ${days(s.days)} ${time(s.from)}–${time(s.until)}"
    }

    /** "07:00–12:00 und 14:00–22:00". */
    private fun windows(windows: List<TimeWindow>): String = windows.joinToString(" und ") { "${time(it.from)}–${time(it.until)}" }

    /** "Mo–Fr", "Mo, Mi, Fr", "täglich". */
    fun days(days: Set<DayOfWeek>): String {
        val sorted = days.sorted()
        return when {
            sorted.size == 7 -> "täglich"
            sorted.size >= 3 && sorted.last().value - sorted.first().value == sorted.size - 1 -> "${weekday(sorted.first())}–${weekday(sorted.last())}"
            else -> sorted.joinToString(", ") { weekday(it) }
        }
    }

    /** "zuhause" for the first place or an unknown one, otherwise "am Ort „Arbeit“". */
    fun at(placeId: Long, places: List<Place>): String {
        val place = places.firstOrNull { it.id == placeId }
        return if (place == null || place.id == places.first().id) "zuhause" else "am Ort „${place.name}“"
    }

    /** Schedule plus the arrival trigger, e.g. "täglich 19:00 · ab 90 min vorher bei Ankunft zuhause, sonst klingeln". */
    fun plan(r: Reminder, places: List<Place> = emptyList()): String {
        if (r.schedule == Schedule.OnArrival) return r.arrival?.let { "wenn ich ${at(it.placeId, places)} bin" } ?: schedule(r.schedule)
        return listOfNotNull(schedule(r.schedule), trigger(r, places)).joinToString(" · ")
    }

    /** "ab 90 min vorher bei Ankunft zuhause, sonst klingeln"; null without an arrival. */
    private fun trigger(r: Reminder, places: List<Place>): String? = r.arrival?.let { arrival ->
        val window = if (arrival.hasWindow) "ab ${arrival.leadMinutes} min vorher " else ""
        val away = if (arrival.whenAway == WhenAway.RING) "sonst klingeln" else "sonst entfällt"
        "${window}bei Ankunft ${at(arrival.placeId, places)}, $away"
    }

    /**
     * [plan] without the time, for a card that shows it already (7.38 UX9): "Mo–Fr", "alle 3 Tage nach
     * Erledigung", for a deadline until when; null for a one-off, which only has its time.
     */
    fun rhythm(r: Reminder, places: List<Place> = emptyList()): String? {
        val days = when (val s = r.schedule) {
            is Schedule.Once -> null
            is Schedule.Daily -> "täglich"
            is Schedule.Weekdays -> days(s.days)
            is Schedule.AfterDone -> "alle ${s.intervalDays} Tage nach Erledigung"
            is Schedule.Deadline -> "bis ${shortDay(s.due.toLocalDate())} ${time(s.due.toLocalTime())}"
            Schedule.OnArrival, is Schedule.DayGoal -> return plan(r, places)
        }
        return listOfNotNull(days, trigger(r, places)).joinToString(" · ").ifEmpty { null }
    }

    /**
     * For *Heute* (design.md 6): "ab 18:00 bei Ankunft zuhause, sonst 19:30", or "angekommen –
     * klingelt 18:35"; null without an arrival window.
     */
    fun arrival(r: Reminder, o: Occurrence, zone: ZoneId, places: List<Place>): String? {
        val arrival = r.arrival?.takeIf { it.hasWindow && r.schedule != Schedule.OnArrival } ?: return null
        if (o.arrivedAt != null) return "angekommen – klingelt ${time(o.currentAt, zone)}"
        if (o.awaitsArrival) return null
        val from = o.currentAt.minus(Duration.ofMinutes(arrival.leadMinutes.toLong()))
        return "ab ${time(from, zone)} bei Ankunft ${at(arrival.placeId, places)}, sonst ${time(o.currentAt, zone)}"
    }
}
