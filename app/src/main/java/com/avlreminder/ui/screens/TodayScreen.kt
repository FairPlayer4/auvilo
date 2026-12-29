package com.avlreminder.ui.screens

import com.avlreminder.core.model.Place
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Checklists
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayGoalHint
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.rules.SkipReasons
import com.avlreminder.core.rules.SnoozeHint
import com.avlreminder.core.rules.SnoozeHintChoice
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.StockView
import com.avlreminder.core.rules.WeekStatus
import com.avlreminder.core.usecases.CardAnswers
import com.avlreminder.core.usecases.Digests
import com.avlreminder.core.usecases.Entry
import com.avlreminder.core.usecases.Today
import com.avlreminder.cloud.SharesView
import com.avlreminder.ui.EntryCard
import com.avlreminder.ui.Format
import com.avlreminder.ui.ResultBadge
import com.avlreminder.ui.SectionTitle
import com.avlreminder.ui.StockTexts
import com.avlreminder.ui.StrictnessTag
import com.avlreminder.ui.theme.Avl
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** "Heute": what is due now, what comes later today, what is already done. */
@Composable
fun TodayScreen(
    today: Today,
    date: LocalDate,
    zone: ZoneId,
    /** For what depends on the time, e.g. taking back an aborted session (before its maximum). */
    now: Instant,
    onOpenDue: (Entry) -> Unit,
    onEdit: (Reminder) -> Unit,
    modifier: Modifier = Modifier,
    onCompleteEarly: (Entry) -> Unit = {},
    /** "Verwerfen" for an overdue deadline. */
    onDiscard: (Entry) -> Unit = {},
    doNotDisturb: Boolean = false,
    itemsDone: Map<Long, List<ItemDone>> = emptyMap(),
    /** Reminders with a weekly goal and their week so far. */
    weeks: List<Pair<Reminder, WeekStatus>> = emptyList(),
    /** "bis 19:30" while all alarms are paused (PS7), null otherwise. */
    pausedUntil: String? = null,
    onResume: () -> Unit = {},
    places: List<Place> = emptyList(),
    /** Show the one-time hint about the arrival window (Anf. 7.29 OZ9). */
    arrivalHint: Boolean = false,
    onDismissArrivalHint: () -> Unit = {},
    /** Reminders snoozed again and again (NT2). */
    hints: List<SnoozeHint> = emptyList(),
    onHint: (SnoozeHint, SnoozeHintChoice) -> Unit = { _, _ -> },
    /** "Zurücknehmen" after a misclick (Anf. 7.31). */
    onReopen: (Entry) -> Unit = {},
    /** Invitations to shared reminders, and who the others are (design.md 18). */
    shares: SharesView = SharesView(),
    onAccept: (Long, (String?) -> Unit) -> Unit = { _, _ -> },
    onDecline: (Long, () -> Unit) -> Unit = { _, _ -> },
    /** The stocks of the active reminders with their id and title (7.13 C10). */
    stocks: List<Pair<Reminder, StockView>> = emptyList(),
    onAddItem: (Reminder, String, (Boolean) -> Unit) -> Unit = { _, _, done -> done(false) },
    /** "Punkt teilen?" (C10h). */
    onSplit: (Reminder, itemId: Long) -> Unit = { _, _ -> },
    onKeepWhole: (Reminder, itemId: Long) -> Unit = { _, _ -> },
    /** Day goals and where they stand (7.37); their open occurrences are shown only here. */
    dayGoals: List<DayGoalToday> = emptyList(),
    /** "Jetzt gemacht" without proof or checklist. */
    onDoneNow: (Occurrence, done: () -> Unit) -> Unit = { _, done -> done() },
    dayGoalHints: List<DayGoalHint> = emptyList(),
    onDayGoalHint: (DayGoalHint, DayGoalAnswer, done: () -> Unit) -> Unit = { _, _, done -> done() },
    /** The buttons of the due cards per occurrence (7.38 UX8). */
    answers: Map<Long, CardAnswers> = emptyMap(),
    onAct: (Entry, Action, done: () -> Unit) -> Unit = { _, _, done -> done() },
    /** "Erledigt" of a due one that asks for a proof. */
    onProof: (Entry) -> Unit = {},
    /** A point ticked by mistake is open again. */
    onUntick: (Entry, itemId: Long, done: () -> Unit) -> Unit = { _, _, done -> done() },
) {
    @Suppress("NAME_SHADOWING")
    val today = today.copy(
        dueNow = today.dueNow.filter { it.reminder.schedule !is Schedule.DayGoal },
        laterToday = today.laterToday.filter { it.reminder.schedule !is Schedule.DayGoal },
    )

    fun stock(e: Entry): StockView? = stocks.firstOrNull { it.first.id == e.reminder.id }?.second

    /**
     * "0 von 5 erledigt". KRITISCH: there from the start. Coming with the first tick, the line moved
     * the points down by almost one row, and a quick second tap took the first tick back (V1.4a6).
     */
    fun ticked(r: Reminder, o: Occurrence): String? =
        if (r.checklist.isEmpty()) null else "${itemsDone[o.id].orEmpty().size} von ${r.checklist.size} erledigt"

    fun progress(e: Entry): String? = stock(e)?.let(StockTexts::progress) ?: ticked(e.reminder, e.occurrence)

    /** The points of the list (7.13 C11): ticked off here, or in the alarm screen. */
    val points: @Composable (Entry) -> Unit = { e ->
        PointList(
            e.occurrence.id,
            stock(e)?.let { Checklists.points(it) } ?: Checklists.points(e.reminder, e.occurrence, itemsDone[e.occurrence.id].orEmpty()),
            onTick = { item, on, done -> if (on) onAct(e, Action.CheckItem(item), done) else onUntick(e, item, done) },
            onScreen = { if (e.occurrence.state == OccurrenceState.PLANNED) onCompleteEarly(e) else onOpenDue(e) },
        )
    }

    /** "verschoben von 18:00" for one moved before it rang (7.32 VB6). */
    fun moved(e: Entry): String? = e.occurrence.takeIf { !it.hasFired && it.postponeCount > 0 }
        ?.let { "verschoben von ${Format.time(it.dueAt, zone)}" }

    val c = Avl.colors
    var discarding by remember { mutableStateOf<Entry?>(null) }
    var reopening by remember { mutableStateOf<Entry?>(null) }
    val waiting = if (doNotDisturb) today.dueNow.count { !it.reminder.ignoreDnd } + dayGoals.count { it.tight(now) && !it.reminder.ignoreDnd } else 0
    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        if (pausedUntil != null) item { PausedBanner(pausedUntil, onResume) }
        items(shares.invitations, key = { "invitation${it.id}" }) { InvitationCard(it, onAccept, onDecline) }
        if (arrivalHint) {
            item {
                EntryCard(
                    title = "Neu: Ankunft im Zeitraum",
                    detail = "Eine Ankunft zählt erst kurz vor der Uhrzeit (Standard ab 90 min vorher), dann klingelt es " +
                        "5 min später. Bist du schon da, um die Uhrzeit. Einstellbar im Reminder unter „Bei Ankunft“.",
                    highlight = c.accent,
                ) { TextButton(onClick = onDismissArrivalHint, Modifier.testTag("arrivalHintOk")) { Text("OK", color = c.accent) } }
            }
        }
        items(hints, key = { "hint${it.reminder.id}" }) { SnoozeHintCard(it, onHint) }
        items(dayGoalHints, key = { "dayHint${it.reminder.id}" }) { h -> DayGoalHintCard(h) { answer, done -> onDayGoalHint(h, answer, done) } }
        // A list without open points rests until new ones come (C10a); not while its last session runs.
        items(stocks.filter { (r, s) -> s.isEmpty && today.running.none { it.reminder.id == r.id } }, key = { "empty${it.first.id}" }) { (r, _) ->
            EmptyStockCard(r.title, { text, done -> onAddItem(r, text, done) }, Modifier.testTag("empty${r.id}"))
        }
        items(stocks.flatMap { (r, s) -> s.items.filter(Stock::askSplit).map { r to it } }, key = { "split${it.second.id}" }) { (r, item) ->
            SplitCard(r.title, item, onSplit = { onSplit(r, item.id) }, onKeep = { onKeepWhole(r, item.id) })
        }
        if (waiting > 0) {
            item {
                Text(
                    "„Nicht stören“ aktiv – $waiting ${if (waiting == 1) "Reminder wartet" else "Reminder warten"} still bis zum Ende",
                    Modifier.padding(top = 12.dp), color = c.muted, fontSize = 14.sp,
                )
            }
        }
        if (today.dueNow.isEmpty() && today.laterToday.isEmpty() && today.resolved.isEmpty() && today.waiting.isEmpty() && today.overdue.isEmpty() &&
            today.running.isEmpty() && dayGoals.isEmpty()
        ) {
            item {
                Text(
                    "Heute steht nichts mehr an. Mit + legst du einen Reminder an.",
                    Modifier.padding(top = 32.dp), color = c.muted, fontSize = 15.sp,
                )
            }
        }
        // A running session first: back into it with one tap (Anf. 7.11).
        if (today.running.isNotEmpty()) {
            item { SectionTitle("Läuft") }
            items(today.running, key = { "run" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = e.occurrence.startedAt?.let { start ->
                        listOfNotNull("läuft seit ${Format.time(start, zone)}", stock(e)?.items?.firstOrNull { it.running }?.title).joinToString(" · ")
                    },
                    highlight = c.accent,
                    onClick = { onOpenDue(e) },
                    modifier = Modifier.testTag("running${e.occurrence.id}"),
                )
            }
        }
        if (today.dueNow.isNotEmpty()) {
            item { SectionTitle("Jetzt fällig") }
            items(today.dueNow, key = { "due" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = "seit ${Format.time(e.occurrence.currentAt, zone)}" + proofHint(e.reminder),
                    note = progress(e),
                    highlight = c.strict,
                    onClick = { onOpenDue(e) },
                    below = {
                        points(e)
                        CardButtons(
                            e.occurrence.id, answers[e.occurrence.id] ?: CardAnswers(), onAct = { action, done -> onAct(e, action, done) }, onProof = { onProof(e) },
                        )
                    },
                ) { StrictnessTag(e.reminder.strictness) }
            }
        }
        if (dayGoals.isNotEmpty()) {
            item { SectionTitle("Tagesziel") }
            items(dayGoals, key = { "day" + it.reminder.id }) { e ->
                DayGoalCard(
                    e, progress = e.open?.let { ticked(e.reminder, it) }?.let { "Liste: $it" }, now = now,
                    points = { e.open?.let { points(Entry(e.reminder, it)) } },
                    onDone = { done -> e.open?.let { onDoneNow(it, done) } ?: done() },
                    onMore = {
                        e.open?.let { o ->
                            val entry = Entry(e.reminder, o)
                            if (o.state == OccurrenceState.PLANNED) onCompleteEarly(entry) else onOpenDue(entry)
                        }
                    },
                    onEdit = { onEdit(e.reminder) },
                )
            }
        }
        if (today.overdue.isNotEmpty()) {
            // Passed deadlines stay until done or discarded (design 12.4 point 9).
            item { SectionTitle("Überfällig") }
            items(today.overdue, key = { "over" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = Format.rhythm(e.reminder, places),
                    note = progress(e),
                    highlight = c.strict,
                    onClick = { onEdit(e.reminder) },
                    below = { points(e) },
                ) {
                    Column {
                        TextButton(onClick = { onCompleteEarly(e) }) { Text("Erledigen", color = c.accent) }
                        TextButton(onClick = { discarding = e }, Modifier.testTag("discard${e.occurrence.id}")) { Text("Verwerfen", color = c.muted) }
                    }
                }
            }
        }
        if (today.laterToday.isNotEmpty()) {
            item { SectionTitle("Später heute") }
            items(today.laterToday, key = { "later" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = listOfNotNull(
                        moved(e), Format.arrival(e.reminder, e.occurrence, zone, places) ?: goalLine(e.reminder) ?: Format.rhythm(e.reminder, places),
                    ).joinToString(" · "),
                    note = progress(e),
                    time = Format.time(e.occurrence.currentAt, zone),
                    onClick = { onEdit(e.reminder) },
                    below = { points(e) },
                ) {
                    StrictnessTag(e.reminder.strictness)
                    TextButton(onClick = { onCompleteEarly(e) }, Modifier.testTag("early${e.occurrence.id}")) { Text("Vorab", color = c.accent) }
                }
            }
        }
        if (today.waiting.isNotEmpty()) {
            item { SectionTitle("Bei Ankunft") }
            items(today.waiting, key = { "wait" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = if (e.occurrence.awaitsArrival) "verschoben – klingelt bei Ankunft, sonst heute verpasst"
                    else goalLine(e.reminder) ?: "klingelt bei Ankunft ${Format.at(e.reminder.arrival?.placeId ?: 0, places)}",
                    note = progress(e),
                    onClick = { onEdit(e.reminder) },
                    below = { points(e) },
                ) {
                    StrictnessTag(e.reminder.strictness)
                    TextButton(onClick = { onCompleteEarly(e) }) { Text("Vorab", color = c.accent) }
                }
            }
        }
        if (weeks.isNotEmpty()) {
            item { SectionTitle("Diese Woche") }
            items(weeks, key = { "week" + it.first.id }) { (r, w) ->
                EntryCard(title = r.title, detail = Digests.week(w), highlight = if (w.tight) c.strict else null, onClick = { onEdit(r) })
            }
        }
        if (today.resolved.isNotEmpty()) {
            item { SectionTitle("Erledigt") }
            items(today.resolved, key = { "done" + it.occurrence.id }) { e ->
                EntryCard(
                    title = e.reminder.title,
                    detail = e.occurrence.resolvedAt?.let { Format.time(it, zone) + (e.occurrence.sessionDuration?.let { d -> " · ${Format.duration(d)}" } ?: "") },
                    dimmed = true,
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        e.occurrence.resolution?.let { ResultBadge(it, discarded = SkipReasons.discarded(e.reminder, e.occurrence), by = shares.byReminder[e.reminder.id]?.name) }
                        if (Lifecycle.canReopen(e.reminder, e.occurrence, now)) {
                            TextButton(onClick = { reopening = e }, Modifier.testTag("reopen${e.occurrence.id}")) {
                                Text("Zurücknehmen", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(96.dp)) }
    }
    reopening?.let { e ->
        AlertDialog(
            onDismissRequest = { reopening = null },
            title = { Text("„${e.reminder.title}“ zurücknehmen?") },
            text = {
                val started = e.occurrence.startedAt
                if (e.occurrence.resolution == Resolution.ABORTED && started != null) {
                    Text("Die Sitzung läuft mit ihrem Start um ${Format.time(started, zone)} weiter, bis zur maximalen Dauer.")
                } else {
                    Text("Er ist wieder offen und klingelt in 10 Minuten. Ein Nachweis bleibt gespeichert und zählt beim nächsten Erledigt.")
                }
            },
            confirmButton = {
                TextButton(onClick = { onReopen(e); reopening = null }, Modifier.testTag("reopenOk")) { Text("Zurücknehmen") }
            },
            dismissButton = { TextButton(onClick = { reopening = null }) { Text("Abbrechen") } },
        )
    }
    discarding?.let { e ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text("„${e.reminder.title}“ verwerfen?") },
            text = { Text("Die Frist ist vorbei. Verworfen erinnert die App nicht mehr daran; im Verlauf steht er als verworfen.") },
            confirmButton = {
                TextButton(onClick = { onDiscard(e); discarding = null }, Modifier.testTag("discardOk")) { Text("Verwerfen", color = c.strict) }
            },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text("Abbrechen") } },
        )
    }
}

internal fun goalLine(r: Reminder): String? = when {
    r.goal != null && r.minimum != null -> "Ziel ${r.goal} · Minimum ${r.minimum}"
    r.goal != null -> "Ziel ${r.goal}"
    else -> null
}

private fun proofHint(r: Reminder): String {
    val p = r.proof
    if (!p.needsEvidence) return ""
    val parts = listOfNotNull("Foto".takeIf { p.photo }, "Text".takeIf { p.textMinChars != null }, "Audio".takeIf { p.audioMinSeconds != null })
    return " · Nachweis: " + parts.joinToString(" + ")
}

/** "Notaus" (PS7): impossible to overlook, one tap to switch the alarms on again. */
@Composable
private fun PausedBanner(until: String, onResume: () -> Unit) {
    val c = Avl.colors
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.strict)
            .padding(horizontal = 16.dp, vertical = 10.dp).testTag("pausedBanner"),
    ) {
        Text("Notaus an $until", color = c.onStrict, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Fällige Reminder kommen nur still. Offen Gebliebenes zählt als ausgelassen (Notaus).", color = c.onStrict, fontSize = 13.sp)
        TextButton(onClick = onResume, Modifier.testTag("resumeAlarms")) { Text("Notaus ausschalten", color = c.onStrict) }
    }
}

/** "Training schiebst du oft – lieber um 19:15?" (NT2). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnoozeHintCard(hint: SnoozeHint, onHint: (SnoozeHint, SnoozeHintChoice) -> Unit) {
    val c = Avl.colors
    val question = hint.time?.let { "lieber um ${Format.time(it)}?" } ?: "lieber lockerer?"
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.accentSoft)
            .padding(horizontal = 16.dp, vertical = 10.dp).testTag("snoozeHint${hint.reminder.id}"),
    ) {
        Text("„${hint.reminder.title}“ schiebst du oft – $question", color = c.onAccentSoft, fontSize = 15.sp)
        FlowRow {
            hint.time?.let { t ->
                TextButton(onClick = { onHint(hint, SnoozeHintChoice.TIME) }, Modifier.testTag("hintTime")) { Text("Auf ${Format.time(t)}") }
            }
            hint.relax?.let { s ->
                TextButton(onClick = { onHint(hint, SnoozeHintChoice.RELAX) }, Modifier.testTag("hintRelax")) {
                    Text("Strenge: ${Format.strictness(s)}")
                }
            }
            TextButton(onClick = { onHint(hint, SnoozeHintChoice.DISMISS) }, Modifier.testTag("hintDismiss")) { Text("Nein danke", color = c.muted) }
        }
    }
}
