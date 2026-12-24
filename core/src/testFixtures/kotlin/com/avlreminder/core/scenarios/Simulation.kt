package com.avlreminder.core.scenarios

import com.avlreminder.core.FakeAlarms
import com.avlreminder.core.FakeGeofences
import com.avlreminder.core.FakeLocation
import com.avlreminder.core.FakePlaceAlarms
import com.avlreminder.core.FakeWifi
import com.avlreminder.core.FakePreNotices
import com.avlreminder.core.FakeRepository
import com.avlreminder.core.MutableClock
import com.avlreminder.core.ZONE
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlarmLevel
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.ports.ReminderRepository
import com.avlreminder.core.ports.WifiScan
import com.avlreminder.core.rules.WifiLocation
import com.avlreminder.core.usecases.ReminderEngine
import com.avlreminder.core.usecases.Ring
import com.avlreminder.core.usecases.RingPort
import com.avlreminder.core.usecases.SaveResult
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Plays whole days through the engine as the phone would: the clock moves on, every alarm fires
 * at its time (also the checks of the places), the position and the WLAN change and the user acts
 * at given times. After each step it checks
 * the rules that must always hold ([checkInvariants]).
 *
 * What rang is in [rings] as "Mo 18:00 Training FULLSCREEN" lines, easy to compare in a test.
 * [repo] is the fake one for scenarios, or the app's Room repository for Kevin's real data.
 */
class Simulation<R : ReminderRepository>(start: Instant, val repo: R, var settings: AlertSettings = AlertSettings()) {
    val clock = MutableClock(start)
    val alarms = FakeAlarms()
    val geofences = FakeGeofences()
    /** The coarse position, only asked at the latest time when the WLAN is unclear. */
    val location = FakeLocation()
    val wifi = FakeWifi()
    val placeAlarms = FakePlaceAlarms()
    val rings = mutableListOf<String>()
    /** Each ring with its time, for the loudness rule; [checkInvariants] looks at the new ones. */
    private val ringTimes = mutableListOf<Pair<Instant, AlarmLevel>>()
    private var ringsChecked = 0
    /** Occurrences whose alarm or notification is in sight: rung and not ended since (E17). */
    val showing = mutableSetOf<Long>()
    /** What the engine wrote to the diagnostic log. */
    val diag = mutableListOf<String>()
    val preNotices = FakePreNotices()
    /** Commands of the engine; after each one the app refreshes what it derives from the data. */
    var commands = 0

    val engine = ReminderEngine(
        repo, alarms, clock, changed = { commands++ }, settings = { settings }, geofences = geofences,
        location = WifiLocation(wifi, clock) { location.checks++; location.here },
        preNotices = preNotices, ringer = object : RingPort {
            override fun ring(ring: Ring) {
                rings += line(clock.now, ring.reminder.title, ring.level)
                ringTimes += clock.now to ring.level
                showing += ring.occurrence.id
            }

            override fun end(occurrenceId: Long) {
                showing -= occurrenceId
            }
        },
        placeAlarms = placeAlarms, diag = { diag += it },
    )

    suspend fun create(reminder: Reminder): Long = when (val r = engine.save(reminder)) {
        is SaveResult.Saved -> r.id
        is SaveResult.Invalid -> error("invalid: ${r.problems}")
    }.also { checkInvariants() }

    suspend fun place(place: Place): Long = engine.savePlace(place)

    suspend fun open(reminderId: Long): Occurrence = checkNotNull(repo.openOccurrence(reminderId)) { "no open occurrence of $reminderId" }

    /**
     * Lets time pass until [until]: every alarm planned up to then fires at its time, in order,
     * the alarms of the occurrences and the checks of the places.
     */
    suspend fun runUntil(until: Instant) {
        require(until >= clock.now) { "time only moves forward" }
        repeat(MAX_ALARMS) {
            val occurrence = alarms.set.entries.minByOrNull { it.value.first }?.let { it.key to it.value.first }
            val place = placeAlarms.set.entries.map { (id, at) -> id to at.plus(delay(id)) }.minByOrNull { it.second }
            val placeFirst = place != null && (occurrence == null || place.second < occurrence.second)
            val (id, next) = (if (placeFirst) place else occurrence) ?: return finish(until)
            if (next > until) return finish(until)
            clock.now = maxOf(clock.now, next)
            if (placeFirst) {
                val planned = placeAlarms.set.getValue(id)
                placeChecks += next
                engine.onPlaceCheck(id, planned)
                check(placeAlarms.set[id] != planned) { "check of place $id at $planned is set again to the same time" }
            } else {
                engine.onAlarm(id)
                check(alarms.set[id]?.first != next) { "alarm of occurrence $id fired at $next and is set again to the same time" }
            }
            checkInvariants()
        }
        error("more than $MAX_ALARMS alarms before $until")
    }

    /** When the places were checked (as delivered, after [doze]). */
    val placeChecks = mutableListOf<Instant>()

    /** Doze: how late Android delivers an inexact check; [exactLate]: an exact one (phone briefly off). */
    var doze: Duration = Duration.ZERO
    var exactLate: Duration = Duration.ZERO

    private fun delay(placeId: Long): Duration = if (placeId in placeAlarms.exact) exactLate else doze

    /**
     * Connects to the WLAN [bssid] at [at] (null: disconnects); Android reports a connection, so
     * the engine hears of it. [reported] false: Android does not report it (OZ2), only a check finds it.
     */
    suspend fun wifi(bssid: String?, at: Instant, reported: Boolean = true) {
        runUntil(at)
        wifi.connected = bssid
        if (bssid != null && reported) engine.onWifi(bssid)
        checkInvariants()
    }

    /** Android's WLAN scan at [at] saw [bssids]. */
    suspend fun scan(bssids: Set<String>, at: Instant) {
        runUntil(at)
        wifi.scan = WifiScan(bssids, at)
    }

    private fun finish(until: Instant) {
        clock.now = until
    }

    /** The geofence reports the arrival at [placeId] at [at]; from then on the phone is there. */
    suspend fun arrive(placeId: Long, at: Instant) {
        runUntil(at)
        location.here = true
        engine.onArrival(placeId)
        checkInvariants()
    }

    /** Leaves the place at [at]: no event, the engine only learns it when it asks for the position. */
    suspend fun leave(at: Instant) {
        runUntil(at)
        location.here = false
    }

    /** The user acts on the open occurrence of [reminderId] at [at]; the action must be accepted. */
    suspend fun act(reminderId: Long, at: Instant, action: (Occurrence) -> Action): Occurrence {
        runUntil(at)
        val o = open(reminderId)
        val result = engine.act(o.id, action(o))
        check(result is TransitionResult.Ok) { "rejected at $at: $result" }
        checkInvariants()
        return result.occurrence
    }

    /** The phone was off: no alarm fires until [until], then the app starts and syncs. */
    suspend fun phoneOff(until: Instant) {
        clock.now = until
        engine.sync()
        checkInvariants()
    }

    /**
     * Rules that hold after every step, whatever the scenario:
     * - each active reminder has exactly one open occurrence, a paused one none with an alarm, a
     *   stock without open points none at all (7.13 C10a);
     * - an open occurrence has an alarm, except one that only waits for an arrival;
     * - closed occurrences have no alarm and no notice before;
     * - nothing rings loud before [AlertSettings.loudFrom] of its day (weekend times included),
     *   checked for every ring since the last step, not only the last one (Review-Lauf 4, E15).
     */
    suspend fun checkInvariants() {
        val open = repo.openOccurrences().groupBy { it.reminderId }
        for (r in repo.reminders()) {
            val mine = open[r.id].orEmpty()
            check(mine.size <= 1) { "${r.title}: ${mine.size} open occurrences" }
            if (!r.active) {
                mine.forEach { check(it.id !in alarms.set) { "${r.title} is paused but has an alarm" } }
                continue
            }
            if (r.isStock && engine.stock(r.id)?.isEmpty == true) {
                check(mine.none { !it.isRunning }) { "${r.title}: the stock is empty but an occurrence is open" }
                continue
            }
            check(mine.size == 1 || r.schedule is Schedule.Once || r.schedule is Schedule.Deadline) { "${r.title}: no open occurrence" }
            val o = mine.singleOrNull() ?: continue
            val waits = r.schedule == Schedule.OnArrival && o.state == OccurrenceState.PLANNED
            check(waits || o.id in alarms.set) { "${r.title}: open occurrence ${o.id} (${o.state}) has no alarm" }
        }
        for (id in alarms.set.keys) check(repo.occurrence(id)?.isOpen == true) { "occurrence $id is closed or gone but has an alarm" }
        for (id in preNotices.set.keys) check(repo.occurrence(id)?.isOpen == true) { "occurrence $id is closed or gone but has a notice before" }
        // Closed, also by the system (missed, end of the day, end of a session): nothing of it stays in sight (Frage 3).
        for (id in showing) check(repo.occurrence(id)?.isOpen == true) { "occurrence $id is closed or gone but still in sight" }
        for (i in ringsChecked until ringTimes.size) {
            val (at, level) = ringTimes[i]
            val local = at.atZone(ZONE)
            val day = settings.on(local.toLocalDate())
            check(level != AlarmLevel.FULLSCREEN_LOUD || day.isLoud(local.toLocalTime())) { "loud before ${day.loudFrom}: ${rings[i]}" }
        }
        ringsChecked = ringTimes.size
    }

    companion object {
        private const val MAX_ALARMS = 50_000
        private val FORMAT = DateTimeFormatter.ofPattern("EE HH:mm", java.util.Locale.GERMAN)

        fun line(at: Instant, title: String, level: AlarmLevel) =
            "${LocalDateTime.ofInstant(at, ZONE).format(FORMAT).replace(".", "")} $title $level"
    }
}

/** A simulation on the fake repository, for scenarios told in a test. */
fun Simulation(start: Instant, settings: AlertSettings = AlertSettings()): Simulation<FakeRepository> =
    Simulation(start, FakeRepository(), settings)
