package com.avlreminder.core.rules

import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Strictness.CLEAR
import com.avlreminder.core.model.Strictness.NORMAL
import com.avlreminder.core.model.Strictness.RELAXED
import com.avlreminder.core.model.Strictness.STRICT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.LocalTime

class EscalationTest {
    private val s = AlertSettings()
    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

    @Test
    fun `do not disturb makes everything silent`() {
        for (strictness in listOf(RELAXED, CLEAR, NORMAL, STRICT)) {
            assertEquals(AlarmLevel.SILENT, Escalation.level(strictness, t(12), s, doNotDisturb = true))
            assertEquals(AlarmLevel.SILENT, Escalation.level(strictness, t(19), s, doNotDisturb = true))
        }
    }

    @Test
    fun `without do not disturb the night is no longer silent`() {
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(NORMAL, t(2), s))
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(NORMAL, t(22), s))
    }

    @Test
    fun `reminders that ignore do not disturb ring as usual`() {
        assertEquals(AlarmLevel.BANNER, Escalation.level(RELAXED, t(12), s, doNotDisturb = true, ignoreDnd = true))
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(NORMAL, t(6), s, doNotDisturb = true, ignoreDnd = true))
        assertEquals(AlarmLevel.FULLSCREEN_LOUD, Escalation.level(STRICT, t(19), s, doNotDisturb = true, ignoreDnd = true))
    }

    @Test
    fun `relaxed shows a banner with vibration`() {
        assertEquals(AlarmLevel.BANNER, Escalation.level(RELAXED, t(12), s))
    }

    @Test
    fun `clear gives its signal when it is due, a banner otherwise, never full screen`() {
        assertEquals(AlarmLevel.CLEAR, Escalation.level(CLEAR, t(12), s))
        assertEquals(AlarmLevel.CLEAR, Escalation.level(CLEAR, t(19), s))
        assertEquals(AlarmLevel.BANNER, Escalation.level(CLEAR, t(19), s, clearDue = false))
        assertEquals(AlarmLevel.CLEAR, Escalation.level(CLEAR, t(12), s, doNotDisturb = true, ignoreDnd = true))
    }

    @Test
    fun `the clear signal is due at the time agreed on and every hour after the last one`() {
        val early = Duration.ofMinutes(1)
        fun due(last: java.time.Instant?, now: java.time.Instant, agreed: java.time.Instant = at(26, 18)) = Escalation.clearDue(last, agreed, now, early)
        assertTrue(due(null, at(26, 18)))
        assertFalse(due(at(26, 18), at(26, 18, 10)))
        assertFalse(due(at(26, 18), at(26, 18, 58)))
        // An alarm may come a little early: at the hour's mark all the same.
        assertTrue(due(at(26, 18), at(26, 18, 59)))
        assertFalse(due(at(26, 19), at(26, 19, 50)))
        // Snoozed: the signal before the new time does not count, one a little early does.
        assertTrue(due(at(26, 18), at(26, 18, 10), agreed = at(26, 18, 10)))
        assertTrue(due(at(26, 18), at(26, 18, 1), agreed = at(26, 18, 1)))
        assertFalse(due(at(26, 17, 59).plusSeconds(30), at(26, 18, 10)))
    }

    @Test
    fun `normal is full screen but never loud`() {
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(NORMAL, t(7), s))
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(NORMAL, t(19), s))
    }

    @Test
    fun `strict is loud from 18`() {
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(STRICT, t(17, 59), s))
        assertEquals(AlarmLevel.FULLSCREEN_LOUD, Escalation.level(STRICT, t(18), s))
        assertEquals(AlarmLevel.FULLSCREEN_LOUD, Escalation.level(STRICT, t(23, 30), s))
        assertEquals(AlarmLevel.FULLSCREEN, Escalation.level(STRICT, t(2), s))
    }

    @Test
    fun `settings must be consistent`() {
        assertThrows<IllegalArgumentException> { AlertSettings(loudFrom = t(23), dayEnd = t(22)) }
    }

    @Test
    fun `next round always comes ten minutes later`() {
        assertEquals(at(26, 12, 10), Escalation.nextRound(at(26, 12)))
        assertEquals(at(26, 2, 10), Escalation.nextRound(at(26, 2)))
    }

    @Test
    fun `missed at the end of the due day`() {
        assertEquals(at(26, 23), Escalation.missedAt(at(26, 18), ZONE, s))
        assertEquals(at(26, 23), Escalation.missedAt(at(26, 2), ZONE, s))
    }

    @Test
    fun `due after the day end means missed at the next day end`() {
        assertEquals(at(27, 23), Escalation.missedAt(at(26, 23, 30), ZONE, s))
        assertEquals(at(27, 22), Escalation.missedAt(at(26, 22), ZONE, AlertSettings(dayEnd = t(22))))
    }

    @Test
    fun `snooze buttons past the day end are hidden`() {
        val missed = at(26, 23)
        assertEquals(listOf(30, 60), Escalation.snoozeOptions(listOf(30, 60), at(26, 21), missed))
        assertEquals(listOf(30), Escalation.snoozeOptions(listOf(30, 60), at(26, 22), missed))
        assertEquals(emptyList<Int>(), Escalation.snoozeOptions(listOf(30, 60), at(26, 22, 30), missed))
    }
}
