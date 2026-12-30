package com.avlreminder.core.rules

import java.time.Duration

/** Vibration patterns of phone and watch in ms: off/on in turns, as Android takes them (design.md 4). */
object Signals {
    /** Long, unusual pattern, easy to tell apart from normal notifications; a full-screen alarm loops it. */
    val ALARM: List<Long> = listOf(0, 800, 200, 800, 200, 100, 100, 100, 100, 100, 1200)

    /** Twice long: the short signal on the watch, clearly not a message. */
    val TWICE: List<Long> = listOf(0, 600, 300, 600)

    /** [ALARM] as often as it takes to fill [duration], cut off to the millisecond. */
    fun alarmFor(duration: Duration): List<Long> {
        val pattern = mutableListOf(0L)
        var left = duration.toMillis()
        while (left > 0) {
            ALARM.drop(1).forEachIndexed { i, ms ->
                val step = minOf(ms, left)
                // The pattern ends and starts vibrating: a repetition prolongs the last "on", or on and off would swap.
                if (i == 0 && pattern.size > 1) pattern[pattern.lastIndex] += step else if (step > 0) pattern += step
                left -= step
            }
        }
        return pattern
    }
}
