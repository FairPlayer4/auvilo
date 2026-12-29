package com.avlreminder.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayGoalHint
import com.avlreminder.core.rules.DayPlan
import com.avlreminder.core.rules.DayStatus
import com.avlreminder.core.usecases.AlarmView
import com.avlreminder.core.usecases.Digests
import com.avlreminder.core.usecases.PostponeTarget
import com.avlreminder.ui.EntryCard
import com.avlreminder.ui.Format
import com.avlreminder.ui.TimeDialog
import com.avlreminder.ui.rememberBusy
import com.avlreminder.ui.theme.Avl
import java.time.Duration
import java.time.Instant

/** A day goal on "Heute" (7.37); [open] is its next time, today or later. */
data class DayGoalToday(val reminder: Reminder, val open: Occurrence?, val status: DayStatus) {
    /** Its next time is one of today: it can be shifted and the day can be ended. */
    val openToday: Boolean get() = open != null && !status.ended && open.currentAt.atZone(status.plan.zone).toLocalDate() == status.plan.day

    /** Rings or will any moment, not just a silent notice. */
    fun tight(now: Instant): Boolean = openToday && open!!.currentAt <= now && status.plan.tight(now)
}

internal object DayGoalTexts {
    fun possible(plan: DayPlan, possible: Int) = "dann höchstens $possible von ${plan.goal.count}"

    fun tooSoon(ago: Duration) = "Erst ${Format.duration(ago)} her, trotzdem zählen?"
}

/** One entry per day goal: where it stands, "Jetzt gemacht" at any time, the rest in the alarm screen. */
@Composable
internal fun DayGoalCard(
    e: DayGoalToday, progress: String?, now: Instant, points: @Composable () -> Unit,
    onDone: (done: () -> Unit) -> Unit,
    onMore: () -> Unit, onEdit: () -> Unit,
) {
    val c = Avl.colors
    val busy = rememberBusy()
    var asking by remember { mutableStateOf<Duration?>(null) }
    // Proof and checklist need the alarm screen, which asks about the gap itself.
    val direct = !e.reminder.proof.needsEvidence && e.reminder.checklist.isEmpty()
    EntryCard(
        title = e.reminder.title,
        detail = Digests.day(e.status, now),
        note = progress,
        highlight = if (e.tight(now)) c.strict else null,
        onClick = onEdit,
        modifier = Modifier.testTag("dayGoal${e.reminder.id}"),
        below = { points() },
    ) {
        Column(horizontalAlignment = Alignment.End) {
            TextButton(
                onClick = {
                    val soon = e.status.plan.tooSoon(now)
                    if (!direct) onMore() else if (soon != null) asking = soon else busy.run(onDone)
                },
                Modifier.testTag("doneNow${e.reminder.id}"), enabled = !busy.busy && e.open != null,
            ) { Text("Jetzt gemacht", color = c.accent) }
            if (e.openToday) TextButton(onClick = onMore, Modifier.testTag("dayMore${e.reminder.id}")) { Text("Mehr", color = c.muted) }
        }
    }
    asking?.let { ago -> TooSoonDialog(ago, onYes = { asking = null; busy.run(onDone) }, onDismiss = { asking = null }) }
}

/** Done before the gap is over (TZ6): asked, not refused. */
@Composable
internal fun TooSoonDialog(ago: Duration, onYes: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(DayGoalTexts.tooSoon(ago), fontSize = 18.sp) },
        text = { Text("Der Mindestabstand ist noch nicht um. Er zählt dann ab jetzt.") },
        confirmButton = { TextButton(onClick = onYes, Modifier.testTag("tooSoonOk")) { Text("Zählen") } },
        dismissButton = { TextButton(onClick = onDismiss, Modifier.testTag("tooSoonNo")) { Text("Abbrechen") } },
    )
}

/** "Passt das Ziel noch?" (F4): every reason with the change that fits it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayGoalHintCard(hint: DayGoalHint, onAnswer: (DayGoalAnswer, done: () -> Unit) -> Unit) {
    val c = Avl.colors
    val busy = rememberBusy()
    val goal = hint.reminder.schedule as Schedule.DayGoal
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.accentSoft)
            .padding(horizontal = 16.dp, vertical = 10.dp).testTag("dayGoalHint${hint.reminder.id}"),
    ) {
        Text("„${hint.reminder.title}“: Passt das Ziel noch?", color = c.onAccentSoft, fontSize = 15.sp)
        Text(
            "An ${hint.failed} von ${hint.of} Tagen nicht geschafft, meist ${hint.usual} von ${goal.count}. Woran liegt es?",
            color = c.onAccentSoft, fontSize = 13.sp,
        )
        FlowRow {
            @Composable
            fun answer(a: DayGoalAnswer, text: String) = TextButton(
                onClick = { busy.run { done -> onAnswer(a, done) } }, Modifier.testTag("dayHint$a"), enabled = !busy.busy,
            ) { Text(text, color = if (a == DayGoalAnswer.KEEP) c.muted else c.accent) }
            hint.lower?.let { answer(DayGoalAnswer.LOWER, "Ziel zu hoch: auf ${it.count}×") }
            answer(DayGoalAnswer.TIMES, "Keine Zeit: Zeiten ändern")
            hint.warn?.let { answer(DayGoalAnswer.WARN, "Nicht bemerkt: ${it.warn} min vorher") }
            hint.stricter?.let { answer(DayGoalAnswer.STRICTER, "Nicht bemerkt: ${Format.strictness(it)}") }
            answer(DayGoalAnswer.KEEP, "Passt so")
        }
    }
}

/** "Schieben" of a day goal: free or with what it costs; "Dieses Mal auslassen" is one of the times (F2). */
@Composable
internal fun ShiftStep(ui: AlarmView, plan: DayPlan, now: Instant, onShift: (Instant) -> Unit, onBack: () -> Unit) {
    val c = Avl.colors
    var pick by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<PostponeTarget?>(null) }
    StepHeader("Schieben", ui.reminder.title + " · " + Digests.day(DayStatus(plan, ended = false, next = now), now))
    val targets = ui.postponeTargets(now, plan.zone)
    targets.forEach { t ->
        OutlinedButton(
            onClick = { onShift(t.at) }, Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("shift${t.kind}"), enabled = t.allowed,
        ) {
            Column(Modifier.weight(1f)) {
                Text(PostponeText.label(t.kind))
                t.possible?.let { Text(DayGoalTexts.possible(plan, it), color = c.strict, fontSize = 13.sp) }
            }
            Text(Format.time(t.at, plan.zone), color = c.muted)
        }
    }
    OutlinedButton(onClick = { pick = true }, Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("shiftPick")) { Text("Uhrzeit wählen …") }
    val left = ui.postponesLeft
    val limit = when {
        left == null -> null
        left == 0 -> "Das Limit ist aufgebraucht: Schieben geht nur noch, solange es kein Mal kostet."
        else -> "Kostet es ein Mal, zählt es gegen das Limit: noch $left×" + PostponeText.dayPeriod(ui.reminder.postponePeriod) + "."
    }
    limit?.let { Text(it, Modifier.padding(top = 12.dp), color = c.muted, fontSize = 13.sp) }
    TextButton(onClick = onBack, Modifier.padding(top = 8.dp)) { Text("Abbrechen", color = c.muted) }

    if (pick) {
        TimeDialog(
            Format.localTime(targets.firstOrNull()?.at ?: now, plan.zone), onDismiss = { pick = false },
            error = {
                val t = ui.shiftAt(it, now)
                if (t == null) "Heute geht das nicht mehr" else if (!t.allowed) "Kostet ein Mal, und das Limit ist aufgebraucht" else null
            },
        ) { time ->
            // What it costs, or another time because of a quiet time, is said first.
            ui.shiftAt(time, now)?.let { t -> if (t.possible != null || Format.localTime(t.at, plan.zone) != time) confirm = t else onShift(t.at) }
        }
    }
    confirm?.let { t ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Auf ${Format.time(t.at, plan.zone)} schieben?", fontSize = 18.sp) },
            text = { Text(t.possible?.let { DayGoalTexts.possible(plan, it).replaceFirstChar(Char::uppercase) + "." } ?: "Vorher ist Ruhephase.") },
            confirmButton = { TextButton(onClick = { confirm = null; onShift(t.at) }, Modifier.testTag("shiftOk")) { Text("Schieben") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } },
        )
    }
}
