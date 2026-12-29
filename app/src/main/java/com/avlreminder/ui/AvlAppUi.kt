package com.avlreminder.ui

import com.avlreminder.core.model.Schedule
import com.avlreminder.PlaceSetResult
import com.avlreminder.cloud.CloudPhase
import com.avlreminder.cloud.CloudStatus
import com.avlreminder.cloud.ShareResult
import com.avlreminder.cloud.SharedWith
import com.avlreminder.cloud.SharesView
import com.avlreminder.ui.screens.CloudActions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.avlreminder.core.model.Blocker
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Proof
import com.avlreminder.core.model.Reminder
import com.avlreminder.alarm.AlarmPause
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.Blockers
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayGoalHint
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.ui.screens.DayGoalToday
import com.avlreminder.core.rules.SnoozeHint
import com.avlreminder.core.rules.SnoozeHintChoice
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.Stats
import com.avlreminder.core.rules.StockView
import com.avlreminder.core.rules.WeeklyGoals
import com.avlreminder.core.usecases.CardAnswers
import com.avlreminder.core.usecases.HistoryDay
import com.avlreminder.core.usecases.ReminderSort
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.OverviewTimes
import com.avlreminder.data.Settings
import com.avlreminder.data.SuggestionEntity
import com.avlreminder.data.SuggestionStatus
import com.avlreminder.data.TemplateEntity
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.screens.BlockerActions
import com.avlreminder.ui.screens.EditScreen
import com.avlreminder.ui.screens.HistoryScreen
import com.avlreminder.ui.screens.IntroScreen
import com.avlreminder.ui.screens.PermissionItem
import com.avlreminder.ui.screens.ReminderForm
import com.avlreminder.ui.screens.RemindersScreen
import com.avlreminder.ui.screens.SettingsScreen
import com.avlreminder.ui.screens.ShareForm
import com.avlreminder.ui.screens.ShareTexts
import com.avlreminder.ui.screens.SharingScreen
import com.avlreminder.ui.screens.StatsScreen
import com.avlreminder.ui.screens.SuggestButton
import com.avlreminder.ui.screens.TabHeader
import com.avlreminder.ui.screens.SuggestionDialog
import com.avlreminder.ui.screens.SuggestionsScreen
import com.avlreminder.ui.screens.TemplateChooser
import com.avlreminder.ui.screens.TodayScreen
import com.avlreminder.ui.screens.toTemplate
import com.avlreminder.ui.screens.withTemplate
import com.avlreminder.ui.theme.Avl
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Everything the main UI shows and can do; the activity fills it from the view model. */
data class AppState(
    val today: Today?,
    val reminders: List<Reminder>,
    val openByReminder: Map<Long, Occurrence>,
    val history: List<HistoryDay>,
    val proofs: Map<Long, List<Proof>>,
    val theme: ThemeMode,
    val permissions: List<PermissionItem>,
    /** Current "Startklar" answers per reminder. */
    val prep: Map<Long, Map<Int, PrepAnswer>> = emptyMap(),
    val alert: AlertSettings = AlertSettings(),
    /** "Nicht stören" is on right now. */
    val doNotDisturb: Boolean = false,
    /** The first is "Zuhause" (Anf. 7.29 OZ6). */
    val places: List<Place> = emptyList(),
    /** The one-time hint about the arrival window (OZ9) is still to show. */
    val arrivalHint: Boolean = false,
    val dwellMinutes: Int = Settings.DEFAULT_DWELL,
    /** Done checklist items per occurrence. */
    val itemsDone: Map<Long, List<ItemDone>> = emptyMap(),
    /** The stock per reminder that has one, and the work on its points per occurrence (7.13 C10). */
    val stocks: Map<Long, StockView> = emptyMap(),
    val work: Map<Long, List<ItemWork>> = emptyMap(),
    val reminderSort: ReminderSort = ReminderSort.NEXT_DUE,
    /** Open ones first (Anf. 7.24). */
    val suggestions: List<SuggestionEntity> = emptyList(),
    val overview: OverviewTimes = OverviewTimes(),
    /** Blockers per reminder, open and solved (S5). */
    val blockers: Map<Long, List<Blocker>> = emptyMap(),
    /** Most recently used first; null until loaded. */
    val templates: List<TemplateEntity>? = emptyList(),
    /** Reminders snoozed again and again (NT2). */
    val snoozeHints: List<SnoozeHint> = emptyList(),
    /** Day goals often not reached lately (7.37 F4). */
    val dayGoalHints: List<DayGoalHint> = emptyList(),
    /** The buttons of the due cards on "Heute" per occurrence (7.38 UX8). */
    val cardAnswers: Map<Long, CardAnswers> = emptyMap(),
    /** Interface for Claude (Anf. 7.26 AG11): null = not in this build. */
    val claudeAccess: Boolean? = null,
    /** Cloud backup (A-14): null = not shown. */
    val cloud: CloudStatus? = null,
    /** The contacts for sharing (B3d-1). */
    val contacts: List<com.avlreminder.cloud.Contact> = emptyList(),
    /** Debug build: a contact code can be pasted as text (E-B3d-4). */
    val pasteCode: Boolean = false,
    /** Shared reminders and invitations (design.md 18). */
    val shares: SharesView = SharesView(),
    val local: com.avlreminder.restore.LocalStatus? = null,
    /** Reminders, "Startklar" answers and places are loaded; the form is built only then (Review-Lauf 5). */
    val formReady: Boolean = true,
    /** versionName of the build, for "Einstellungen". */
    val appVersion: String = "",
    /** Show the introduction by itself (fresh install, Anf. 7.28 PS15). */
    val intro: Boolean = false,
)

interface AppActions {
    fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit)
    fun delete(reminderId: Long)
    fun setActive(reminderId: Long, active: Boolean)
    fun setTheme(mode: ThemeMode)
    fun setAlert(settings: AlertSettings)
    fun openAlarm(occurrenceId: Long)
    /** "Vorab erledigen": the alarm screen for an occurrence that is not due yet. */
    fun completeEarly(occurrenceId: Long)
    fun play(path: String)
    /** The microphone next to "+" (7.35 SR9): the same screen as from the widget. */
    fun speak() {}
    /** Sets a place (null: a new one) to the current position and WLAN. */
    fun setPlaceHere(placeId: Long?, name: String, onResult: (PlaceSetResult) -> Unit) {}
    fun dismissArrivalHint() {}
    fun setDwellMinutes(minutes: Int) {}
    fun setReminderSort(sort: ReminderSort) {}
    /** Archive pauses; restore keeps it paused. */
    fun setArchived(reminderId: Long, archived: Boolean) {}
    fun addSuggestion(text: String, important: Boolean, screen: String, reminderId: Long?) {}
    fun updateSuggestion(suggestion: SuggestionEntity) {}
    fun deleteSuggestion(id: Long) {}
    /** Hands the text to another app of the user's choice. */
    fun share(text: String) {}
    fun setOverview(times: OverviewTimes) {}
    /** "Verwerfen" for an overdue deadline. */
    fun discard(occurrenceId: Long) {}
    /** "Zurücknehmen" after a misclick (Anf. 7.31). */
    fun reopen(occurrenceId: Long) {}
    /** A new point for a stock (7.13 C10a); [onResult] says whether it was taken. */
    fun addItem(reminderId: Long, title: String, onResult: (Boolean) -> Unit) {}
    fun reopenItem(reminderId: Long, itemId: Long, onDone: () -> Unit) {}
    /** "Nein danke" to "Punkt teilen?". */
    fun keepWhole(reminderId: Long, itemId: Long) {}
    fun addBlocker(reminderId: Long, text: String) {}
    fun solveBlocker(blockerId: Long) {}
    /** "Als Aufgabe planen": a relaxed one-off for the blocker. */
    fun planTask(blockerId: Long, at: LocalDateTime) {}
    fun saveTemplate(template: TemplateEntity) {}
    fun templateUsed(id: Long) {}
    fun renameTemplate(id: Long, name: String) {}
    fun deleteTemplate(id: Long) {}
    /** "Notaus" (PS7) until then; null switches the alarms on again. */
    fun setAlarmsPaused(until: Instant?) {}
    fun answerSnoozeHint(reminderId: Long, choice: SnoozeHintChoice) {}
    fun answerDayGoal(reminderId: Long, answer: DayGoalAnswer, onDone: () -> Unit) = onDone()
    /** "Jetzt gemacht" of a day goal (7.37 TZ6). */
    fun doneNow(occurrenceId: Long, onDone: () -> Unit) = onDone()
    /** A button or a point of a card on "Heute" (7.38 UX7, UX8), the same as in the notification. */
    fun act(occurrenceId: Long, action: Action, onDone: () -> Unit) = onDone()
    /** "Erledigt" of a due one that asks for a proof: the alarm screen with the proof open. */
    fun openProof(occurrenceId: Long) {}
    /** A point ticked by mistake is open again. */
    fun untick(occurrenceId: Long, itemId: Long, onDone: () -> Unit) = onDone()
    fun setClaudeAccess(on: Boolean) {}
    /** The introduction was finished or skipped; it no longer comes by itself. */
    fun introDone() {}
    /** Sets the test alarm of the introduction; [onResult] gets its time, null if refused. */
    fun probeAlarm(onResult: (LocalDateTime?) -> Unit) {}
    /** "Rückmeldung per E-Mail": a mail app with address and subject (Anf. 7.28 PS15). */
    fun mailFeedback() {}
    /** Shares a reminder with a contact; [onResult] gets null or why it did not work (design.md 18). */
    fun shareReminder(reminderId: Long, account: String, withoutXwing: Boolean, onResult: (ShareResult) -> Unit) {}
    fun acceptShare(invitationId: Long, onResult: (String?) -> Unit) {}
    fun declineShare(invitationId: Long, onResult: () -> Unit) {}
    /** Asks whether the other person changed something. */
    fun syncShares() {}
    val cloud: CloudActions get() = object : CloudActions {}
    val local: com.avlreminder.ui.screens.LocalActions get() = object : com.avlreminder.ui.screens.LocalActions {}
}

/** Simple navigation without a library: one route string, back goes to "today". */
object Routes {
    const val TODAY = "today"
    const val HISTORY = "history"
    const val REMINDERS = "reminders"
    const val SETTINGS = "settings"
    const val SUGGESTIONS = "suggestions"
    /** The introduction (Anf. 7.28 PS15). */
    const val INTRO = "intro"
    /** "Einstellungen → Cloud → Teilen" (B3d-1). */
    const val SHARING = "sharing"
    const val NEW = "edit:0"
    /** "Neuer Reminder": pick a template or start empty. */
    const val CHOOSE = "choose"
    fun edit(id: Long) = "edit:$id"
    /** Editing with a point of the checklist marked ("Punkt teilen?"). */
    fun split(id: Long, itemId: Long) = "edit:$id/$itemId"
    fun fromTemplate(id: Long) = "template:$id"
    /** The form with what was said (7.35 SR9): "spoken:2026-12-26T18:30/Tee machen"; the title may contain anything. */
    fun spoken(title: String, at: LocalDateTime) = "$SPOKEN$at/$title"
    const val SPOKEN = "spoken:"
    fun stats(id: Long) = "stats:$id"
}

@Composable
fun AvlAppUi(
    state: AppState,
    actions: AppActions,
    now: Instant,
    zone: ZoneId,
    startRoute: String = Routes.TODAY,
    /** Record button for the motivation audio; empty in previews and tests. */
    recorder: @Composable (onRecorded: (String, Int) -> Unit) -> Unit = {},
) {
    val c = Avl.colors
    var route by rememberSaveable { mutableStateOf(startRoute) }
    // Saveable like the form draft: they survive the activity being recreated (Review-Lauf 5).
    var problems by rememberSaveable { mutableStateOf(emptyList<String>()) }
    /** Screen name and reminder for the open suggestion dialog. */
    var suggestFrom by rememberSaveable { mutableStateOf<Pair<String, Long?>?>(null) }
    val date = now.atZone(zone).toLocalDate()
    val tab = route in listOf(Routes.TODAY, Routes.HISTORY, Routes.REMINDERS)
    fun go(to: String) {
        problems = emptyList()
        route = to
    }
    // Leaving the introduction in any way counts as seen, so it does not come back by itself.
    fun leaveIntro(to: String) {
        actions.introDone()
        go(to)
    }
    LaunchedEffect(state.intro) { if (state.intro && route == Routes.TODAY) go(Routes.INTRO) }
    BackHandler(enabled = route == Routes.INTRO) { leaveIntro(Routes.TODAY) }
    BackHandler(enabled = route != Routes.TODAY && route != Routes.INTRO) {
        go(
            when {
                route == Routes.SUGGESTIONS || route == Routes.SHARING -> Routes.SETTINGS
                route.startsWith("stats:") -> "edit:" + route.removePrefix("stats:")
                else -> Routes.TODAY
            },
        )
    }
    val sharesPaused = state.cloud?.phase.let { it == null || it == CloudPhase.Off || it == CloudPhase.SignedOut }
    val shareWarning = { shared: SharedWith? -> ShareTexts.warning(shared, sharesPaused, now, zone) }
    // The open groups and the place in the settings stay while one of their pages is open, not after leaving them.
    val kept = rememberSaveableStateHolder()
    LaunchedEffect(tab) { if (tab) kept.removeState(Routes.SETTINGS) }
    val suggestHere: (String) -> Unit = { screen -> suggestFrom = screen to null }
    val resolved = remember(state.history) { state.history.flatMap { d -> d.entries.map { it.occurrence } } }

    Scaffold(
        containerColor = c.background,
        bottomBar = {
            if (tab) {
                NavigationBar(containerColor = c.surface) {
                    listOf(
                        Triple(Routes.TODAY, "Heute", AvlIcons.Today),
                        Triple(Routes.HISTORY, "Verlauf", AvlIcons.History),
                        Triple(Routes.REMINDERS, "Reminder", AvlIcons.List),
                    ).forEach { (r, label, icon) ->
                        NavigationBarItem(selected = route == r, onClick = { go(r) }, icon = { Icon(icon, null) }, label = { Text(label) })
                    }
                }
            }
        },
        floatingActionButton = {
            if (route == Routes.TODAY || route == Routes.REMINDERS) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmallFloatingActionButton(onClick = actions::speak, containerColor = c.accentSoft, contentColor = c.onAccentSoft) {
                        Icon(AvlIcons.Mic, "Reminder sprechen")
                    }
                    FloatingActionButton(onClick = { go(if (state.templates?.isEmpty() == true) Routes.NEW else Routes.CHOOSE) }, containerColor = c.accentFill, contentColor = Color.White) {
                        Icon(AvlIcons.Add, "Neuer Reminder")
                    }
                }
            }
        },
    ) { padding ->
        val m = Modifier.fillMaxSize().padding(padding)
        when {
            route == Routes.TODAY -> Column(m) {
                TabHeader("Heute", { suggestHere("Heute") }, { go(Routes.SETTINGS) }, above = Format.longDay(date))
                val missing = state.permissions.filter { it.required && !it.granted }
                val core = missing.firstOrNull { it.warning != null }
                when {
                    core != null -> PermissionBanner("${core.warning} Hier erlauben.", core.request)
                    missing.isNotEmpty() -> PermissionBanner("Berechtigungen fehlen – ohne sie kann ein Alarm ausbleiben. Hier einrichten.") {
                        go(Routes.SETTINGS)
                    }
                }
                state.today?.let { today ->
                    TodayScreen(
                        today = today, date = date, zone = zone, now = now,
                        onOpenDue = { actions.openAlarm(it.occurrence.id) },
                        onEdit = { go(Routes.edit(it.id)) },
                        onCompleteEarly = { actions.completeEarly(it.occurrence.id) },
                        onDiscard = { actions.discard(it.occurrence.id) },
                        doNotDisturb = state.doNotDisturb,
                        itemsDone = state.itemsDone,
                        weeks = state.reminders.filter { it.active }.mapNotNull { r -> WeeklyGoals.status(r, resolved, date, zone)?.let { r to it } },
                        pausedUntil = state.alert.alarmsPausedUntil?.takeIf { state.alert.alarmsPaused(now) }?.let { AlarmPause.untilText(it, now, zone) },
                        onResume = { actions.setAlarmsPaused(null) },
                        places = state.places,
                        arrivalHint = state.arrivalHint && state.reminders.any { r ->
                            r.active && r.schedule != Schedule.OnArrival && r.arrival?.hasWindow == true
                        },
                        onDismissArrivalHint = actions::dismissArrivalHint,
                        hints = state.snoozeHints,
                        onHint = { h, choice -> actions.answerSnoozeHint(h.reminder.id, choice) },
                        dayGoals = state.reminders.filter { it.active && it.archivedAt == null }.mapNotNull { r ->
                            (r.schedule as? Schedule.DayGoal)?.let { goal ->
                                val open = state.openByReminder[r.id]
                                DayGoalToday(r, open, DayGoals.status(goal, open, resolved.filter { it.reminderId == r.id }, now, zone))
                            }
                        },
                        onDoneNow = { o, done -> actions.doneNow(o.id, done) },
                        dayGoalHints = state.dayGoalHints,
                        onDayGoalHint = { h, answer, done ->
                            actions.answerDayGoal(h.reminder.id, answer) {
                                done()
                                // The answer is stored first, or the open form would save over it.
                                if (answer == DayGoalAnswer.TIMES) go(Routes.edit(h.reminder.id))
                            }
                        },
                        onReopen = { actions.reopen(it.occurrence.id) },
                        answers = state.cardAnswers,
                        onAct = { e, action, done -> actions.act(e.occurrence.id, action, done) },
                        onProof = { actions.openProof(it.occurrence.id) },
                        onUntick = { e, item, done -> actions.untick(e.occurrence.id, item, done) },
                        shares = state.shares, onAccept = actions::acceptShare, onDecline = actions::declineShare,
                        stocks = state.reminders.filter { it.active && it.archivedAt == null }.mapNotNull { r -> state.stocks[r.id]?.let { r to it } },
                        onAddItem = { r, text, done -> actions.addItem(r.id, text, done) },
                        onSplit = { r, item -> go(Routes.split(r.id, item)) },
                        onKeepWhole = { r, item -> actions.keepWhole(r.id, item) },
                    )
                }
            }
            route == Routes.HISTORY -> Column(m) {
                TabHeader("Verlauf", { suggestHere("Verlauf") }, { go(Routes.SETTINGS) })
                HistoryScreen(state.history, state.proofs, date, zone, onPlay = actions::play, itemsDone = state.itemsDone, shares = state.shares, work = state.work)
            }
            route == Routes.REMINDERS -> Column(m) {
                TabHeader("Reminder", { suggestHere("Reminder") }, { go(Routes.SETTINGS) })
                RemindersScreen(
                    reminders = state.reminders, openByReminder = state.openByReminder, today = date, zone = zone,
                    onEdit = { go(Routes.edit(it.id)) },
                    onSetActive = { r, active -> actions.setActive(r.id, active) },
                    sort = state.reminderSort, onSort = actions::setReminderSort,
                    onRestore = { actions.setArchived(it.id, false) },
                    places = state.places,
                    shares = state.shares, shareWarning = shareWarning, onAccept = actions::acceptShare, onDecline = actions::declineShare,
                    stocks = state.stocks, itemsDone = state.itemsDone,
                )
            }
            route == Routes.SETTINGS -> kept.SaveableStateProvider(Routes.SETTINGS) {
                Box(m) {
                    SettingsScreen(
                        theme = state.theme, onTheme = actions::setTheme, alert = state.alert, onAlert = actions::setAlert,
                        onPause = actions::setAlarmsPaused, now = now, zone = zone, version = state.appVersion,
                        claudeAccess = state.claudeAccess, onClaudeAccess = actions::setClaudeAccess,
                        cloud = state.cloud, cloudActions = actions.cloud, onSharing = { go(Routes.SHARING) },
                        local = state.local, localActions = actions.local,
                        permissions = state.permissions, onBack = { go(Routes.TODAY) },
                        places = state.places, onSetPlace = actions::setPlaceHere,
                        dwellMinutes = state.dwellMinutes, onDwell = actions::setDwellMinutes,
                        openSuggestions = state.suggestions.count { it.status == SuggestionStatus.OPEN },
                        onSuggestions = { go(Routes.SUGGESTIONS) },
                        onIntro = { go(Routes.INTRO) },
                        onMail = actions::mailFeedback,
                        overview = state.overview, onOverview = actions::setOverview,
                        templates = state.templates.orEmpty(), onRenameTemplate = actions::renameTemplate, onDeleteTemplate = actions::deleteTemplate,
                    )
                    SuggestButton({ suggestHere("Einstellungen") }, Modifier.align(Alignment.TopEnd).padding(4.dp))
                }
            }
            route == Routes.INTRO -> IntroScreen(
                permissions = state.permissions,
                onProbe = actions::probeAlarm,
                onFirstReminder = { leaveIntro(if (state.templates?.isEmpty() == true) Routes.NEW else Routes.CHOOSE) },
                onDone = { leaveIntro(Routes.TODAY) },
                onMail = actions::mailFeedback,
                modifier = m,
                paused = state.alert.alarmsPaused(now),
                onResume = { actions.setAlarmsPaused(null) },
            )
            route == Routes.SHARING -> when (val cloud = state.cloud) {
                // Built without a server: there is nothing to share.
                null -> LaunchedEffect(Unit) { go(Routes.SETTINGS) }
                else -> SharingScreen(cloud, state.contacts, actions.cloud, state.pasteCode, onBack = { go(Routes.SETTINGS) }, modifier = m)
            }
            route == Routes.SUGGESTIONS -> Box(m) {
                SuggestionsScreen(
                    state.suggestions, zone, onBack = { go(Routes.SETTINGS) },
                    onUpdate = actions::updateSuggestion, onDelete = actions::deleteSuggestion, onShare = actions::share,
                )
                SuggestButton({ suggestHere("Verbesserungen") }, Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
            route.startsWith("stats:") -> {
                val reminder = state.reminders.firstOrNull { it.id == route.removePrefix("stats:").toLong() }
                if (reminder == null) {
                    // Deleted meanwhile.
                    LaunchedEffect(Unit) { go(Routes.REMINDERS) }
                } else {
                    Box(m) {
                        StatsScreen(
                            reminder, Stats.of(reminder, resolved, now, zone), WeeklyGoals.status(reminder, resolved, date, zone),
                            onBack = { go(Routes.edit(reminder.id)) },
                        )
                        SuggestButton({ suggestFrom = "Statistik" to reminder.id }, Modifier.align(Alignment.TopEnd).padding(4.dp))
                    }
                }
            }
            route == Routes.CHOOSE -> when (val templates = state.templates) {
                null -> {}
                // The last template was deleted meanwhile: straight to the empty form.
                emptyList<TemplateEntity>() -> LaunchedEffect(Unit) { go(Routes.NEW) }
                else -> TemplateChooser(
                    templates,
                    onPick = { t ->
                        if (t == null) {
                            go(Routes.NEW)
                        } else {
                            actions.templateUsed(t.id)
                            go(Routes.fromTemplate(t.id))
                        }
                    },
                    onCancel = { go(Routes.TODAY) },
                    modifier = m,
                )
            }
            route.startsWith("edit:") || route.startsWith("template:") || route.startsWith(Routes.SPOKEN) -> if (!state.formReady || (route.startsWith("template:") && state.templates == null)) {
                // Built once reminders, "Startklar" answers, places (and templates) are loaded: a cold
                // start on this route would otherwise build it from what was there first (Review-Lauf 5).
                Box(m)
            } else {
                    val fromTemplate = route.startsWith("template:")
                    val spoken = route.startsWith(Routes.SPOKEN)
                    val id = if (fromTemplate || spoken) 0L else route.removePrefix("edit:").substringBefore('/').toLong()
                    val existing = state.reminders.firstOrNull { it.id == id }
                    val shared = existing?.let { state.shares.byReminder[it.id] }?.takeIf { it.active }
                    // What the other person changes; the form takes it over unless it is being edited.
                    val current = existing?.takeIf { shared != null }?.let { listOf(it.title, it.why, it.schedule, it.checklist) }
                    LaunchedEffect(route, shared != null) { if (shared != null) actions.syncShares() }
                    val initial = remember(route, existing != null, current) {
                        val template = if (fromTemplate) state.templates?.firstOrNull { it.id == route.removePrefix("template:").toLong() } else null
                        existing?.let { ReminderForm.of(it, date, state.prep[it.id].orEmpty(), state.places.firstOrNull()?.id) }
                            ?: ReminderForm.new(now, zone, state.places.firstOrNull()?.id).let { f -> template?.let { f.withTemplate(it) } ?: f }
                    }
                    // What was said is not saved yet: it counts as typed, so leaving the form asks (UX4).
                    val draft = remember(route) {
                        if (spoken) initial.spoken(route.removePrefix(Routes.SPOKEN).substringAfter('/'), LocalDateTime.parse(route.removePrefix(Routes.SPOKEN).substringBefore('/'))) else initial
                    }
                    val blockers = existing?.let { state.blockers[it.id] }.orEmpty()
                    key(route, existing != null) {
                        EditScreen(
                            initial = initial,
                            draft = draft,
                            problems = problems,
                            places = state.places,
                            onSave = { form, before ->
                                val reminder = form.toReminder(now)?.let { edited ->
                                    val shown = before.toReminder(now)
                                    if (existing != null && shown != null && shared != null) Shared.saved(shown, edited, existing) else edited
                                }
                                if (reminder == null) {
                                    problems = listOf("Mindestens einen Wochentag wählen")
                                } else {
                                    actions.save(reminder, form.prepAnswers(now)) { result ->
                                        when (result) {
                                            is SaveResult.Saved -> go(Routes.TODAY)
                                            is SaveResult.Invalid -> problems = result.problems
                                        }
                                    }
                                }
                            },
                            onCancel = { go(Routes.TODAY) },
                            onDelete = existing?.let { r -> { actions.delete(r.id); go(Routes.TODAY) } },
                            modifier = m,
                            recorder = recorder,
                            play = actions::play,
                            onSuggest = { suggestFrom = (if (id == 0L) "Neuer Reminder" else "Bearbeiten") to existing?.id },
                            onArchive = existing?.let { r -> { archived -> actions.setArchived(r.id, archived); go(Routes.REMINDERS) } },
                            archived = existing?.archivedAt != null,
                            onStats = existing?.takeIf(Stats::exist)?.let { r -> { go(Routes.stats(r.id)) } },
                            statsOnTop = existing != null && Stats.prominent(existing),
                            onCheckItems = existing?.takeIf { it.checklist.isNotEmpty() && it.active }
                                ?.let { state.openByReminder[it.id] }?.let { o -> { actions.completeEarly(o.id) } },
                            onSaveTemplate = { name, form -> actions.saveTemplate(form.toTemplate(name, now)) },
                            blockers = blockers,
                            stock = existing?.let { state.stocks[it.id] },
                            onReopenItem = existing?.let { r -> { item, done -> actions.reopenItem(r.id, item, done) } },
                            splitItem = route.takeIf { it.startsWith("edit:") }?.substringAfter('/', "")?.toLongOrNull(),
                            share = existing?.takeIf { state.cloud != null }?.let { r ->
                                ShareForm(
                                    contacts = state.contacts, shared = state.shares.byReminder[r.id],
                                    problem = Shared.problem(r, hasOpen = r.id in state.openByReminder), paused = sharesPaused,
                                    warning = shareWarning(state.shares.byReminder[r.id]),
                                    onShare = { account, withoutXwing, onResult -> actions.shareReminder(r.id, account, withoutXwing, onResult) },
                                    onContacts = { go(Routes.SHARING) },
                                )
                            },
                            blockerActions = existing?.let { r ->
                                BlockerActions(
                                    add = { actions.addBlocker(r.id, it) },
                                    solve = actions::solveBlocker,
                                    plan = actions::planTask,
                                    suggestedTime = Blockers.suggestTaskTime(state.openByReminder[r.id]?.currentAt, now, zone),
                                    taskAt = { taskId -> state.openByReminder[taskId]?.currentAt },
                                )
                            },
                        )
                    }
            }
        }
    }
    suggestFrom?.let { (screen, reminderId) ->
        SuggestionDialog(
            onSave = { text, important ->
                actions.addSuggestion(text, important, screen, reminderId)
                suggestFrom = null
            },
            onDismiss = { suggestFrom = null },
        )
    }
}

@Composable
private fun PermissionBanner(text: String, onClick: () -> Unit) {
    val c = Avl.colors
    Text(
        text,
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(c.strict).clickable(onClick = onClick).padding(12.dp),
        color = c.onStrict, fontWeight = FontWeight.SemiBold,
    )
}
