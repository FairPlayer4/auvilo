package com.avlreminder.core.rules

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SignalsTest {
    @Test
    fun `a signal lasts exactly as long as asked, with the pattern of the alarm`() {
        assertEquals(listOf(0L, 800, 200, 500), Signals.alarmFor(Duration.ofMillis(1500)))
        assertEquals(Signals.ALARM, Signals.alarmFor(Duration.ofMillis(Signals.ALARM.sum())))
        for (seconds in listOf(1L, 5, 7, 10)) assertEquals(seconds * 1000, Signals.alarmFor(Duration.ofSeconds(seconds)).sum())
    }

    @Test
    fun `repeated it goes on vibrating where the pattern ends and starts, on and off do not swap`() {
        assertEquals(Signals.ALARM.dropLast(1) + listOf(2000L, 200, 300), Signals.alarmFor(Duration.ofSeconds(5)))
    }
}
