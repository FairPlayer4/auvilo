"""Feste Mutations-Suite (design.md 14, V1.3c14 U7).

Jeder Mutant baut einen plausiblen Fehler in eine Stelle ein, die schon einmal kaputt war oder
die nur über Android-Verdrahtung erreichbar ist, und nennt die Tests, die dann rot werden müssen.
Bleiben sie grün, sichert kein Test die Stelle ab: ein Fund.

Aufruf (Git Bash, aus dem Repo, mit Netz wie der Build):
    python -I -X utf8 tools/mutate.py            # Gegenprobe und alle Mutanten
    python -I -X utf8 tools/mutate.py M3 M7      # nur diese
    python -I -X utf8 tools/mutate.py --list
    python -I -X utf8 tools/mutate.py --check    # nur prüfen, ob alle Mutanten zum Code passen (CI)

Ablauf: zuerst die Gegenprobe (alle betroffenen Tests unverändert grün, mit echter Testzahl),
dann je Mutant: Datei ändern, nur die genannten Tests laufen lassen, Datei aus dem Speicher
zurückschreiben. Dateien mit uncommitteten Änderungen fasst das Skript nicht an.
Vor jedem PR nach `main` laufen lassen; jede Etappe bringt Mutanten für ihre neuen Wege mit.
"""
from __future__ import annotations

import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOGS = ROOT / "build" / "mutate"
APP = "app/src/main/java/com/avlreminder/"
CORE = "core/src/main/kotlin/com/avlreminder/core/"
WEAR = "wear/src/main/java/com/avlreminder/wear/"


@dataclass(frozen=True)
class Mutant:
    id: str
    why: str
    file: str
    old: str
    new: str
    tests: tuple[str, ...]  # "app:<Klasse>", "core:<Klasse>" oder "wear:<Klasse>"


MUTANTS = [
    Mutant("M1", "Abbrechen nach der Dateiwahl löscht die angelegte Datei nicht (Lauf 7, Frage 2)",
           APP + "restore/LocalRestore.kt",
           "return if (file is ChosenFile.Export) discard(file) else Job().apply { complete() }",
           "return Job().apply { complete() }",
           ("app:com.avlreminder.restore.LocalRestoreTest",)),
    Mutant("M2", "Schreibfehler beim Export lässt die halbe Datei liegen",
           APP + "restore/LocalRestore.kt",
           "withContext(NonCancellable + Dispatchers.IO) { runCatching { delete() } }",
           "withContext(NonCancellable + Dispatchers.IO) { }",
           ("app:com.avlreminder.restore.LocalRestoreTest",)),
    Mutant("M3", "Lautstärketasten lösen auch bei weggescrollter Vorschau aus (Lauf 7, Frage 5)",
           APP + "alarm/ProofCamera.kt",
           "layout.boundsInWindow().height * 2 >= height",
           "layout.boundsInWindow().height >= 0",
           ("app:com.avlreminder.alarm.ProofCameraVisibilityTest",)),
    Mutant("M4", "Nach dem Standort fragt die App nicht gleich nach dem im Hintergrund (Lauf 7, Frage 4)",
           APP + "ui/MainActivity.kt",
           "val next = thenBackground && result[",
           "val next = false && result[",
           ("app:com.avlreminder.ui.MainActivityTest",)),
    Mutant("M5", "Doppeltipp auf Knöpfe mit Engine-Aufruf (E31)",
           APP + "ui/Components.kt",
           "        if (state.value) return\n",
           "",
           ("app:com.avlreminder.ui.BusyTest", "app:com.avlreminder.ui.IntroUiTest", "app:com.avlreminder.ui.PlaceSettingUiTest")),
    Mutant("M6", "Nach dem Neustart werden die Alarme nicht neu geplant",
           APP + "system/SystemReceiver.kt",
           "        Intent.ACTION_BOOT_COMPLETED,\n",
           "",
           ("app:com.avlreminder.alarm.ReceiverGlueTest",)),
    Mutant("M7", "Teilschritt aus der Benachrichtigung zählt als ganz erledigt",
           APP + "alarm/AndroidAlarmPort.kt",
           "ACTION_MINIMUM -> Action.Complete(minimumOnly = true)",
           "ACTION_MINIMUM -> Action.Complete(minimumOnly = false)",
           ("app:com.avlreminder.alarm.SessionGlueTest",)),
    Mutant("M8", "Erledigt in der Benachrichtigung auch bei Foto-Nachweis (Review-Lauf 6)",
           APP + "alarm/Notifications.kt",
           "?: Button.Done.takeIf { info.quickDone }",
           "?: Button.Done",
           ("app:com.avlreminder.alarm.AlarmGlueTest", "app:com.avlreminder.alarm.ReceiverGlueTest")),
    Mutant("M9", "Teilschritt der laufenden Sitzung trotz Nachweis (Review-Lauf 6, Antwort 2)",
           APP + "alarm/SessionService.kt",
           "minimum = view.quickMinimum,",
           "minimum = view.minimumAllowed,",
           ("app:com.avlreminder.alarm.SessionGlueTest",)),
    Mutant("M10", "Room zählt fürs Verschiebe-Limit Schlummern statt Verschieben (E32)",
           APP + "data/Dao.kt",
           "\"AND (event.type = 'POSTPONED' OR",
           "\"AND (event.type = 'SNOOZED' OR",
           ("app:com.avlreminder.data.RoomRepositoryCasesTest",)),
    Mutant("M11", "Probealarm eine Minute später als Doku und Text sagen (Lauf 7, Frage 6)",
           CORE + "rules/Presets.kt",
           "const val PROBE_MINUTES = 2L",
           "const val PROBE_MINUTES = 3L",
           ("core:com.avlreminder.core.usecases.TimeRulesFromAppTest",)),
    Mutant("M12", "Notaus „bis morgen früh“ um 06:00 selbst endet erst am Tag danach nicht",
           CORE + "rules/Escalation.kt",
           "if (local.toLocalTime() < MORNING_AT)",
           "if (local.toLocalTime() <= MORNING_AT)",
           ("core:com.avlreminder.core.usecases.TimeRulesFromAppTest",)),
    Mutant("M13", "„Heute Abend“ auch, wenn es gleich so weit ist",
           CORE + "usecases/AlarmView.kt",
           "if (evening > now.plus(Duration.ofMinutes(30)))",
           "if (evening > now)",
           ("core:com.avlreminder.core.usecases.TimeRulesFromAppTest",)),
    Mutant("M14", "Vorab verschieben über die Verpasst-Grenze hinaus",
           CORE + "usecases/AlarmView.kt",
           "if (missedAt == null || at < missedAt)",
           "if (true)",
           ("core:com.avlreminder.core.usecases.TimeRulesFromAppTest",)),
    Mutant("M15", "Standort-Hinweis geändert, Play-Erklärung nicht (U4)",
           APP + "ui/screens/LocationDisclosure.kt",
           "\"Standort und WLAN bleiben auf dem Handy und werden nicht weitergegeben.",
           "\"Standort und WLAN bleiben auf dem Handy.",
           ("app:com.avlreminder.DocQuoteTest",)),
    Mutant("M16", "Konto löschen fragt nach einer verlorenen Antwort nicht nach (Backend-Review Lauf 11)",
           APP + "cloud/CloudServer.kt",
           "ServerKontoLoeschen(verbindung, token, anmeldung)",
           "ServerKontoLoeschen(verbindung, token)",
           ("app:com.avlreminder.cloud.ConnectCloudServerTest",)),
    # V1.4a Watch-App (design.md 17)
    Mutant("M17", "Fertig von der Uhr zählt nur als Teilschritt",
           CORE + "usecases/Watch.kt",
           "DONE -> Action.Complete(minimumOnly = false)",
           "DONE -> Action.Complete(minimumOnly = true)",
           ("core:com.avlreminder.core.usecases.WatchTest", "app:com.avlreminder.watch.WatchGlueTest")),
    Mutant("M18", "Nachfrage auch gespiegelt, wenn die Uhr-App in der Nähe ist (doppelt auf der Uhr)",
           APP + "alarm/Notifications.kt",
           "info.session != null && context.graph.watch.nearby",
           "false",
           ("app:com.avlreminder.watch.WatchGlueTest",)),
    Mutant("M19", "Knopf auf der Uhr ohne Verbindung frei",
           CORE + "usecases/WatchScreen.kt",
           "connected && !waiting",
           "!waiting",
           ("core:com.avlreminder.core.usecases.WatchScreenTest", "wear:com.avlreminder.wear.WatchRouteTest")),
    Mutant("M20", "Noch dran auf der Uhr auch beim letzten Reminder",
           CORE + "usecases/Watch.kt",
           "Sessions.quickAnswers(session.final, session.suggestion",
           "Sessions.quickAnswers(false, session.suggestion",
           ("core:com.avlreminder.core.usecases.WatchTest",)),
    Mutant("M21", "Uhr nur über das Internet erreichbar zählt als in der Nähe (G9b)",
           APP + "watch/WatchSync.kt",
           "nodes.filter { it.isNearby }.map { it.id }",
           "nodes.map { it.id }",
           ("app:com.avlreminder.watch.WatchGlueTest",)),
    Mutant("M22", "Befehl von einer Uhr, die nicht in der Nähe ist, wird ausgeführt",
           APP + "watch/WatchCommandService.kt",
           "if (!watch.isNearby(from)) {",
           "if (false) {",
           ("app:com.avlreminder.watch.WatchGlueTest",)),
    Mutant("M23", "Doppeltipp auf der Uhr schickt den Befehl zweimal",
           WEAR + "WatchRoute.kt",
           "        if (state.value) return\n",
           "",
           ("wear:com.avlreminder.wear.WatchRouteTest", "wear:com.avlreminder.wear.BusyTest")),
    Mutant("M24", "Start von der Kachel nach Neuaufbau ein zweites Mal",
           WEAR + "WatchActivity.kt",
           "if (savedInstanceState == null) start.value = intent.startId()",
           "start.value = intent.startId()",
           ("wear:com.avlreminder.wear.TileAndActivityTest",)),
    Mutant("M25", "Stille Nachfrage vibriert auf der Uhr doch",
           WEAR + "WearNotifications.kt",
           "if (check.audible) CHANNEL_CHECK else CHANNEL_CHECK_QUIET",
           "CHANNEL_CHECK",
           ("wear:com.avlreminder.wear.PhoneListenerTest",)),
    Mutant("M26", "Einkaufsliste: anders geschrieben kommt derselbe Artikel doppelt (7.23 E0c)",
           CORE + "rules/Shopping.kt",
           "fun key(text: String): String = clean(text).lowercase(Locale.GERMAN)",
           "fun key(text: String): String = clean(text)",
           ("core:com.avlreminder.core.rules.ShoppingTest", "app:com.avlreminder.data.ShoppingStoreTest")),
    Mutant("M27", "Einkaufsliste: abhaken schaltet um, ein zweiter Tipp holt den Artikel zurück (E0b)",
           CORE + "rules/Shopping.kt",
           "        done == item.done -> item\n",
           "",
           ("core:com.avlreminder.core.rules.ShoppingTest", "app:com.avlreminder.data.ShoppingStoreTest")),
    Mutant("M28", "Einkaufsliste: ein erledigter Artikel kommt beim Eintippen nicht zurück (E0c)",
           APP + "data/Shopping.kt",
           "is ShoppingAdd.Reopened -> dao.update(ShoppingItemEntity.of(result.item))",
           "is ShoppingAdd.Reopened -> {}",
           ("app:com.avlreminder.data.ShoppingStoreTest", "app:com.avlreminder.ui.ShoppingUiTest")),
    Mutant("M29", "Einkaufsliste: Erledigte entfernen ohne Rückfrage (E0d)",
           APP + "ui/screens/Shopping.kt",
           "TextButton(onClick = { confirmClear = true })",
           "TextButton(onClick = { onDeleteDone() })",
           ("app:com.avlreminder.ui.ShoppingUiTest",)),
    # B3b-2: X-Wing (TinkXwing). Ver- und Entpacken selbst prüft nur der Emulator
    # (TinkXwingGeraetTest, CI-Job „X-Wing“); hier die Prüfungen, die auch auf der JVM greifen.
    Mutant("M30", "X-Wing: Gerät gilt ohne Probelauf als fähig (B3-9)",
           APP + "cloud/TinkXwing.kt",
           "sdk >= MIN_SDK && trial()",
           "sdk >= MIN_SDK",
           ("app:com.avlreminder.cloud.TinkXwingTest$VersionAndTrial",)),
    Mutant("M31", "X-Wing: auch unter Android 17 angeboten (B3-9)",
           APP + "cloud/TinkXwing.kt",
           "sdk >= MIN_SDK && trial()",
           "trial()",
           ("app:com.avlreminder.cloud.TinkXwingTest$VersionAndTrial",)),
    Mutant("M32", "X-Wing: Keyset mit mehreren Schlüsseln angenommen",
           APP + "cloud/TinkXwing.kt",
           "if (handle.size() != 1) throw",
           "if (handle.size() < 1) throw",
           ("app:com.avlreminder.cloud.TinkXwingTest$LoadingRefuses",
            "app:com.avlreminder.cloud.TinkXwingTest$WrappingRefuses")),
    Mutant("M33", "X-Wing: klassischer Schlüssel als X-Wing angenommen",
           APP + "cloud/TinkXwing.kt",
           "if (parameters != PARAMETERS) throw",
           "if (parameters.hasIdRequirement() != PARAMETERS.hasIdRequirement()) throw",
           ("app:com.avlreminder.cloud.TinkXwingTest$LoadingRefuses",
            "app:com.avlreminder.cloud.TinkXwingTest$WrappingRefuses")),
    Mutant("M34", 'Teilen: nicht freigeschaltetes Gerät schreibt ins Geräte-Log (B3d-1, E-B3-2)',
           APP + "cloud/CloudIdentity.kt",
           'if (!store.unlocked()) return null',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M35", 'Teilen: Schlüssel ohne hochgeladenes Backup werden veröffentlicht (B3d-1)',
           APP + "cloud/CloudIdentity.kt",
           'if (local.offenesBackup != null) return null',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M36", 'Teilen: Abweichung Server-Liste/Geräte-Log wird nicht gemerkt (E-B3-2)',
           APP + "cloud/CloudIdentity.kt",
           'store.setIdentityChecked(clock(), mismatch)',
           'store.setIdentityChecked(clock(), 0)',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M37", 'Teilen: Identität bei jedem stündlichen Lauf statt täglich',
           APP + "cloud/CloudIdentity.kt",
           'if (checked != null && Duration.between(checked, clock()) < DAILY) return',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M38", 'Teilen: Identität auch ohne erstes Backup von Hand (A-9)',
           APP + "cloud/CloudIdentity.kt",
           'if (store.lastBackup(known.kontoId) == null) return',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M39", 'Teilen: Einrichten trägt das Gerät nicht ins Geräte-Log ein (E-B3-1)',
           APP + "cloud/CloudBackup.kt",
           'identity.afterSetUp(server, session)',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M40", 'Abmelden sperrt das Gerät nicht im Geräte-Log (E-B3-2)',
           APP + "cloud/CloudBackup.kt",
           'inLog = lockInLog(server, it)',
           '',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M41", 'Abmelden scheitert, wenn das Geräte-Log nicht erreichbar ist',
           APP + "cloud/CloudBackup.kt",
           'log("cloud: sign-out, not locked in the device log (${CloudErrors.logDetail(e)})")\n        false',
           'throw e',
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M42", 'Kontakte: neuer Schlüssel löscht den Namen (E-B3-3)',
           APP + "cloud/ContactStore.kt",
           '-> dao.setKeys(k.kontoId, k.fingerabdruck, k.buendel)',
           '-> { dao.delete(k.kontoId); dao.insert(ContactEntity(account = k.kontoId, fingerprint = k.fingerabdruck, bundle = k.buendel, name = "", addedAt = now())) }',
           ("app:com.avlreminder.cloud.SharingStoresTest",)),
    Mutant("M43", 'Kontakte: ungültiges Bündel gilt als klassischer Kontakt',
           APP + "cloud/ContactStore.kt",
           'bundle(e)?.kannXwing)',
           'bundle(e)?.kannXwing ?: false)',
           ("app:com.avlreminder.cloud.SharingStoresTest",)),
    Mutant("M44", 'Geräte-Log-Stand eines anderen Kontos wird übernommen',
           APP + "cloud/LogstandFile.kt",
           'if (o.getString("account") != account) return null',
           '',
           ("app:com.avlreminder.cloud.SharingStoresTest",)),
    Mutant("M45", 'Teilen: Code-Feld auch im Release-Build (E-B3d-4)',
           APP + "ui/screens/Sharing.kt",
           'if (pasteCode) {',
           'if (true) {',
           ("app:com.avlreminder.ui.SharingUiTest",)),
    Mutant("M46", 'Teilen: Kontakt ohne Namen speicherbar',
           APP + "ui/screens/Sharing.kt",
           'enabled = name.isNotBlank()',
           'enabled = true',
           ("app:com.avlreminder.ui.SharingUiTest",)),
    Mutant("M47", 'Teilen: Kontakt ohne Rückfrage entfernt',
           APP + "ui/screens/Sharing.kt",
           'TextButton(onClick = { removing = contact }',
           'TextButton(onClick = { actions.deleteContact(contact.account) }',
           ("app:com.avlreminder.ui.SharingUiTest",)),
    Mutant("M48", 'Teilen: jeder QR-Code gilt als Kontaktcode',
           APP + "ui/QrCodes.kt",
           'text.trim().startsWith(CONTACT_PREFIX)',
           'text.isNotEmpty()',
           ("app:com.avlreminder.ui.QrCodesTest",)),
    Mutant("M49", 'Cloud: Hinweis auf Geräte-Log-Abweichung fehlt (E-B3-2)',
           APP + "ui/screens/CloudBackupSetting.kt",
           'if (phase.logMismatch > 0) {',
           'if (phase.logMismatch > 99) {',
           ("app:com.avlreminder.ui.SharingUiTest",)),
    Mutant("M50", "Teilen: Reminder mit Ort lässt sich teilen (E-B3d-1)",
           CORE + "rules/Shared.kt",
           "reminder.arrival != null || reminder.schedule == Schedule.OnArrival ->",
           "reminder.schedule == Schedule.OnArrival ->",
           ("core:com.avlreminder.core.rules.SharedTest", "app:com.avlreminder.cloud.CloudSharesTest")),
    Mutant("M51", "Teilen: Speichern im Formular überschreibt den Titel der anderen Person",
           CORE + "rules/Shared.kt",
           "if (edited.title == shown.title) now.title else edited.title",
           "edited.title",
           ("core:com.avlreminder.core.rules.SharedTest",)),
    Mutant("M52", "Teilen: „erledigt von der anderen Person“ zählt als eigenes",
           CORE + "model/Model.kt",
           "state == OccurrenceState.DONE && resolution != Resolution.BY_OTHER",
           "state == OccurrenceState.DONE",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M53", "Teilen: Eine dritte Person im Log fällt nicht auf (Backend E-B3e-6)",
           APP + "cloud/CloudShares.kt",
           "val partner = setOf(row.partner)",
           "val partner: Set<String>? = null",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M54", "Teilen: Ein gestörtes Log wird übernommen (B3-5)",
           APP + "cloud/CloudShares.kt",
           "f.stoerung?.let { throw LogGestoert(it) }",
           "f.stoerung?.let { log(\"cloud: share disturbed\") }",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M55", "Teilen: Nach einer Sitzung wird der Rest nicht nachgeholt",
           APP + "cloud/CloudShares.kt",
           "incomplete = outcome != SharedOutcome.APPLIED",
           "incomplete = false",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M56", "Teilen: Nicht freigeschaltet oder ausgeschaltet geht trotzdem etwas ans Netz",
           APP + "cloud/CloudShares.kt",
           "if (!store.enabled() || !store.unlocked() || store.lesen() == null) return NOT_READY",
           "if (store.lesen() == null) return NOT_READY",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M57", "Teilen: Abmelden wartet nicht auf einen laufenden Abgleich",
           APP + "cloud/CloudBackup.kt",
           "line.withLock { run(step, block) }",
           "run(step, block)",
           ("app:com.avlreminder.cloud.CloudBackupTest",)),
    Mutant("M58", "Teilen: Eigenes Erledigt kommt als das der anderen Person zurück",
           APP + "cloud/ShareCodec.kt",
           "values.filterKeys { it != account }.values",
           "values.values",
           ("app:com.avlreminder.cloud.ShareCodecTest", "app:com.avlreminder.cloud.CloudSharesTest")),
    Mutant("M59", "Teilen: Ein Termin im Jahr 999999999 kommt durch und stürzt beim Planen ab",
           APP + "cloud/ShareCodec.kt",
           "private val YEARS = 2000..2200",
           "private val YEARS = 0..999_999_999",
           ("app:com.avlreminder.cloud.ShareCodecTest",)),
    Mutant("M60", "Teilen: Eine Änderung der anderen Person verwirft das bearbeitete Formular",
           APP + "ui/screens/EditScreen.kt",
           "if (form == shown) {",
           "if (form.id == shown.id) {",
           ("app:com.avlreminder.ui.ShareUiTest",)),
    Mutant("M61", "Teilen: Doppeltipp auf Annehmen nimmt zweimal an",
           APP + "ui/screens/ShareViews.kt",
           "busy.run { done -> onAccept(invitation.id) { error = it; done() } }",
           "onAccept(invitation.id) { error = it }",
           ("app:com.avlreminder.ui.ShareUiTest",)),
    Mutant("M62", "Teilen: Der Abgleich vor dem Termin bricht den laufenden ab",
           APP + "cloud/CloudWorker.kt",
           "manager.enqueueUniqueWork(BEFORE + at.epochSecond, ExistingWorkPolicy.KEEP, request)",
           "manager.enqueueUniqueWork(BEFORE + at.epochSecond, ExistingWorkPolicy.REPLACE, request)",
           ("app:com.avlreminder.cloud.CloudWorkerTest",)),
    Mutant("M63", "Teilen: Ein abgelehntes Senden startet sofort den nächsten Abgleich, ohne Ende",
           CORE + "usecases/ReminderEngine.kt",
           "if (first || sharedChanges.unprepared(reminderId)) command {",
           "if (first || reminderId > 0) command {",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M64", "Teilen: Gesendetes gilt erst nach dem Übernehmen als gesendet (Review-Lauf 8)",
           APP + "cloud/CloudShares.kt",
           "                dao.sent(row.id, ShareCodec.write(local.state))\n",
           "",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M65", "Teilen: Die andere Person hat ihr Konto gelöscht, und niemand merkt es (Review-Lauf 8)",
           APP + "cloud/CloudShares.kt",
           "if (stand.mitglieder.none { it != sharing.account }) throw FreigabeNichtGefunden(row.share)",
           "",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M66", "Teilen: Eine verschobene Frist oder ein verschobener Einmal-Termin öffnet sich nach dem Erledigen wieder (Review-Lauf 8)",
           CORE + "usecases/Changes.kt",
           "        if (moved && !done) {",
           "        if (moved) {",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M67", "Teilen: Ein Erledigt aus der Zukunft schließt einen Termin nach dem anderen (Review-Lauf 8)",
           CORE + "rules/Shared.kt",
           "d.at <= now && (lastDoneAt == null",
           "(lastDoneAt == null",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M68", "Sprache: Doppeltipp auf Anlegen legt zweimal an (Review-Lauf 8)",
           APP + "voice/VoiceActivity.kt",
           "Button(onClick = { busy.run { done -> onSave(spoken, done) } }",
           "Button(onClick = { onSave(spoken) {} }",
           ("app:com.avlreminder.voice.VoiceScreenTest",)),
    Mutant("M69", "Sprache: Drehen verwirft das Gesagte und nimmt neu auf (Review-Lauf 8)",
           APP + "voice/VoiceActivity.kt",
           "heard != null -> state = VoiceState.Heard(heard)",
           "heard != null && !allowed() -> state = VoiceState.Heard(heard)",
           ("app:com.avlreminder.voice.VoiceActivityTest",)),
    Mutant("M70", "Sprache: Ein neuer Tipp aufs Widget zeigt nur das alte Ergebnis (Review-Lauf 8)",
           APP + "voice/VoiceActivity.kt",
           "if (allowed() && state !is VoiceState.Listening) listen()",
           "",
           ("app:com.avlreminder.voice.VoiceActivityTest",)),
    Mutant("M71", "Uhr: Rückgängig verschwindet, obwohl das Handy nicht geantwortet hat (Review-Lauf 8)",
           WEAR + "WatchRoute.kt",
           "action == WatchAction.REOPEN && (outcome is Outcome.Done || outcome is Outcome.Rejected) -> null",
           "action == WatchAction.REOPEN -> null",
           ("wear:com.avlreminder.wear.WatchRouteTest",)),
    Mutant("M72", "Uhr: nach Fertig kein Rückgängig (7.31 ZR1)",
           CORE + "usecases/WatchScreen.kt",
           """WatchAction.DONE, WatchAction.MINIMUM -> "„$title“ erledigt\"""",
           """WatchAction.DONE, WatchAction.MINIMUM -> null""",
           ("wear:com.avlreminder.wear.WatchRouteTest",)),
    Mutant("M73", "Teilen: Die gemerkte eigene Operation verdrängt die gesehene Nummer (Backend E-B3e-6)",
           APP + "cloud/OwnOperationsFile.kt",
           "all.put(kind, (all.optJSONObject(kind) ?: JSONObject()).put(share, value))",
           "listOf(LAST, SEEN).forEach(all::remove); all.put(kind, JSONObject().put(share, value))",
           ("app:com.avlreminder.cloud.SharingStoresTest",)),
    Mutant("M74", "Teilen: Die Einladung bleibt, wenn die einladende Person ihr Konto löscht",
           APP + "cloud/CloudShares.kt",
           "if (row.partner !in there[row.share]?.mitglieder.orEmpty()) ended(row)",
           "if (row.share !in there) ended(row)",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M75", "Teilen: Mehrere Zeiten am Tag heißen auf beiden Handys gleich (B3e-2)",
           CORE + "rules/TerminNames.kt",
           "is AtTimes -> Termin.Slot(day, number(schedule, due, zone))",
           "is AtTimes -> Termin.Slot(day)",
           ("core:com.avlreminder.core.rules.TerminNamesTest", "core:com.avlreminder.core.usecases.SharedEngineTest")),
    Mutant("M76", "Teilen: Neu gesetzt ist es dieselbe Runde und gilt drüben als erledigt (B3e-2)",
           CORE + "rules/TerminNames.kt",
           "maxOfOrNull { it.number } ?: 0) + 1)",
           "maxOfOrNull { it.number } ?: 1))",
           ("core:com.avlreminder.core.rules.TerminNamesTest", "core:com.avlreminder.core.usecases.SharedEngineTest")),
    Mutant("M77", "Teilen: Auf morgen verschoben schließt das Erledigt von morgen nicht (Kap. 9, 2026-12-22)",
           CORE + "rules/Shared.kt",
           "t.day > day && t.day <= postponedTo",
           "t.day > day && t.day < day",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M78", "Teilen: Das Erledigt von gestern schließt auch den heutigen Termin",
           CORE + "rules/Shared.kt",
           "t.day < day && d.at >= occurrence.dueAt && d.at <= now",
           "t.day < day && d.at <= now",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M79", "Teilen: Ein Haken der anderen Person geht als eigener zurück",
           CORE + "rules/Shared.kt",
           "itemsDone.filter { !it.byOther }.groupBy",
           "itemsDone.groupBy",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M80", "Teilen: Eine zurückgenommene spätere Runde bleibt im Log erledigt",
           CORE + "rules/Shared.kt",
           "is Termin.Round -> local.state.round != null && termin.number > local.state.round.number",
           "is Termin.Round -> false",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M81", "Teilen: Zur selben Zeit neu gesetzt, und drüben kommt kein neuer Termin",
           CORE + "usecases/SharedChanges.kt",
           "val anew = remote.round != null && remote.round != round",
           "val anew = false",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M82", "Teilen: Beim Übernehmen selbst Erledigtes gilt als gesendet und geht nie hinaus",
           CORE + "usecases/SharedChanges.kt",
           "after.state.copy(done = before.state.done, itemsDone = before.state.itemsDone)",
           "after.state",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M83", "Teilen: Ein Termin von vor Schema 15 bekommt keinen Namen und wird nie verglichen",
           CORE + "usecases/SharedChanges.kt",
           "if (open != null && open.termin == null) repo.saveOccurrence(open.copy(termin = scheduler.name(prepared, open.dueAt)))",
           "",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M84", "Teilen: Haken nur der anderen Person ergeben hier ein Minimum",
           CORE + "rules/Lifecycle.kt",
           "limits.ownItemDone -> Resolution.MINIMUM",
           "limits.itemsDone.isNotEmpty() -> Resolution.MINIMUM",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M85", "Teilen: Zurücknehmen löscht auch die Haken der anderen Person",
           APP + "data/Dao.kt",
           "AND doneAt >= :from AND byOther = 0",
           "AND doneAt >= :from",
           ("app:com.avlreminder.data.RoomRepositoryCasesTest",)),
    Mutant("M86", "Teilen: Das eigene Zurücknehmen gilt als das der anderen Person",
           APP + "cloud/ShareCodec.kt",
           "if (theirs.isNotEmpty() && theirs.all { it.isEmpty() }) cleared += termin",
           "if (values.values.any { it.wert.isEmpty() }) cleared += termin",
           ("app:com.avlreminder.cloud.ShareCodecTest",)),
    Mutant("M87", "Teilen: Jeder Abgleich ohne Neues macht das nächste Backup neu",
           CORE + "rules/Shared.kt",
           "last.plus(SYNCED_EVERY) <= now",
           "last <= now",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M88", "Wiederherstellen: Eine Freigabe weiß nicht, dass sie aus einer Sicherung kommt (Backend E-B3e-4)",
           APP + "restore/DatabaseRestore.kt",
           "        MarkRestored.mark(files.check)\n",
           "",
           ("app:com.avlreminder.restore.RestoreFilesTest",)),
    Mutant("M89", "Teilen: Was ohne Antwort des Servers ankam, gilt als nicht gesendet (Backend E-B3e-4)",
           APP + "cloud/CloudShares.kt",
           "course.operationen.filter { it.nummer > read && ",
           "course.operationen.filter { it.nummer < read && ",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M90", "Teilen: Nach einer älteren Sicherung meldet die App Erledigtes als zurückgenommen (Backend E-B3e-4)",
           APP + "cloud/CloudShares.kt",
           "            row.fromBackup -> course.end().also { dao.known(row.id, it) }\n",
           "",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M91", "Teilen: Beim ersten Teilen gehen frühere Erledigungen mit (Backend E-B3e-5)",
           CORE + "rules/Shared.kt",
           "        done = local.state.done, itemsDone = local.state.itemsDone.filterKeys { it != local.open },\n",
           "",
           ("core:com.avlreminder.core.rules.SharedTest", "core:com.avlreminder.core.usecases.SharedEngineTest")),
    Mutant("M92", "Teilen: Wer annimmt, beginnt mit einem Termin, der vor dem Teilen erledigt war (Backend E-B3e-5)",
           APP + "cloud/CloudShares.kt",
           "it.acceptShared(reminder, remote.round ?: remote.from)",
           "it.acceptShared(reminder, remote.round)",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M93", "Teilen: Eine kaputte Freigabe hält alle anderen auf (Backend E-B3e-8)",
           APP + "cloud/CloudErrors.kt",
           "        else -> e is IOException\n",
           "        else -> true\n",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M94", "Teilen: Ohne Zustimmung nur klassisch verschlüsselt (Backend E-B3e-7)",
           APP + "cloud/CloudIdentity.kt",
           ".aktualisieren(account, withoutXwing)",
           ".aktualisieren(account, true)",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
    Mutant("M95", "Teilen: Jeder Flugmodus meldet einen hängenden Abgleich (Backend E-B3e-8)",
           CORE + "rules/Shared.kt",
           "last.takeIf { it.plus(STALLED_AFTER) < now }",
           "last.takeIf { it < now }",
           ("core:com.avlreminder.core.rules.SharedTest",)),
    Mutant("M96", "Teilen: Zurückgenommen und auf eine vergangene Zeit gelegt, erfährt es die andere Person nie",
           CORE + "rules/Shared.kt",
           "is Termin.Slot -> termin.day >= local.knownFrom",
           "is Termin.Slot -> local.open is Termin.Slot && termin > local.open",
           ("core:com.avlreminder.core.usecases.SharedEngineTest",)),
    Mutant("M97", "Teilen: Ein geteilter Wert heißt anders als in den Testvektoren (Backend E-B3e-9)",
           APP + "cloud/ShareCodec.kt",
           'private const val OPEN = "offen"',
           'private const val OPEN = "open"',
           ("app:com.avlreminder.cloud.ShareVectorsTest",)),
    Mutant("M98", "Teilen: Ein Handy ohne X-Wing beschuldigt den Server (Backend E-B3e-7)",
           APP + "cloud/CloudShares.kt",
           "                is GeraetOhneXwing -> problem(row, ShareProblem.XWING, e)\n",
           "",
           ("app:com.avlreminder.cloud.CloudSharesTest",)),
]


def gradle_cmd() -> list[str]:
    if os.name == "nt":
        return [str(ROOT / "gradlew.bat")]
    return [str(ROOT / "gradlew")]


MODULES = ("core", "app", "wear")


def test_task(module: str) -> str:
    return ":core:test" if module == "core" else f":{module}:testDebugUnitTest"


def results_dir(module: str) -> Path:
    return ROOT / module / "build" / "test-results" / ("test" if module == "core" else "testDebugUnitTest")


def run_tests(tests: tuple[str, ...], log: Path) -> tuple[int, dict[str, tuple[int, int]]]:
    """Runs [tests] once; returns Gradle's exit code and per class (tests, failures+errors)."""
    args = gradle_cmd() + ["-q", "--continue"]
    for module in MODULES:
        classes = [t.split(":", 1)[1] for t in tests if t.startswith(module + ":")]
        if not classes:
            continue
        args.append(test_task(module))
        for c in classes:
            args += ["--tests", c]
        args.append("--rerun")
    started = time.time()
    with open(log, "w", encoding="utf-8", newline="\n") as out:
        code = subprocess.run(args, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT).returncode
    found: dict[str, tuple[int, int]] = {}
    for module in MODULES:
        folder = results_dir(module)
        if not folder.is_dir():
            continue
        for xml in folder.glob("TEST-*.xml"):
            if xml.stat().st_mtime < started - 1:
                continue
            suite = ET.parse(xml).getroot()
            name = suite.get("name", "")
            n = int(suite.get("tests", 0))
            bad = int(suite.get("failures", 0)) + int(suite.get("errors", 0))
            t, b = found.get(name, (0, 0))
            found[name] = (t + n, b + bad)
    return code, found


def dirty(file: str) -> bool:
    out = subprocess.run(["git", "status", "--porcelain", "--", file], cwd=ROOT, capture_output=True, text=True).stdout
    return bool(out.strip())


def misfit(m: Mutant) -> str | None:
    """Why [m] no longer fits the code; None if it does."""
    path = ROOT / m.file
    if not path.is_file():
        return f"{m.id}: {m.file} gibt es nicht mehr – Mutant an den Code anpassen."
    if path.read_text(encoding="utf-8").count(m.old) != 1:
        return f"{m.id}: Stelle nicht genau einmal gefunden in {m.file} – Mutant an den Code anpassen."
    for test in m.tests:
        module, name = test.split(":", 1)
        relative = name.split("$")[0].replace(".", "/") + ".kt"
        if not any((ROOT / module / "src" / "test" / folder / relative).is_file() for folder in ("java", "kotlin")):
            return f"{m.id}: Testklasse {name} nicht gefunden in {module}."
    return None


def main(argv: list[str]) -> int:
    if "--list" in argv:
        for m in MUTANTS:
            print(f"{m.id:4} {m.why}\n     {m.file}\n     Tests: {', '.join(t.split('.')[-1] for t in m.tests)}")
        return 0
    # For the CI, in a second and without Gradle: does every mutant still fit the code? One that
    # does not stops the whole suite, and nobody runs it with every change (Review-Lauf 8).
    check = "--check" in argv
    argv = [a for a in argv if a != "--check"]
    chosen = [m for m in MUTANTS if not argv or m.id in argv]
    unknown = set(argv) - {m.id for m in MUTANTS}
    if unknown:
        print("Unbekannt:", ", ".join(sorted(unknown)))
        return 2
    if not check and (changed := [m for m in chosen if dirty(m.file)]):
        for m in changed:
            print(f"{m.id}: {m.file} hat uncommittete Änderungen – erst committen.")
        return 2
    misfits = [problem for m in chosen if (problem := misfit(m))]
    ids = [m.id for m in MUTANTS]
    misfits += [f"{i}: Kennung doppelt vergeben." for i in sorted({i for i in ids if ids.count(i) > 1})]
    if misfits:
        print("\n".join(misfits))
        return 2
    if check:
        print(f"{len(chosen)} Mutanten passen zum Code.")
        return 0
    LOGS.mkdir(parents=True, exist_ok=True)

    all_tests = tuple(sorted({t for m in chosen for t in m.tests}))
    print(f"Gegenprobe: {len(all_tests)} Testklassen unverändert …", flush=True)
    code, found = run_tests(all_tests, LOGS / "gegenprobe.log")
    total = sum(n for n, _ in found.values())
    bad = sum(b for _, b in found.values())
    missing = [t for t in all_tests if t.split(":", 1)[1] not in found]
    if code != 0 or bad or total == 0 or missing:
        print(f"Gegenprobe NICHT grün: exit {code}, {total} Tests, {bad} rot, ohne Ergebnis: {missing}. Log: {LOGS / 'gegenprobe.log'}")
        return 1
    print(f"Gegenprobe grün: {total} Tests.")

    rows = []
    for m in chosen:
        path = ROOT / m.file
        original = path.read_bytes()
        text = original.decode("utf-8")
        try:
            path.write_bytes(text.replace(m.old, m.new).encode("utf-8"))
            log = LOGS / f"{m.id}.log"
            print(f"{m.id}: {m.why} …", flush=True)
            code, found = run_tests(m.tests, log)
        finally:
            path.write_bytes(original)
        targets = {t.split(":", 1)[1] for t in m.tests}
        ran = sum(found.get(t, (0, 0))[0] for t in targets)
        red = sum(found.get(t, (0, 0))[1] for t in targets)
        if red > 0:
            verdict = "entdeckt"
        elif code != 0 and ran == 0:
            verdict = "UNGÜLTIG (kompiliert nicht?)"
        else:
            verdict = "UNENTDECKT"
        rows.append((m, verdict, ran, red))
        print(f"   {verdict}: {red} von {ran} Tests rot", flush=True)

    if any(dirty(m.file) for m in chosen):
        print("WARNUNG: eine Datei ist nach dem Lauf nicht sauber – git diff prüfen!")
        return 1
    caught = sum(1 for _, v, _, _ in rows if v == "entdeckt")
    print(f"\nErgebnis: {caught}/{len(rows)} Mutanten entdeckt (Gegenprobe {total} Tests grün).")
    for m, v, ran, red in rows:
        if v != "entdeckt":
            print(f"  {m.id} {v}: {m.why} ({m.file}); Log {LOGS / (m.id + '.log')}")
    return 0 if caught == len(rows) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
