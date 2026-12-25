package com.avlreminder.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.ui.Format
import com.avlreminder.ui.TimeDialog
import com.avlreminder.ui.theme.Avl

/** The schedule "Tagesziel" in the form (Anf. 7.37, design.md 10.3): how often, how far apart, when. */
@Composable
internal fun DayGoalSection(goal: Schedule.DayGoal, onChange: (Schedule.DayGoal) -> Unit) {
    val c = Avl.colors
    val limits = Schedule.DayGoal
    Text("So oft am Tag", color = c.text, fontSize = 14.sp)
    Column(Modifier.testTag("dayCount")) {
        NumberChoice(listOf(2, 3, 4, 5, 6), goal.count, limits.MIN_COUNT..limits.MAX_COUNT, "So oft am Tag", unit = "×") {
            onChange(DayGoals.withCount(goal, it))
        }
    }
    Text("Geschafft ist der Tag ab", Modifier.padding(top = 8.dp), color = c.text, fontSize = 14.sp)
    Column(Modifier.testTag("dayMinimum")) {
        NumberChoice(
            listOfNotNull(DayGoals.suggestedMinimum(goal.count).takeIf { it < goal.count }), goal.minimum, 1..goal.count,
            "Geschafft ist der Tag ab", unit = "×", unlimited = "nur mit dem Ziel",
        ) { onChange(goal.copy(minimum = it)) }
    }
    Text("Mindestabstand", Modifier.padding(top = 8.dp), color = c.text, fontSize = 14.sp)
    Column(Modifier.testTag("dayGap")) {
        NumberChoice(listOf(60, 120, 180, 240), goal.gapMinutes, limits.MIN_GAP..limits.MAX_GAP, "Mindestabstand", unit = "min", text = Format::minutes) {
            onChange(goal.copy(gapMinutes = it))
        }
    }

    Text("Erlaubte Zeiten", Modifier.padding(top = 8.dp), color = c.text, fontSize = 14.sp)
    Windows(goal.windows, "window") { onChange(goal.copy(windows = it)) }
    SwitchLine("Sa und So andere Zeiten", "z. B. später anfangen", goal.weekend != null) {
        onChange(goal.copy(weekend = if (it) goal.windows else null))
    }
    goal.weekend?.let { weekend -> Windows(weekend, "weekend") { onChange(goal.copy(weekend = it)) } }

    Text("Alarm, bevor ein Mal verloren geht", Modifier.padding(top = 8.dp), color = c.text, fontSize = 14.sp)
    Column(Modifier.testTag("dayWarn")) {
        NumberChoice(listOf(15, 30, 60), goal.warnMinutes, limits.MIN_WARN..limits.MAX_WARN, "Alarm, bevor ein Mal verloren geht", unit = "min vorher") {
            onChange(goal.copy(warnMinutes = it))
        }
    }
    if (goal.warn < goal.warnMinutes) {
        Text(
            "Bei ${Format.minutes(goal.gapMinutes)} Abstand höchstens ${goal.warn} min vorher, sonst klingelt es ständig.",
            Modifier.padding(top = 4.dp).testTag("dayWarnCapped"), color = c.muted, fontSize = 13.sp,
        )
    }
    Preview(goal, goal.windows, if (goal.weekend == null) "" else "Mo–Fr: ", "dayPreview")
    goal.weekend?.let { Preview(goal, it, "Sa–So: ", "weekendPreview") }
    Text(
        "Bis dahin kommt nur ein stiller Hinweis. In den Ruhephasen und nach dem letzten Zeitraum ist Ruhe.",
        Modifier.padding(top = 4.dp), color = c.muted, fontSize = 13.sp,
    )
}

/** What the numbers mean for a day, or that they do not fit. */
@Composable
private fun Preview(goal: Schedule.DayGoal, windows: List<TimeWindow>, days: String, tag: String) {
    val c = Avl.colors
    // An odd pair of times has no plan; saving says what is wrong.
    val valid = windows.isNotEmpty() && windows.all { it.from < it.until } && windows.zipWithNext().all { (a, b) -> a.until < b.from }
    val latest = if (valid) DayGoals.firstLatest(goal, windows) else null
    val (text, problem) = when {
        !valid -> "Die Zeiträume passen so nicht zusammen." to true
        latest == null -> "So passen nur ${DayGoals.fits(goal, windows)} Mal in den Tag." to true
        latest == windows.first().from ->
            "Ohne Luft: Schon das erste Mal muss um ${Format.time(latest)} sein." to true
        else -> "Erstes Mal ${Format.time(windows.first().from)} bis ${Format.time(latest)}, letztes spätestens ${Format.time(windows.last().until)}." to false
    }
    Text(days + text, Modifier.padding(top = 8.dp).testTag(tag), color = if (problem) c.strict else c.text, fontSize = 14.sp)
}

/** The allowed times of a day; what lies between them is quiet. */
@Composable
private fun Windows(windows: List<TimeWindow>, tag: String, onChange: (List<TimeWindow>) -> Unit) {
    // Window and whether its beginning or its end is picked.
    var pick by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    windows.forEachIndexed { i, w ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { pick = i to true }, Modifier.testTag("${tag}From$i")) { Text("von ${Format.time(w.from)}") }
            Spacer(Modifier.padding(4.dp))
            OutlinedButton(onClick = { pick = i to false }, Modifier.testTag("${tag}Until$i")) { Text("bis ${Format.time(w.until)}") }
            if (windows.size > 1) {
                TextButton(onClick = { onChange(windows.filterIndexed { j, _ -> j != i }) }, Modifier.testTag("${tag}Remove$i")) { Text("entfernen") }
            }
        }
    }
    DayGoals.withQuiet(windows)?.let { more ->
        TextButton(onClick = { onChange(more) }, Modifier.testTag("${tag}Quiet")) { Text("+ Ruhephase") }
    }
    pick?.let { (i, from) ->
        val w = windows[i]
        TimeDialog(if (from) w.from else w.until, onDismiss = { pick = null }) { t ->
            onChange(windows.mapIndexed { j, old -> if (j != i) old else if (from) old.copy(from = t) else old.copy(until = t) })
        }
    }
}
