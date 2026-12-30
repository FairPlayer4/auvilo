package com.avlreminder.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.rules.Presets
import com.avlreminder.ui.theme.Avl
import kotlinx.coroutines.delay

private val Pill = RoundedCornerShape(999.dp)

@Composable
private fun Badge(text: String, background: Color, color: Color, border: Color? = null) {
    var modifier = Modifier.clip(Pill).background(background)
    if (border != null) modifier = modifier.border(BorderStroke(1.dp, border), Pill)
    Text(
        text, modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
    )
}

/** Only what is out of the ordinary: "deutlich", what a new reminder starts with, is not worth a word (7.38 UX9). */
@Composable
fun StrictnessTag(strictness: Strictness) {
    val c = Avl.colors
    when (strictness) {
        Strictness.STRICT -> Badge(Format.strictness(strictness), Color.Transparent, c.strict, c.strict)
        Presets.DEFAULT_STRICTNESS -> {}
        else -> Badge(Format.strictness(strictness), Color.Transparent, c.muted, c.line)
    }
}

/** Without a name, e.g. because the contact is gone. */
const val OTHER_PERSON = "der anderen Person"

/**
 * [by]: the name of the person who did it, for a shared reminder ("erledigt von Anna").
 * [discarded]: "verworfen" instead of "ausgelassen" ([com.avlreminder.core.rules.SkipReasons.discarded]).
 */
@Composable
fun ResultBadge(resolution: Resolution, discarded: Boolean = false, by: String? = null) {
    val c = Avl.colors
    val text = when {
        resolution == Resolution.BY_OTHER -> "erledigt von ${by ?: OTHER_PERSON}"
        discarded -> "verworfen"
        else -> Format.resolution(resolution)
    }
    when (resolution) {
        Resolution.GOAL -> Badge(text, c.accentFill, Color.White)
        Resolution.MINIMUM -> Badge(text, c.accentSoft, c.onAccentSoft)
        Resolution.NO_PROOF -> Badge(text, c.surface, c.strict, c.strict)
        Resolution.SKIPPED -> Badge(text, c.neutral, c.onNeutral)
        Resolution.MISSED -> Badge(text, c.strict, c.onStrict)
        Resolution.DROPPED -> Badge(text, Color.Transparent, c.muted, c.line)
        Resolution.ABORTED -> Badge(text, c.surface, c.muted, c.line)
        Resolution.BY_OTHER -> Badge(text, c.neutral, c.onNeutral)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier.padding(top = 20.dp, bottom = 8.dp),
        color = Avl.colors.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp,
    )
}

/** One row in a list: optional time column, title and detail, something on the right. */
@Composable
fun EntryCard(
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
    time: String? = null,
    highlight: Color? = null,
    dimmed: Boolean = false,
    /** Further lines in full below [detail]: what to know, and in the warning color what is wrong. */
    note: String? = null,
    warning: String? = null,
    onClick: (() -> Unit)? = null,
    /** Over the full width under everything else: the points of a checklist, buttons. */
    below: (@Composable ColumnScope.() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val c = Avl.colors
    var m = modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(c.surface)
    m = m.border(BorderStroke(if (highlight != null) 1.5.dp else 1.dp, highlight ?: c.line), RoundedCornerShape(14.dp))
    if (onClick != null) m = m.clickable(onClick = onClick)
    Column(m.padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (time != null) {
                Text(time, Modifier.width(52.dp), color = c.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title, color = if (dimmed) c.muted else c.text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrBlank()) Text(detail, color = c.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (note != null) Text(note, color = c.accent, fontSize = 13.sp)
                if (warning != null) Text(warning, color = c.strict, fontSize = 13.sp)
            }
            trailing()
        }
        below?.invoke(this)
    }
}

/**
 * Keeps a button that calls the engine locked until its result is there (V1.3c14 U3, Review-Lauf 7
 * E31): the engine's mutex only queues a second tap, so a double tap ran the command twice (two
 * test alarms, two places). [run] does nothing while busy; the callback it hands over unlocks.
 */
@Stable
class Busy internal constructor(private val state: MutableState<Boolean>) {
    val busy: Boolean get() = state.value

    fun run(start: (done: () -> Unit) -> Unit) {
        if (state.value) return
        state.value = true
        start { state.value = false }
    }
}

/** A [Busy] for one button; after a rebuild of the screen it starts unlocked. */
/**
 * Runs [tick] now, every [every] ms and at once when the screen is shown again. KRITISCH: delay()
 * stands still while the phone sleeps. Without the last a screen left open for hours still had the
 * old time after unlocking, and "Jetzt gemacht" asked "Erst 5 min her?" (V1.4a4, found by K65).
 */
@Composable
fun WhileShown(every: Long, tick: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                tick()
                delay(every)
            }
        }
    }
}

@Composable
fun rememberBusy(): Busy = remember { Busy(mutableStateOf(false)) }
