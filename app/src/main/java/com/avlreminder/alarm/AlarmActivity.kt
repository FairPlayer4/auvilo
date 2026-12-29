package com.avlreminder.alarm

import androidx.annotation.VisibleForTesting
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.avlreminder.cloud.SharesView
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.StockItem
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.usecases.AlarmView
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.graph
import com.avlreminder.system.Diag
import com.avlreminder.ui.WhileShown
import com.avlreminder.ui.screens.AlarmContent
import com.avlreminder.ui.screens.AlarmDevices
import com.avlreminder.ui.screens.NoteStep
import com.avlreminder.ui.theme.Avl
import com.avlreminder.ui.theme.AvlTheme
import kotlinx.coroutines.launch
import java.io.File
import java.time.Duration
import java.time.ZoneId

/** Full-screen alarm, also over the lock screen. Always dark. */
class AlarmActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_ID = "occurrence"
        private const val EXTRA_EARLY = "early"
        private const val EXTRA_PROOF = "proof"
        private const val STATE_NOTES = "notes"

        /**
         * [early]: complete before the reminder is due ("vorab erledigen"). [proof]: "Erledigt" was
         * tapped on "Heute" already, the screen opens with the proof (7.38 UX8).
         */
        fun intent(context: Context, occurrenceId: Long, early: Boolean = false, proof: Boolean = false): Intent =
            Intent(context, AlarmActivity::class.java)
                // Its own data, so each notification keeps its own PendingIntent.
                .setData("avl://alarm/$occurrenceId${if (early) "/early" else ""}".toUri())
                .putExtra(EXTRA_ID, occurrenceId)
                .putExtra(EXTRA_EARLY, early)
                .putExtra(EXTRA_PROOF, proof)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private var occurrenceId by mutableLongStateOf(-1L)
    /** Bumped after a checklist item, so the screen shows the new state. */
    private var version by mutableIntStateOf(0)
    private var early = false
    /** The proof is to open by itself; once, not again when the screen is rebuilt. */
    private var proofFirst by mutableStateOf(false)
    /** The proof screen is open and the alarm paused. */
    private var proofRunning = false
    /** The proof was paused because the app went to the background; resumes on return. */
    private var proofLeft = false
    /** The session of a stock that just ended here and may get its notes (7.13 C10g); -1: none. */
    private var notesFor by mutableLongStateOf(-1L)
    /** An answer that may end such a session is on its way: the screen waits for the notes instead of closing. */
    private var ending = false
    /** Volume keys as shutter while the proof camera is on screen (N2a). */
    @VisibleForTesting
    internal val shutterKeys = ShutterKeys()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = shutterKeys.onKey(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = shutterKeys.onKey(event) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        occurrenceId = intent.getLongExtra(EXTRA_ID, -1)
        early = intent.getBooleanExtra(EXTRA_EARLY, false)
        proofFirst = savedInstanceState == null && intent.getBooleanExtra(EXTRA_PROOF, false)
        notesFor = savedInstanceState?.getLong(STATE_NOTES, -1L) ?: -1L
        setContent {
            AvlTheme(dark = true) { if (notesFor != -1L) NoteHost(notesFor) else AlarmHost(occurrenceId) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_NOTES, notesFor)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        switchTo(intent)
    }

    /**
     * Another alarm while the proof of this one is open: the old proof ends, so its alarm rings
     * again after the grace (N0, Review-Lauf 1), and coming back does not start a proof for the new one.
     */
    @VisibleForTesting
    internal fun switchTo(intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1)
        if (id != occurrenceId) {
            if (proofRunning) abortProof(occurrenceId)
            proofLeft = false
            // An alarm that rings comes before the notes of the last session.
            notesFor = -1
        }
        occurrenceId = id
        early = intent.getBooleanExtra(EXTRA_EARLY, false)
        proofFirst = intent.getBooleanExtra(EXTRA_PROOF, false)
    }

    override fun onStart() {
        super.onStart()
        if (proofLeft) {
            proofLeft = false
            startProof(occurrenceId)
        }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app with the proof open must not keep the alarm quiet (requirement N0).
        if (proofRunning && !isChangingConfigurations) {
            proofLeft = true
            abortProof(occurrenceId)
        }
    }

    @Composable
    private fun AlarmHost(id: Long) {
        val graph = remember { graph }
        val zone = ZoneId.systemDefault()
        val ui by produceState<AlarmView?>(null, id, version) {
            value = load(id)
        }
        // Close as soon as the occurrence is resolved or snoozed elsewhere (notification, other device action).
        LaunchedEffect(id) {
            var last: OccurrenceState? = null
            graph.repository.observeOpenOccurrences().collect { open ->
                val o = open.firstOrNull { it.id == id }
                if (o == null || (o.state == OccurrenceState.PLANNED && !early)) {
                    if (!ending) finish()
                } else if (o.state != last) {
                    // Started, or a check answered elsewhere: the screen shows the new state (Anf. 7.11).
                    if (last != null) version++
                    last = o.state
                }
            }
        }
        var now by remember { mutableStateOf(graph.now()) }
        WhileShown(every = 15_000) { now = graph.now() }
        val shares by graph.shares.view.collectAsStateWithLifecycle(SharesView())
        // Another alarm (switchTo): nothing of the old one's screen stays – view, photo, text (Review-Lauf 5).
        val current = ui?.takeIf { it.occurrence.id == id } ?: return
        key(id) {
            AlarmContent(
                ui = current,
                now = now,
                zone = zone,
                onComplete = { minimumOnly, evidence, note -> act(id, Action.Complete(minimumOnly, evidence, note)) },
                onSnooze = { act(id, Action.Snooze(Duration.ofMinutes(it.toLong()))) },
                onPostpone = { act(id, Action.Postpone(it)) },
                onSkip = { act(id, Action.Skip(it)) },
                onCheckItem = { itemId, evidence -> act(id, Action.CheckItem(itemId, evidence), stay = true) },
                onLeave = ::finish,
                onDeferRest = { act(id, Action.DeferRest(it)) },
                onBlockerSolved = { act(id, Action.Complete(minimumOnly = false, blockerSolved = true)) },
                onTomorrow = { act(id, Action.CloseWindow(it)) },
                onAnswerAsk = { text, plan -> answerAsk(id, text, plan) },
                onSuggest = { text, important -> graph.scope.launch { graph.addSuggestion(text, important, "Alarm", current.reminder) } },
                onStartProof = { startProof(id) },
                onAbortProof = { abortProof(id) },
                openProof = proofFirst, onProofOpened = { proofFirst = false },
                // Started, the screen becomes the session screen; "Noch dran" goes back to the task.
                onStart = { act(id, Action.Start(it), stay = true) },
                onStartLater = { at, items -> act(id, Action.StartLater(at, items)) },
                onFocus = { act(id, Action.Focus(it), stay = true) },
                onAddItem = { title, done -> addItem(current.reminder.id, title, done) },
                onStillOn = { act(id, Action.StillOn) },
                onAbort = { act(id, Action.Abort) },
                partner = shares.byReminder[current.reminder.id]?.name,
                devices = AlarmDevices(
                    camera = { onPhoto -> ProofCamera(id, shutterKeys, onPhoto) },
                    recorder = { onRecorded -> AudioRecorder("occ-$id", "● Aufnahme starten", onRecorded) },
                    play = { AudioPlayer.play(this, it) },
                ),
            )
        }
    }

    /** "Wo stehst du, was kommt als Nächstes?" after a session of a stock (7.13 C10g). */
    @Composable
    private fun NoteHost(id: Long) {
        val items by produceState<List<StockItem>?>(null, id) { value = graph.withEngine { it.toNote(id) } }
        val open = items ?: return
        LaunchedEffect(open) { if (open.isEmpty()) finish() }
        Box(Modifier.fillMaxSize().background(Avl.colors.background)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp)) {
                NoteStep(
                    title = "Für das nächste Mal", items = open,
                    onSave = { notes, done ->
                        lifecycleScope.launch {
                            graph.withEngine { e -> notes.forEach { e.note(id, it.itemId, it.text, it.audio) } }
                            done()
                            finish()
                        }
                    },
                    onSkip = { recorded ->
                        recorded.forEach { File(it).delete() }
                        finish()
                    },
                    recorder = { itemId, onRecorded -> AudioRecorder("note-$itemId", "● Lieber aufnehmen", onRecorded) },
                    play = { AudioPlayer.play(this@AlarmActivity, it) },
                )
            }
        }
    }

    private fun addItem(reminderId: Long, title: String, done: (Boolean) -> Unit) {
        lifecycleScope.launch {
            val result = graph.withEngine { it.addItems(reminderId, listOf(title)) }
            if (result is SaveResult.Invalid) {
                Toast.makeText(this@AlarmActivity, "Nicht möglich: ${result.problems.joinToString("; ")}", Toast.LENGTH_LONG).show()
            }
            done(result is SaveResult.Saved)
            version++
        }
    }

    private suspend fun load(id: Long): AlarmView? = graph.withEngine { it.alarmView(id, early) }

    /** Saves the answer as a blocker; [plan] makes it a task for the suggested time. Stays on the alarm. */
    private fun answerAsk(id: Long, text: String?, plan: Boolean) {
        lifecycleScope.launch {
            // Blocker and task in one command (E19).
            graph.withEngine { it.answerAsk(id, text, planTask = plan) }
            Diag.log("alarm screen occ=$id asked → ${if (text.isNullOrBlank()) "skipped" else if (plan) "blocker + task" else "blocker"}")
            version++
        }
    }

    private fun startProof(id: Long) {
        proofRunning = true
        lifecycleScope.launch {
            val result = graph.withEngine { it.startProof(id) }
            val o = (result as? TransitionResult.Ok)?.occurrence ?: return@launch
            val r = graph.repository.reminder(o.reminderId) ?: return@launch
            // The engine ended the ringing; one silent notification leads back (E17).
            Notifications.showProofRunning(this@AlarmActivity, AlarmInfo(o.id, r.title, r.why ?: r.goal, quickDone = false), o.pausedUntil!!)
        }
    }

    private fun abortProof(id: Long) {
        proofRunning = false
        // The application scope survives the activity going to the background.
        graph.scope.launch { graph.withEngine { it.abortProof(id) } }
    }

    /** [stay]: a checklist item; the screen stays for the next one unless that was the last. */
    private fun act(id: Long, action: Action, stay: Boolean = false) {
        proofRunning = false
        ending = action is Action.Complete || action is Action.Abort || action is Action.CheckItem
        lifecycleScope.launch {
            val (result, notes) = graph.withEngine { e ->
                val result = e.act(id, action)
                result to (ending && result is TransitionResult.Ok && !result.occurrence.isOpen && e.toNote(id).isNotEmpty())
            }
            Diag.log("alarm screen occ=$id ${action::class.simpleName} → ${if (result is TransitionResult.Ok) "${result.occurrence.state} ${result.occurrence.resolution ?: ""}" else result}")
            if (result !is TransitionResult.Ok) {
                ending = false
                Toast.makeText(this@AlarmActivity, "Nicht möglich: ${(result as TransitionResult.Rejected).reason}", Toast.LENGTH_LONG).show()
                // Closed elsewhere meanwhile: the screen did not close by itself while the answer was on its way.
                if (graph.repository.occurrence(id)?.isOpen != true) finish()
                return@launch
            }
            if (stay && result.occurrence.state != OccurrenceState.DONE) {
                ending = false
                // The last point of a stock without a session closes the occurrence (7.13 C10a); the
                // collector may have seen that while the answer was on its way and did not close then.
                if (graph.repository.occurrence(id)?.isOpen != true) {
                    finish()
                    return@launch
                }
                early = false
                version++
                return@launch
            }
            AudioPlayer.stop()
            // A misclick happens: "Rückgängig" for a minute (Anf. 7.31).
            Undo.offer(applicationContext, result.occurrence)
            // Another alarm may have taken the screen meanwhile.
            if (notes && occurrenceId == id) notesFor = id else finish()
            ending = false
        }
    }
}
