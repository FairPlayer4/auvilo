package com.avlreminder.core.model

import java.time.LocalDate

/**
 * The name of an occurrence, the same on both phones of a shared reminder (design.md 18.1). It does
 * not contain the time: a changed time must not make another termin of it. [toString] is the form
 * in the database and between the phones; [parse] takes only exactly that form, so that one termin
 * never has two names.
 */
sealed interface Termin {
    /** "2026-12-22/1": the planned [day] and which time of that day it is, from 1. */
    data class Slot(val day: LocalDate, val number: Int = 1) : Termin, Comparable<Slot> {
        override fun compareTo(other: Slot): Int = compareValuesBy(this, other, Slot::day, Slot::number)
        override fun toString() = "$day/$number"
    }

    /** "runde/3": a one-off or a deadline, set for the third time. */
    data class Round(val number: Int) : Termin {
        override fun toString() = "$ROUND$number"
    }

    companion object {
        private const val ROUND = "runde/"

        /** Null for anything but the exact form. */
        fun parse(text: String): Termin? = runCatching {
            val number = text.substringAfterLast('/').toInt()
            if (text.startsWith(ROUND)) Round(number) else Slot(LocalDate.parse(text.substringBeforeLast('/')), number)
        }.getOrNull()?.takeIf { it.toString() == text && it.count > 0 }

        private val Termin.count: Int get() = when (this) {
            is Slot -> number
            is Round -> number
        }
    }
}
