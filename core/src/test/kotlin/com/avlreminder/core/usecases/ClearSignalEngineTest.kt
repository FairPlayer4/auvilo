package com.avlreminder.core.usecases

import com.avlreminder.core.FakeAlarms
import com.avlreminder.core.FakeDevice
import com.avlreminder.core.FakeRepository
import com.avlreminder.core.MutableClock
import com.avlreminder.core.at
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.ports.AlarmKind
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlarmLevel
import com.avlreminder.core.rules.AlarmLevel.BANNER
import com.avlreminder.core.rules.AlarmLevel.CLEAR
import com.avlreminder.core.rules.AlarmLevel.SILENT
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** "deutlich" through the engine (Anf. 7.39 DS1–DS3): a clear signal, an hour of short ones, again. */
class ClearSignalEngineTest {
    private val clock = MutableClock(at(26, 8))
    private val repo = FakeRepository()
    private val alarms = FakeAlarms()
    private val device = FakeDevice()
    private val engine = ReminderEngine(repo, alarms, clock, device = device)

    private suspend fun create(edit: (Reminder) -> Reminder = { it }): Long {
        val r = edit(reminder(Schedule.Daily(LocalTime.of(18, 0))).copy(strictness = Strictness.CLEAR))
        return repo.openOccurrence((engine.save(r) as SaveResult.Saved).id)!!.id
    }

    /** Lets the planned alarm of [occurrence] ring; when and how loud. */
    private suspend fun next(occurrence: Long): Pair<Instant, AlarmLevel> {
        clock.now = alarms.set[occurrence]!!.first
        return clock.now to engine.onAlarm(occurrence)!!.level
    }

    private suspend fun rounds(occurrence: Long, count: Int) = List(count) { next(occurrence) }

    @Test
    fun `clear at the time, short every ten minutes, clear again every hour`() = runTest {
        val o = create()
        assertEquals(AlarmKind.ALARM_CLOCK, alarms.set[o]!!.second)
        val rings = rounds(o, 13)
        assertEquals((0L..12).map { at(26, 18).plus(Duration.ofMinutes(10 * it)) }, rings.map { it.first })
        assertEquals(listOf(at(26, 18), at(26, 19), at(26, 20)), rings.filter { it.second == CLEAR }.map { it.first })
        assertEquals(10, rings.count { it.second == BANNER })
    }

    @Test
    fun `snoozed it is clear at the new time and the hour starts anew`() = runTest {
        val o = create()
        rounds(o, 3)
        engine.act(o, Action.Snooze(Duration.ofMinutes(10)))
        assertEquals(at(26, 18, 30) to CLEAR, next(o))
        assertEquals(List(5) { BANNER }, rounds(o, 5).map { it.second })
        assertEquals(at(26, 19, 30) to CLEAR, next(o))
    }

    @Test
    fun `a signal kept silent is made up for in the next audible round`() = runTest {
        val o = create()
        device.dnd = true
        assertEquals(listOf(SILENT, SILENT), rounds(o, 2).map { it.second })
        assertEquals(0, repo.events.count { it.type == EventType.CLEAR_SIGNAL })
        device.dnd = false
        assertEquals(at(26, 18, 20) to CLEAR, next(o))
        assertEquals(BANNER, next(o).second)
    }

    @Test
    fun `the checks of a session are clear each time and leave no signal behind`() = runTest {
        val o = create { it.copy(session = SessionSpec(checkMinutes = 10, checkStrictness = Strictness.CLEAR)) }
        next(o)
        engine.start(o)
        assertEquals(listOf(CLEAR, CLEAR), rounds(o, 2).map { it.second })
        assertEquals(1, repo.events.count { it.type == EventType.CLEAR_SIGNAL })
    }
}
