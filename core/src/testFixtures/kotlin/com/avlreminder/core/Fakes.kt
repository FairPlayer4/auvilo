package com.avlreminder.core

import com.avlreminder.core.model.Blocker
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Proof
import com.avlreminder.core.model.ProofType
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.ports.AlarmKind
import com.avlreminder.core.ports.AlarmPort
import com.avlreminder.core.ports.DeviceStatePort
import com.avlreminder.core.ports.GeofencePort
import com.avlreminder.core.ports.LocationPort
import com.avlreminder.core.ports.PlaceAlarmPort
import com.avlreminder.core.ports.PlaceCheck
import com.avlreminder.core.ports.PlaceResult
import com.avlreminder.core.ports.PlaceSource
import com.avlreminder.core.ports.WifiPort
import com.avlreminder.core.ports.WifiScan
import com.avlreminder.core.ports.PreNoticePort
import com.avlreminder.core.ports.ReminderRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

val ZONE: ZoneId = ZoneId.of("Europe/Berlin")

/** 2026-10-26 is a Monday. */
fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 10): Instant =
    LocalDateTime.of(2026, month, day, hour, minute).atZone(ZONE).toInstant()

class MutableClock(var now: Instant, private val zone: ZoneId = ZONE) : Clock() {
    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(now, zone)
    override fun instant(): Instant = now
}

fun reminder(
    schedule: Schedule = Schedule.Daily(LocalTime.of(18, 0)),
    created: Instant = at(26, 8),
    character: Character = Character.DOCUMENT,
) = Reminder(title = "Katzenbrunnen", schedule = schedule, createdAt = created, character = character)

class FakeDevice(var dnd: Boolean = false) : DeviceStatePort {
    override fun isDoNotDisturb() = dnd
}

class FakeAlarms : AlarmPort {
    val set = mutableMapOf<Long, Pair<Instant, AlarmKind>>()
    override fun set(occurrenceId: Long, at: Instant, kind: AlarmKind) {
        set[occurrenceId] = at to kind
    }
    override fun cancel(occurrenceId: Long) {
        set.remove(occurrenceId)
    }
}

class FakeGeofences : GeofencePort {
    var watched: List<Place>? = null
    override fun watch(places: List<Place>) {
        watched = places
    }
}

class FakePreNotices : PreNoticePort {
    val set = mutableMapOf<Long, Instant>()
    override fun set(occurrenceId: Long, at: Instant) {
        set[occurrenceId] = at
    }
    override fun cancel(occurrenceId: Long) {
        set.remove(occurrenceId)
    }
}

/** [here]: null = position unknown; the same answer with or without fallback. */
class FakeLocation(var here: Boolean? = null) : LocationPort {
    var checks = 0
    override suspend fun check(place: Place, fallback: Boolean): PlaceCheck {
        checks++
        return when (here) {
            true -> PlaceCheck(PlaceResult.AT, PlaceSource.FALLBACK)
            false -> PlaceCheck(PlaceResult.AWAY, PlaceSource.FALLBACK)
            null -> PlaceCheck(PlaceResult.UNKNOWN, null)
        }
    }
}

/** The WLAN as Android reports it: the connected access point and the last scan. */
class FakeWifi(var connected: String? = null, var scan: WifiScan? = null) : WifiPort {
    override suspend fun connected() = connected
    override suspend fun lastScan() = scan
}

class FakePlaceAlarms : PlaceAlarmPort {
    val set = mutableMapOf<Long, Instant>()
    /** The places whose current check is exact (also in Doze). */
    val exact = mutableSetOf<Long>()
    override fun set(placeId: Long, at: Instant, exact: Boolean) {
        set[placeId] = at
        if (exact) this.exact += placeId else this.exact -= placeId
    }
    override fun cancel(placeId: Long) {
        set.remove(placeId)
        exact -= placeId
    }
}

class FakeRepository : ReminderRepository {
    val reminders = linkedMapOf<Long, Reminder>()
    val occurrences = linkedMapOf<Long, Occurrence>()
    val events = mutableListOf<Event>()
    val proofs = mutableListOf<Proof>()
    val prep = mutableListOf<PrepAnswer>()
    val places = linkedMapOf<Long, Place>()
    val done = mutableListOf<ItemDone>()
    val work = mutableListOf<ItemWork>()
    val blockers = linkedMapOf<Long, Blocker>()
    private var nextId = 1L

    /** Like the database: a failed transaction leaves nothing behind. */
    override suspend fun <T> transaction(block: suspend () -> T): T {
        // Each snapshot returns how to put its collection back; typed, so no casts are needed.
        fun <K, V> MutableMap<K, V>.snapshot(): () -> Unit = LinkedHashMap(this).let { copy -> { clear(); putAll(copy) } }
        fun <E> MutableList<E>.snapshot(): () -> Unit = toList().let { copy -> { clear(); addAll(copy) } }
        val restore = listOf(
            reminders.snapshot(), occurrences.snapshot(), places.snapshot(), blockers.snapshot(),
            events.snapshot(), proofs.snapshot(), prep.snapshot(), done.snapshot(), work.snapshot(),
        )
        val id = nextId
        try {
            return block()
        } catch (e: Throwable) {
            restore.forEach { it() }
            nextId = id
            throw e
        }
    }

    override suspend fun reminders() = reminders.values.toList()
    override suspend fun reminder(id: Long) = reminders[id]
    /**
     * Like Room (Review-Lauf 4, E14): an unknown id changes nothing; items of this reminder keep
     * their id, others get a new one; a removed item takes its progress along (foreign key).
     */
    override suspend fun saveReminder(reminder: Reminder): Long {
        if (reminder.id != 0L && reminder.id !in reminders) return reminder.id
        val id = if (reminder.id == 0L) nextId++ else reminder.id
        val known = reminders[id]?.checklist.orEmpty().associateBy { it.id }
        val own = known.keys
        val items = reminder.checklist.map {
            val old = known[it.id] ?: return@map it.copy(id = nextId++)
            it.copy(sharedId = it.sharedId ?: old.sharedId, keepWhole = it.keepWhole || old.keepWhole)
        }
        val removed = own - items.map { it.id }.toSet()
        done.removeAll { it.itemId in removed }
        work.removeAll { it.itemId in removed }
        reminders[id] = reminder.copy(id = id, checklist = items)
        return id
    }
    override suspend fun deleteReminder(id: Long) {
        reminders.remove(id)
        val ids = occurrences.values.filter { it.reminderId == id }.map { it.id }.toSet()
        ids.forEach { occurrences.remove(it) }
        events.removeAll { it.occurrenceId in ids }
        proofs.removeAll { it.occurrenceId in ids }
        done.removeAll { it.occurrenceId in ids }
        work.removeAll { it.occurrenceId in ids }
        prep.removeAll { it.reminderId == id }
        blockers.values.removeAll { it.reminderId == id }
    }

    override suspend fun occurrence(id: Long) = occurrences[id]
    override suspend fun countPostponed(reminderId: Long, from: Instant, until: Instant) = events.count { e ->
        occurrences[e.occurrenceId]?.reminderId == reminderId && e.at >= from && e.at < until &&
            (e.type == EventType.POSTPONED || e.type == EventType.DEFERRED && e.detail?.endsWith(Lifecycle.COUNTED) == true)
    }
    override suspend fun openOccurrences() = occurrences.values.filter { it.isOpen }
    override suspend fun openOccurrence(reminderId: Long) =
        occurrences.values.filter { it.reminderId == reminderId && it.isOpen }.minByOrNull { it.id }
    override suspend fun lastResolved(reminderId: Long) =
        occurrences.values.filter { it.reminderId == reminderId && !it.isOpen }.maxWithOrNull(compareBy({ it.resolvedAt!! }, { it.id }))
    override suspend fun lastDone(reminderId: Long) =
        occurrences.values.filter { it.reminderId == reminderId && it.state == OccurrenceState.DONE }.maxWithOrNull(compareBy({ it.resolvedAt!! }, { it.id }))
    override suspend fun recentResolved(reminderId: Long, limit: Int) =
        occurrences.values.filter { it.reminderId == reminderId && !it.isOpen }.sortedWith(compareByDescending<Occurrence> { it.resolvedAt!! }.thenByDescending { it.id }).take(limit)
    override suspend fun countResolved(reminderId: Long, resolution: Resolution, from: Instant, until: Instant) =
        occurrences.values.count {
            it.reminderId == reminderId && it.resolution == resolution && it.countedAt!! >= from && it.countedAt!! < until
        }
    override suspend fun saveOccurrence(occurrence: Occurrence): Long {
        val id = if (occurrence.id == 0L) nextId++ else occurrence.id
        occurrences[id] = occurrence.copy(id = id)
        return id
    }

    override suspend fun deleteOccurrence(id: Long) {
        occurrences.remove(id)
        events.removeAll { it.occurrenceId == id }
        proofs.removeAll { it.occurrenceId == id }
        done.removeAll { it.occurrenceId == id }
        work.removeAll { it.occurrenceId == id }
    }

    override suspend fun addEvent(event: Event) {
        events += event
    }
    override suspend fun events(occurrenceId: Long) = events.filter { it.occurrenceId == occurrenceId }
    override suspend fun addProof(proof: Proof) {
        proofs += proof.copy(id = nextId++)
    }
    override suspend fun lastProofText(reminderId: Long): String? {
        val ids = occurrences.values.filter { it.reminderId == reminderId }.map { it.id }.toSet()
        return proofs.lastOrNull { it.occurrenceId in ids && it.type == ProofType.TEXT }?.text
    }

    override suspend fun work(occurrenceId: Long) = work.filter { it.occurrenceId == occurrenceId }.sortedWith(compareBy({ it.startedAt }, { it.id }))
    override suspend fun workOfReminder(reminderId: Long) =
        work.filter { occurrences[it.occurrenceId]?.reminderId == reminderId }.sortedWith(compareBy({ it.startedAt }, { it.id }))
    override suspend fun saveWork(work: ItemWork): Long {
        if (work.id == 0L) return nextId++.also { this.work += work.copy(id = it) }
        this.work.replaceAll { if (it.id == work.id) work else it }
        return work.id
    }

    override suspend fun prepAnswers(reminderId: Long) = prep.filter { it.reminderId == reminderId }
    override suspend fun addPrepAnswer(answer: PrepAnswer) {
        prep += answer.copy(id = nextId++)
    }

    override suspend fun places() = places.values.toList()
    override suspend fun savePlace(place: Place): Long {
        val id = if (place.id == 0L) nextId++ else place.id
        places[id] = place.copy(id = id)
        return id
    }

    override suspend fun itemsDone(occurrenceId: Long) = done.filter { it.occurrenceId == occurrenceId }
    override suspend fun itemsDoneOfReminder(reminderId: Long) = done.filter { occurrences[it.occurrenceId]?.reminderId == reminderId }
    override suspend fun addItemDone(done: ItemDone) {
        this.done += done.copy(id = nextId++)
    }
    override suspend fun deleteItemsDone(occurrenceId: Long, from: Instant) {
        done.removeAll { it.occurrenceId == occurrenceId && it.doneAt >= from && !it.byOther }
    }
    override suspend fun deleteItemDone(occurrenceId: Long, itemId: Long) {
        done.removeAll { it.occurrenceId == occurrenceId && it.itemId == itemId }
    }

    override suspend fun blockers(reminderId: Long) = blockers.values.filter { it.reminderId == reminderId }
    override suspend fun blocker(id: Long) = blockers[id]
    override suspend fun saveBlocker(blocker: Blocker): Long {
        val id = if (blocker.id == 0L) nextId++ else blocker.id
        blockers[id] = blocker.copy(id = id)
        return id
    }
}
