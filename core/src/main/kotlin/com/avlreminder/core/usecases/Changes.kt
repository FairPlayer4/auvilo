package com.avlreminder.core.usecases

import com.avlreminder.core.model.Blocker
import com.avlreminder.core.model.BlockerOrigin
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Event
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.PlaceWifi
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Proof
import com.avlreminder.core.model.ProofType
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.Termin
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Blockers
import com.avlreminder.core.rules.Checklists
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayGoalHint
import com.avlreminder.core.rules.DayGoals
import com.avlreminder.core.rules.Deadlines
import com.avlreminder.core.rules.Escalation
import com.avlreminder.core.rules.Evidence
import com.avlreminder.core.rules.Lifecycle
import com.avlreminder.core.rules.Prep
import com.avlreminder.core.rules.PreNotices
import com.avlreminder.core.rules.Presets
import com.avlreminder.core.rules.ProofCheck
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SkipReasons
import com.avlreminder.core.rules.SnoozeHint
import com.avlreminder.core.rules.SnoozeHintChoice
import com.avlreminder.core.rules.Snoozing
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.TerminNames
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.rules.Validation
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime

/** What the user changes: reminders, places, actions on an occurrence, blockers and hints. */
internal class Changes(private val c: EngineContext, private val views: AlarmViews, private val scheduler: Scheduler) {
    private val repo get() = c.repo
    private val zone get() = c.zone
    private fun now() = c.now()
    private val stock = StockWork(c)

    // --- Reminders -------------------------------------------------------------------------

    /**
     * [shared]: the change comes from the other person (design.md 18). A paused reminder then stays
     * paused, what only the form demands is not checked, and the caller plans the alarm: first the
     * completions count. [round]: which round of a one-off or a deadline it is there.
     */
    suspend fun save(edited: Reminder, prep: List<PrepAnswer>, shared: Boolean = false, round: Termin.Round? = null): SaveResult {
        val problems = Validation.problems(edited).toMutableList()
        val schedule = edited.schedule
        // A one-off moved to another time is meant to happen again, also when it was paused.
        val stored = if (edited.id == 0L) null else repo.reminder(edited.id)
        // KRITISCH: a running session keeps its settings and its time; only the texts may change (7.11 D7).
        if (stored != null && running(stored.id) && !onlyTexts(stored, edited)) return SaveResult.Invalid(listOf(RUNNING))
        val before = if (stored == null) null else round(stored.id)
        val moved = (schedule is Schedule.Once || schedule is Schedule.Deadline) && stored != null &&
            (stored.schedule != schedule || (round != null && round != before))
        // The form does not know the archive; moving a one-off brings it back. Nor the quiet time of
        // the card (NT2): it stays unless the answer to the card sets it (Review-Lauf 5).
        val quiet = edited.hintQuietUntil ?: stored?.hintQuietUntil
        // Nor since when the list is a stock: points done in the rounds before are open again (7.13 C10a).
        val since = if (!edited.isStock) null else stored?.takeIf { it.isStock }?.stockSince ?: now()
        val known = edited.copy(hintQuietUntil = quiet, stockSince = since)
        val reminder = if (moved && !shared) known.copy(active = true, archivedAt = null) else known.copy(archivedAt = stored?.archivedAt)
        if (reminder.isStock) {
            Stock.tooManyOpen(reminder, Stock.done(reminder, repo.itemsDoneOfReminder(reminder.id)).map { it.itemId }.toSet())?.let { problems += it }
        }
        if (schedule is Schedule.Once) {
            val past = when {
                reminder.id == 0L -> schedule.at.atZone(zone).toInstant() <= now()
                // Today still counts and rings right away, e.g. to do it again today.
                moved -> schedule.at.toLocalDate() < now().atZone(zone).toLocalDate()
                else -> false
            }
            if (past && !shared) problems += "Zeitpunkt liegt in der Vergangenheit"
        }
        if (!shared && schedule is Schedule.Deadline && (stored == null || moved) && !Deadlines.hasWindowBefore(schedule, now(), zone)) {
            problems += "Kein Ausführungsfenster vor der Frist"
        }
        val current = if (reminder.id == 0L) emptyMap() else views.prep(reminder.id)
        val changed = prep.filter { new ->
            val old = current[new.question]
            old == null || old.unknown != new.unknown || old.text?.trim() != new.text?.trim()
        }
        if (!shared && Prep.missing(reminder, current + changed.associateBy { it.question }).isNotEmpty()) {
            problems += "Startklar-Fragen beantworten"
        }
        reminder.arrival?.let { a ->
            if (repo.places().none { it.id == a.placeId }) problems += "Ort zuerst in den Einstellungen festlegen"
        }
        if (problems.isNotEmpty()) return SaveResult.Invalid(problems)
        val id = repo.saveReminder(reminder)
        val saved = reminder.copy(id = id)
        changed.forEach { repo.addPrepAnswer(it.copy(id = 0, reminderId = id, text = it.text?.trim(), at = now())) }
        changed.firstOrNull { it.question == Prep.READY }?.let { readyChanged(id, it) }
        // KRITISCH: moved by the other person while it was still open there, and done here already:
        // it is the same round, so it is done for both. Only this phone would ring again.
        val done = shared && round != null && repo.openOccurrence(id) == null &&
            repo.lastResolved(id)?.let { it.state == OccurrenceState.DONE && it.termin == round } == true
        if (moved && !done) {
            // Still open it keeps its round, also when it is moved; set anew after its end it is the next one.
            val name = round ?: repo.openOccurrence(id)?.termin as? Termin.Round
                ?: TerminNames.newRound(repo.recentResolved(id, Shared.KEEP_COUNT).map { it.termin })
            // A moved deadline starts anew in its windows, also when it was overdue or done.
            if (schedule is Schedule.Deadline) {
                repo.openOccurrence(id)?.let { scheduler.close(saved, it, Action.Skip(SkipReasons.SCHEDULE_CHANGED)) }
                val due = Deadlines.firstDue(schedule, now(), zone)
                val created = repo.saveOccurrence(Occurrence(reminderId = id, dueAt = due, termin = name))
                repo.addEvent(Event(occurrenceId = created, at = now(), type = EventType.CREATED))
            }
            // KRITISCH: a moved one-off is due again here, explicitly. ScheduleRules only plans its
            // first occurrence, so a time zone change does not count as a move (stand.md, Zeitzone).
            if (schedule is Schedule.Once) moveOnce(saved, schedule, name)
        }
        if (stored != null && stored.schedule != schedule) goalChanged(stored, saved)
        val open = repo.openOccurrence(id)
        // Unchanged, a day goal has nothing to move: its open one may be shifted for free (7.37 F2).
        val sameGoal = schedule is Schedule.DayGoal && stored?.schedule == schedule
        // A changed schedule moves an occurrence that never rang. One that rang and was snoozed or
        // postponed keeps its day: editing must not make today's occurrence vanish (Review B1).
        // One-offs and deadlines are handled above: unchanged, their occurrence stays as it is.
        if (open != null && open.state == OccurrenceState.PLANNED && !open.hasFired && open.postponeCount == 0 && schedule != Schedule.OnArrival && schedule !is Schedule.Deadline && schedule !is Schedule.Once && !sameGoal) {
            val due = scheduler.nextDue(saved, repo.lastResolved(id))
            if (due == null) {
                scheduler.close(saved, open, Action.Skip(SkipReasons.SCHEDULE_CHANGED))
            } else {
                // Also at the same time: another schedule may name it differently.
                val moved = if (due == open.dueAt) open else open.copy(dueAt = due, currentAt = due, arrivedAt = null)
                val named = moved.copy(termin = scheduler.name(saved, due), dayTarget = (schedule as? Schedule.DayGoal)?.target)
                if (named != open) repo.saveOccurrence(named)
            }
        }
        // A changed arrival rule (place, buffer, lead, rule gone) decides the arrival anew: the
        // occurrence goes back to its time; a mere text change keeps it (Review-Lauf 5, Frage 5).
        // Snoozed or postponed its own time is gone: it waits for the arrival under the new rule,
        // as when it was not there at its new time (Review-Lauf 6, Frage 1; 7.29 OZ5).
        if (stored != null && stored.arrival != saved.arrival) {
            repo.openOccurrence(id)?.takeIf { it.state == OccurrenceState.PLANNED && it.arrivedAt != null }?.let {
                repo.saveOccurrence(
                    if (!it.rangOrMoved) it.copy(currentAt = it.dueAt, arrivedAt = null)
                    else it.copy(arrivedAt = null, awaitsArrival = saved.arrival?.whenAway == WhenAway.DROP),
                )
            }
        }
        if (shared) return SaveResult.Saved(id)
        val ring = scheduler.syncReminder(saved) ?: scheduler.arriveIfThere(saved)
        scheduler.watchPlaces()
        return SaveResult.Saved(id, ring)
    }

    /**
     * A day goal has other times, another number, begins or ends. KRITISCH: also an occurrence that
     * rang or was shifted ends and is planned anew, as its times come from the goal. What was done
     * today counts for the new goal; the days before keep theirs (7.37 F1).
     */
    private suspend fun goalChanged(stored: Reminder, saved: Reminder) {
        val goal = saved.schedule as? Schedule.DayGoal
        if (goal == null && stored.schedule !is Schedule.DayGoal) return
        repo.openOccurrence(saved.id)?.takeIf { it.state != OccurrenceState.PLANNED || it.rangOrMoved }?.let {
            scheduler.close(stored, it, Action.Skip(SkipReasons.SCHEDULE_CHANGED))
        }
        if (goal == null) return
        val today = now().atZone(zone).toLocalDate()
        repo.recentResolved(saved.id, DayGoals.DAY_HISTORY)
            .filter { it.countedAt!!.atZone(zone).toLocalDate() == today && (it.isOwnDone || it.dayTarget != null) }
            .forEach { repo.saveOccurrence(it.copy(dayTarget = goal.target)) }
    }

    /**
     * The one-off [reminder] was moved to [schedule]: its occurrence is at the new time. One that
     * never rang just moves; one that rang ends as skipped (schedule changed), and a new one comes,
     * also after it was done, skipped or missed. [name]: its round.
     */
    private suspend fun moveOnce(reminder: Reminder, schedule: Schedule.Once, name: Termin.Round) {
        val due = schedule.at.atZone(zone).toInstant()
        val open = repo.openOccurrence(reminder.id)
        if (open != null && open.state == OccurrenceState.PLANNED && !open.hasFired && open.postponeCount == 0) {
            repo.saveOccurrence(open.copy(dueAt = due, currentAt = due, arrivedAt = null, termin = name))
            return
        }
        open?.let { scheduler.close(reminder, it, Action.Skip(SkipReasons.SCHEDULE_CHANGED)) }
        val created = repo.saveOccurrence(Occurrence(reminderId = reminder.id, dueAt = due, termin = name))
        repo.addEvent(Event(occurrenceId = created, at = now(), type = EventType.CREATED))
    }

    /** The round of a one-off or a deadline: that of the open occurrence, otherwise of the last one. */
    private suspend fun round(reminderId: Long): Termin.Round? =
        (repo.openOccurrence(reminderId) ?: repo.lastResolved(reminderId))?.termin as? Termin.Round

    /** A session of the reminder is running (7.11 D7). */
    private suspend fun running(reminderId: Long): Boolean = repo.openOccurrence(reminderId)?.isRunning == true

    /**
     * Only title, why, goal or minimum differ – what the app may change during a session. In a stock
     * also the points, as long as none goes: new ones come at any time (7.13 C10a).
     */
    private fun onlyTexts(stored: Reminder, edited: Reminder): Boolean {
        val kept = edited.checklist.map { it.id }.filter { it != 0L }.toSet() == stored.checklist.map { it.id }.toSet()
        return edited.copy(
            title = stored.title, why = stored.why, goal = stored.goal, minimum = stored.minimum,
            archivedAt = stored.archivedAt, hintQuietUntil = stored.hintQuietUntil, stockSince = stored.stockSince,
            checklist = if (stored.isStock && kept) stored.checklist else edited.checklist,
        ) == stored
    }

    // --- A checklist as a stock (7.13 C10) ---------------------------------------------------

    /** New points at the end of the list; a resting reminder is planned again from now (C10a). */
    suspend fun addItems(reminderId: Long, titles: List<String>): SaveResult {
        val reminder = repo.reminder(reminderId) ?: return SaveResult.Invalid(listOf("Reminder nicht gefunden"))
        val new = titles.map { it.trim() }.filter { it.isNotEmpty() }.map { ChecklistItem(title = it) }
        if (new.isEmpty()) return SaveResult.Invalid(listOf("Punkt ohne Text"))
        return save(reminder.copy(checklist = reminder.checklist + new), emptyList())
    }

    /** A point ticked by mistake is open again; a stock would never offer it any more. False: it was not done. */
    suspend fun reopenItem(reminderId: Long, itemId: Long): Boolean {
        val reminder = repo.reminder(reminderId)?.takeIf { it.isStock } ?: return false
        val rows = Stock.done(reminder, repo.itemsDoneOfReminder(reminderId)).filter { it.itemId == itemId }
        rows.forEach { repo.deleteItemDone(it.occurrenceId, itemId) }
        if (rows.isNotEmpty()) scheduler.syncReminder(reminder)
        return rows.isNotEmpty()
    }

    /**
     * A point ticked by one tap on "Heute" is open again (C11, [Checklists.canUntick]). Not the last
     * one: it completed the occurrence, which is taken back as a whole ([reopen]).
     */
    suspend fun untickItem(occurrenceId: Long, itemId: Long): Boolean {
        val occurrence = repo.occurrence(occurrenceId) ?: return false
        val reminder = repo.reminder(occurrence.reminderId) ?: return false
        val rows = repo.itemsDone(occurrenceId)
        val row = rows.firstOrNull { it.itemId == itemId } ?: return false
        if (!Checklists.canUntick(reminder, occurrence, row)) return false
        repo.deleteItemDone(occurrenceId, itemId)
        // "After done" counts from the first point (C5b): now from the first one left.
        repo.saveOccurrence(occurrence.copy(firstProgressAt = rows.filter { it.itemId != itemId }.minOfOrNull { it.doneAt }))
        scheduler.syncReminder(reminder)
        return true
    }

    /** "Nein danke" to "Punkt teilen?" (C10h): never asked again for this point. */
    suspend fun keepWhole(reminderId: Long, itemId: Long) {
        val reminder = repo.reminder(reminderId) ?: return
        repo.saveReminder(reminder.copy(checklist = reminder.checklist.map { if (it.id == itemId) it.copy(keepWhole = true) else it }))
    }

    suspend fun delete(reminderId: Long) {
        val reminder = repo.reminder(reminderId)
        repo.reminders().filter { it.prepFor == reminderId }.forEach { delete(it.id) }
        reminder?.prepFor?.let { main ->
            repo.blockers(main).filter { it.taskReminderId == reminderId }.forEach { repo.saveBlocker(it.copy(taskReminderId = null)) }
        }
        repo.openOccurrence(reminderId)?.let {
            scheduler.cancel(it)
            c.end(it.id)
        }
        repo.deleteReminder(reminderId)
        scheduler.watchPlaces()
    }

    /** False if it was not changed: unknown, or a session is running (7.11 D7). */
    suspend fun setActive(reminderId: Long, active: Boolean): Boolean {
        val reminder = repo.reminder(reminderId) ?: return false
        if (running(reminderId)) return false
        repo.saveReminder(reminder.copy(active = active, archivedAt = if (active) null else reminder.archivedAt))
        val open = repo.openOccurrence(reminderId)
        if (!active) {
            open?.let {
                scheduler.cancel(it)
                c.end(it.id)
            }
            scheduler.watchPlaces()
            return true
        }
        // Resuming must not report the paused time as missed: plan the open occurrence anew.
        if (open != null && open.currentAt < now()) {
            val due = scheduler.nextDue(reminder, repo.lastResolved(reminderId))
            if (due == null || due <= now()) scheduler.close(reminder, open, Action.Skip(SkipReasons.PAUSED))
            else repo.saveOccurrence(
                open.copy(
                    state = OccurrenceState.PLANNED, dueAt = due, currentAt = due, pausedUntil = null, firedAt = null, awaitsArrival = false, arrivedAt = null,
                    termin = scheduler.name(reminder, due, open.termin),
                ),
            )
        }
        scheduler.syncReminder(reminder.copy(active = true))
        scheduler.watchPlaces()
        return true
    }

    /** False if it was not changed: unknown, or a session is running (7.11 D7). */
    suspend fun setArchived(reminderId: Long, archived: Boolean): Boolean {
        if (archived && !setActive(reminderId, false)) return false
        val reminder = repo.reminder(reminderId) ?: return false
        repo.saveReminder(reminder.copy(archivedAt = if (archived) now() else null))
        return true
    }

    suspend fun savePlace(place: Place): Long {
        val id = repo.savePlace(place)
        scheduler.watchPlaces()
        return id
    }

    /**
     * "Hier festlegen" (Anf. 7.29 OZ3, OZ6, Review-Lauf 5 E19): [placeId] (null or unknown = a new
     * place) takes the position and the WLAN found here; what was not found stays as it was. A new
     * place needs a position; with neither nothing changes. Returns the place's id, null if not saved.
     */
    suspend fun setPlaceHere(placeId: Long?, name: String, lat: Double?, lon: Double?, wifis: List<PlaceWifi>?): Long? {
        val position = if (lat != null && lon != null) lat to lon else null
        if (position == null && wifis == null) return null
        val old = placeId?.let { id -> repo.places().firstOrNull { it.id == id } }
        val base = old ?: position?.let { Place(name = "Ort", lat = it.first, lon = it.second) } ?: return null
        return savePlace(
            base.copy(
                name = name.trim().ifEmpty { base.name },
                lat = position?.first ?: base.lat, lon = position?.second ?: base.lon,
                wifis = wifis ?: base.wifis,
            ),
        )
    }

    // --- Occurrences -----------------------------------------------------------------------

    /**
     * After it the occurrence rings no more (E17), except after leaving the proof screen: then the
     * escalation goes on after a grace. An action on one that is closed or gone ends what is left
     * of it (an old notification); a rejected action on an open one leaves it ringing.
     */
    suspend fun act(occurrenceId: Long, asked: Action): TransitionResult {
        val occurrence = repo.occurrence(occurrenceId) ?: return gone(occurrenceId, "unknown occurrence")
        val reminder = repo.reminder(occurrence.reminderId) ?: return gone(occurrenceId, "unknown reminder")
        // Without a choice the session of a stock takes what was chosen before, or the suggested point (7.13 C10b).
        val action = if (asked is Action.Start && reminder.isStock) Action.Start(toStart(reminder, occurrence, asked.items)) else asked
        // Only for an open one: a closed one of yesterday goes on to be ended below (Review-Lauf 6).
        if (action is Action.Snooze && occurrence.isOpen && now().plus(action.duration) >= views.missedAt(reminder, occurrence)) {
            return TransitionResult.Rejected("snooze would pass the end of the day")
        }
        if (action is Action.StartLater && occurrence.isOpen && action.at >= views.missedAt(reminder, occurrence)) {
            return TransitionResult.Rejected("the start would pass the end of the day")
        }
        val limits = views.limits(reminder, occurrence)
        val result = Lifecycle.transition(reminder, occurrence, action, now(), limits)
        if (result !is TransitionResult.Ok) return result.also { if (!occurrence.isOpen) c.end(occurrenceId) }
        repo.saveOccurrence(result.occurrence)
        repo.addEvent(result.event)
        when (action) {
            is Action.Complete -> {
                saveEvidence(occurrence, action.evidence)
                // "Alles erledigt" on a checklist: the open items are done now, with the block's proof.
                // The minimum closes the block without doing them.
                val withProof = result.occurrence.resolution != Resolution.NO_PROOF
                // Nor does the end of a session do the points of a stock.
                if (!action.minimumOnly && !reminder.isStock) reminder.checklist.filter { it.id !in limits.itemsDone }.forEach {
                    repo.addItemDone(ItemDone(occurrenceId = occurrence.id, itemId = it.id, doneAt = now(), withProof = withProof))
                }
            }
            is Action.CheckItem -> {
                saveEvidence(occurrence, action.evidence, action.itemId)
                val withProof = limits.proofCarried || ProofCheck.problems(reminder.proof, action.evidence, limits.lastProofText).isEmpty()
                repo.addItemDone(ItemDone(occurrenceId = occurrence.id, itemId = action.itemId, doneAt = now(), withProof = withProof))
            }
            else -> {}
        }
        stock.changed(reminder, occurrence, result.occurrence, action)
        // Doing a preparation task solves its blocker (S5).
        if (result.occurrence.state == OccurrenceState.DONE) taskDone(reminder)
        scheduler.cancel(occurrence)
        if (action !is Action.AbortProof) c.end(occurrence.id)
        scheduler.syncReminder(reminder)
        return result
    }

    private suspend fun toStart(reminder: Reminder, occurrence: Occurrence, chosen: List<Long>): List<Long> {
        val view = stock.view(reminder)
        val done = view.items.filter { it.done }.map { it.id }.toSet()
        return Stock.pick(reminder, chosen, done).ifEmpty { Stock.pick(reminder, occurrence.picked, done) }.ifEmpty { listOfNotNull(view.suggested?.id) }
    }

    /** Doing the preparation task [reminder] solves its blocker (S5). */
    suspend fun taskDone(reminder: Reminder, at: Instant = now()) {
        val main = reminder.prepFor ?: return
        repo.blockers(main).filter { it.isOpen && it.taskReminderId == reminder.id }.forEach { repo.saveBlocker(it.copy(solvedAt = at)) }
    }

    private fun gone(occurrenceId: Long, reason: String): TransitionResult {
        c.end(occurrenceId)
        return TransitionResult.Rejected(reason)
    }

    /**
     * "Zurücknehmen" after a misclick (Anf. 7.31): the last done or skipped occurrence of the
     * reminder is open again and rings in [REOPEN_DELAY], without counting as a postponement.
     * The next occurrence, planned but not yet rung, goes; it comes again once this one is
     * resolved. What the completion itself did goes back: the checklist items it ticked and a
     * blocker its preparation task solved. Proofs stay (see [Limits.proofCarried]). An aborted
     * session runs again with its old start instead. [byOther]: the other person of a shared reminder
     * takes back what they did.
     */
    suspend fun reopen(occurrenceId: Long, byOther: Boolean = false): TransitionResult {
        val occurrence = repo.occurrence(occurrenceId) ?: return TransitionResult.Rejected("unknown occurrence")
        val reminder = repo.reminder(occurrence.reminderId) ?: return TransitionResult.Rejected("unknown reminder")
        val resolvedAt = occurrence.resolvedAt ?: return TransitionResult.Rejected("occurrence is open")
        if (!reminder.active) return TransitionResult.Rejected("reminder is paused")
        if (repo.lastResolved(reminder.id)?.id != occurrence.id) return TransitionResult.Rejected("only the last one can be taken back")
        val next = repo.openOccurrence(reminder.id)
        if (next != null && (next.state != OccurrenceState.PLANNED || next.hasFired || next.postponeCount > 0)) {
            return TransitionResult.Rejected("the next one has started already")
        }
        // Done or skipped in advance: back to its planned time, not sooner (Anf. 7.32 VB7).
        val soonest = maxOf(now().plus(REOPEN_DELAY), if (occurrence.hasFired) Instant.MIN else occurrence.currentAt)
        // A day goal goes on in its next window, until the last one is over (7.37).
        val goalDay = views.dayPlan(reminder, occurrence)
        val at = if (goalDay == null) soonest else goalDay.allowedFrom(soonest) ?: return TransitionResult.Rejected(TOO_LATE)
        val result = Lifecycle.transition(reminder, occurrence, Action.Reopen(at, byOther), now())
        if (result !is TransitionResult.Ok) return result
        // Past the end of its day (several a day: the next time) it would only be missed (VS1).
        // Measured on the occurrence as it was: its day, not the day the new time falls on.
        // A session runs past the end of the day (7.11 D7); its maximum decides.
        if (!result.occurrence.isRunning && goalDay == null && at >= views.missedAt(reminder, occurrence)) return TransitionResult.Rejected(TOO_LATE)
        next?.let {
            scheduler.cancel(it)
            repo.deleteOccurrence(it.id)
        }
        repo.saveOccurrence(result.occurrence)
        repo.addEvent(result.event)
        if (result.occurrence.isRunning) stock.resume(occurrence)
        // KRITISCH: only the own points; what the other person ticked only they take back.
        if (!byOther) repo.deleteItemsDone(occurrence.id, resolvedAt)
        reminder.prepFor?.let { main ->
            repo.blockers(main).filter { it.taskReminderId == reminder.id && it.solvedAt == resolvedAt }
                .forEach { repo.saveBlocker(it.copy(solvedAt = null)) }
        }
        scheduler.syncReminder(reminder)
        return result
    }

    suspend fun startProof(occurrenceId: Long): TransitionResult {
        val occurrence = repo.occurrence(occurrenceId) ?: return TransitionResult.Rejected("unknown occurrence")
        val reminder = repo.reminder(occurrence.reminderId) ?: return TransitionResult.Rejected("unknown reminder")
        val window = now().plus(Duration.ofMinutes(reminder.proof.windowMinutes.toLong()))
        // A session has no end of the day (7.11 D7).
        val until = if (occurrence.isRunning) window else minOf(window, views.missedAt(reminder, occurrence))
        return act(occurrenceId, Action.StartProof(until))
    }

    suspend fun abortProof(occurrenceId: Long): TransitionResult =
        act(occurrenceId, Action.AbortProof(now().plus(Escalation.PROOF_GRACE)))

    private suspend fun saveEvidence(occurrence: Occurrence, e: Evidence, itemId: Long? = null) {
        val at = now()
        fun proof(type: ProofType, path: String?, text: String? = null) =
            Proof(occurrenceId = occurrence.id, type = type, filePath = path, takenAt = at, text = text, itemId = itemId)
        e.photoPath?.let { repo.addProof(proof(ProofType.PHOTO, it)) }
        e.text?.trim()?.takeIf { it.isNotEmpty() }?.let { repo.addProof(proof(ProofType.TEXT, null, it)) }
        e.audioPath?.let { repo.addProof(proof(ProofType.AUDIO, it)) }
    }

    // --- Blockers, preparation tasks and the notice before (S5–S8, T6) ------------------------

    suspend fun addBlocker(reminderId: Long, text: String, origin: BlockerOrigin): Long {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "blocker without text" }
        repo.blockers(reminderId).firstOrNull { it.isOpen && it.text.equals(clean, ignoreCase = true) }?.let { return it.id }
        return repo.saveBlocker(Blocker(reminderId = reminderId, text = clean, createdAt = now(), origin = origin))
    }

    suspend fun solveBlocker(blockerId: Long) {
        val blocker = repo.blocker(blockerId)?.takeIf { it.isOpen } ?: return
        repo.saveBlocker(blocker.copy(solvedAt = now(), taskReminderId = null))
        blocker.taskReminderId?.let { delete(it) }
    }

    suspend fun suggestTaskTime(reminderId: Long): LocalDateTime =
        Blockers.suggestTaskTime(repo.openOccurrence(reminderId)?.currentAt, now(), zone)

    suspend fun planTask(blockerId: Long, at: LocalDateTime): SaveResult {
        val blocker = repo.blocker(blockerId)?.takeIf { it.isOpen } ?: return SaveResult.Invalid(listOf("Blocker nicht gefunden"))
        val task = Presets.apply(
            Reminder(
                title = blocker.text, character = Character.DOCUMENT, schedule = Schedule.Once(at),
                createdAt = now(), prepFor = blocker.reminderId,
            ),
            Strictness.RELAXED,
        )
        val result = save(task, emptyList())
        if (result is SaveResult.Saved) {
            val old = blocker.taskReminderId
            repo.saveBlocker(blocker.copy(taskReminderId = result.id))
            old?.let { delete(it) }
        }
        return result
    }

    suspend fun answerAsk(occurrenceId: Long, text: String?): Long? {
        val occurrence = repo.occurrence(occurrenceId) ?: return null
        repo.addEvent(Event(occurrenceId = occurrenceId, at = now(), type = EventType.BLOCKER_ASKED))
        return text?.takeIf { it.isNotBlank() }?.let { addBlocker(occurrence.reminderId, it, BlockerOrigin.ASKED) }
    }

    suspend fun preNotice(occurrenceId: Long): Digest? {
        val occurrence = repo.occurrence(occurrenceId)?.takeIf { it.state == OccurrenceState.PLANNED } ?: return null
        val reminder = repo.reminder(occurrence.reminderId)?.takeIf { it.active } ?: return null
        val firstStep = views.prep(reminder.id)[Prep.FIRST_STEP]?.takeIf { !it.unknown }?.text
        val (title, lines) = PreNotices.text(reminder, occurrence, firstStep, repo.blockers(reminder.id), now(), zone)
        return Digest(title, lines)
    }

    /** "Startklar" question 3 changed: a missing thing is a blocker, "Ja, sofort" solves them. */
    private suspend fun readyChanged(reminderId: Long, answer: PrepAnswer) {
        val text = Blockers.fromReady(answer)
        if (text != null) {
            addBlocker(reminderId, text, BlockerOrigin.STARTKLAR)
        } else if (answer.text?.trim() == Prep.READY_YES) {
            repo.blockers(reminderId).filter { it.isOpen && it.origin == BlockerOrigin.STARTKLAR }
                .forEach { repo.saveBlocker(it.copy(solvedAt = now())) }
        }
    }

    // --- Snoozing again and again (NT2) -----------------------------------------------------

    suspend fun snoozeHints(): List<SnoozeHint> = repo.reminders().mapNotNull { r ->
        val recent = repo.recentResolved(r.id, Snoozing.IN_A_ROW + Snoozing.IN_A_ROW).map { o ->
            // Postponing counts too, also in advance (Anf. 7.32 VB7).
            o to repo.events(o.id).count { it.type == EventType.SNOOZED || it.type == EventType.POSTPONED }
        }
        Snoozing.hint(r, recent, r.hintQuietUntil, now(), zone)
    }

    suspend fun answerSnoozeHint(reminderId: Long, choice: SnoozeHintChoice): SaveResult {
        val reminder = repo.reminder(reminderId) ?: return SaveResult.Invalid(listOf("Reminder nicht gefunden"))
        val hint = snoozeHints().firstOrNull { it.reminder.id == reminderId }
        val now = now()
        val changed = when (choice) {
            SnoozeHintChoice.TIME -> hint?.time?.let { reminder.copy(schedule = withTime(reminder.schedule, it)) }
            SnoozeHintChoice.RELAX -> hint?.relax?.let { reminder.copy(strictness = it) }
            SnoozeHintChoice.DISMISS -> null
        }
        // The card was gone already: no change, and no silent "Nein danke".
        if (changed == null && choice != SnoozeHintChoice.DISMISS) return SaveResult.Invalid(listOf("Hinweis gilt nicht mehr"))
        val quiet = if (changed == null) now.plus(Duration.ofDays(Snoozing.QUIET_DAYS)) else now
        return save((changed ?: reminder).copy(hintQuietUntil = quiet), emptyList())
    }

    // --- "Passt das Ziel noch?" (7.37 F4) -----------------------------------------------------

    suspend fun dayGoalHints(): List<DayGoalHint> = repo.reminders().filter { it.schedule is Schedule.DayGoal }
        .mapNotNull { DayGoals.hint(it, repo.recentResolved(it.id, DayGoals.HINT_HISTORY), now(), zone) }

    /** Whatever the answer, the card is quiet for [DayGoals.QUIET_DAYS] and the count starts anew. */
    suspend fun answerDayGoal(reminderId: Long, answer: DayGoalAnswer): SaveResult {
        val hint = dayGoalHints().firstOrNull { it.reminder.id == reminderId } ?: return SaveResult.Invalid(listOf("Hinweis gilt nicht mehr"))
        val reminder = hint.reminder
        val changed = when (answer) {
            DayGoalAnswer.LOWER -> hint.lower?.let { reminder.copy(schedule = it) }
            DayGoalAnswer.WARN -> hint.warn?.let { reminder.copy(schedule = it) }
            DayGoalAnswer.STRICTER -> hint.stricter?.let { reminder.copy(strictness = it) }
            DayGoalAnswer.TIMES, DayGoalAnswer.KEEP -> reminder
        } ?: return SaveResult.Invalid(listOf("Hinweis gilt nicht mehr"))
        return save(changed.copy(hintQuietUntil = now().plus(Duration.ofDays(DayGoals.QUIET_DAYS))), emptyList())
    }

    private fun withTime(schedule: Schedule, time: LocalTime): Schedule = when (schedule) {
        is Schedule.Daily -> Schedule.Daily(time)
        is Schedule.Weekdays -> Schedule.Weekdays(time, schedule.days)
        is Schedule.AfterDone -> schedule.copy(time = time)
        else -> schedule
    }

    companion object {
        /** Why a change was refused during a session. */
        const val RUNNING = "läuft gerade – nur Texte änderbar"
        private const val TOO_LATE = "too late for today"
        /** A taken-back occurrence rings again after this, not right away: one is in the app just now. */
        val REOPEN_DELAY: Duration = Duration.ofMinutes(10)
    }
}
