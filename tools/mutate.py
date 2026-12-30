"""Feste Mutations-Suite (design.md 14, V1.3c14 U7).

Jeder Mutant baut einen plausiblen Fehler in eine Stelle ein, die schon einmal kaputt war oder
die nur über Android-Verdrahtung erreichbar ist, und nennt die Tests, die dann rot werden müssen.
Bleiben sie grün, sichert kein Test die Stelle ab: ein Fund.

Aufruf (Git Bash, aus dem Repo, mit Netz wie der Build):
    python -I -X utf8 tools/mutate.py            # Gegenprobe und alle Mutanten
    python -I -X utf8 tools/mutate.py M3 M7      # nur diese
    python -I -X utf8 tools/mutate.py --list
    python -I -X utf8 tools/mutate.py --check    # nur prüfen, ob alle Mutanten zum Code passen (CI)
    python -I -X utf8 tools/mutate.py --gradle   # jeder einzeln über Gradle, zum Nachprüfen (gut 1 Stunde)

Dauer: 4 bis 5 Minuten für 95 Mutanten auf Kevins Rechner (4 Kerne); mit --gradle gut eine Stunde.
Vor jedem PR nach `main` laufen lassen; jede Etappe bringt Mutanten für ihre neuen Wege mit.

Ablauf (die Quelldateien im Repo bleiben unberührt):
 1. Gradle baut einmal Haupt- und Testklassen ohne Mutant (tools/mutate/info.init.gradle).
 2. Ein Kotlin-Compiler kompiliert von jedem Mutanten nur die geänderte Datei gegen diese Klassen
    (Compile.java). Selbstprüfung: Die unveränderten Dateien müssen Byte für Byte Gradles Klassen
    ergeben. Eine geänderte Konstante zieht die Dateien mit, die sie nennen, eine Room-Abfrage den
    generierten Code. Sieht sonst eine andere Datei die Änderung, läuft dieser Mutant über Gradle.
 3. Wenige Test-JVMs (Run.java) führen je Testklasse zuerst die Gegenprobe aus (alle Tests
    unverändert grün), dann tauschen sie die Klassen eines Mutanten ein, testen bis zum ersten
    roten Test und tauschen zurück. „Entdeckt“ heißt: Der Test ist mit dem Mutanten rot und gleich
    danach ohne ihn wieder grün.
 4. Was sich nicht tauschen lässt, grün bleibt oder unklar ist, läuft noch einmal in einer eigenen
    JVM. Erst die sagt UNENTDECKT, UNGÜLTIG (Klassen passen nicht zusammen, ändert nichts,
    kompiliert nicht) oder ZEITÜBERSCHREITUNG; nur ein roter Test zählt als entdeckt.
    Bricht eine Test-JVM ab, werden ihre restlichen Klassen und Mutanten ebenso nachgeholt.

Neuer Mutant: unten eintragen, laufen lassen, mitsamt tools/mutate/entdeckt.json committen. Die
Datei merkt sich je Mutant den Test, der ihn entdeckt hat; er läuft beim nächsten Mal zuerst. Das
spart nur Zeit: Findet er nichts mehr, laufen alle genannten Klassen ganz.
Bei Room-Abfragen `old` ohne Parameter (:name) und Anführungszeichen wählen, dann steht die Stelle
auch im generierten Code; sonst dauert der Mutant über Gradle eine Minute.
"""
from __future__ import annotations

import argparse
import ctypes
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOGS = ROOT / "build" / "mutate"
HELPERS = ROOT / "tools" / "mutate"
WORK = LOGS / "work"
INFO = LOGS / "info"
FOUND_BY = HELPERS / "entdeckt.json"  # in git, only for speed: the test that noticed a mutant runs first next time
MEMORY = LOGS / "gemerkt.json"  # only for speed: how long the test classes take, which files are checked
APP = "app/src/main/java/com/avlreminder/"
CORE = "core/src/main/kotlin/com/avlreminder/core/"
WEAR = "wear/src/main/java/com/avlreminder/wear/"
MODULES = ("core", "app", "wear")

ON_WINDOWS = os.name == "nt"
TIMEOUT_S = 120  # a test JVM without a result for so long hangs; that is no detected mutant
JVM_MB = 600  # what a test JVM with Robolectric takes
KEEP_FREE_MB = 1000
MAX_WORKERS = 6
COMPILERS = 4
COMPILER_ARGS = ["-Xmx2g", "-Xss4m", "-XX:+UseParallelGC", "-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=256m", "-XX:+DisplayVMOutputToStderr"]
# Quick JIT, small collector. Not -XX:+AllowRedefinitionToAddDeleteMethods: with it the JVM crashed (2026-12-23).
JVM_ARGS = ["-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=128m", "-XX:+UseSerialGC"]


@dataclass(frozen=True)
class Mutant:
    id: str
    why: str
    file: str
    old: str
    new: str
    tests: tuple[str, ...]  # "app:<Klasse>", "core:<Klasse>" oder "wear:<Klasse>"

    @property
    def module(self) -> str:
        return self.file.split("/")[0]


# Eine gestrichene Nummer wird nicht wieder vergeben: M11, M12, M15 (Kevin, 2026-12-24).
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
           ("app:com.avlreminder.ui.BusyTest",)),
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
           "(event.type = 'POSTPONED' OR",
           "(event.type = 'SNOOZED' OR",
           ("app:com.avlreminder.data.RoomRepositoryCasesTest",)),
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
           ("wear:com.avlreminder.wear.BusyTest",)),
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
           ("app:com.avlreminder.cloud.TinkXwingTest$LoadingRefuses",)),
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
           "            base = local.state\n",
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
           " AND byOther = 0",
           "",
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
    # V1.4a3: Checkliste als Vorrat (design.md 8.1)
    Mutant("M99", "Vorrat: Haken aus den Runden davor zählen, die Liste startet leer",
           CORE + "rules/Stock.kt",
           "it == null || row.doneAt >= it }",
           "it == null || row.doneAt <= it }",
           ("core:com.avlreminder.core.rules.StockTest",)),
    Mutant("M100", "Vorrat: ausgeschaltetes Handy schreibt dem Punkt die Nacht gut",
           CORE + "rules/Stock.kt",
           "now else minOf(now, Sessions.maxAt(spec, startedAt))",
           "now else maxOf(now, Sessions.maxAt(spec, startedAt))",
           ("core:com.avlreminder.core.rules.StockTest",)),
    Mutant("M101", "Vorrat: Fertig vor der Ziel-Dauer zählt als Ziel (C10i)",
           CORE + "rules/Lifecycle.kt",
           "                if (!action.minimumOnly && !canComplete(reminder, occurrence, now)) return TransitionResult.Rejected(Stock.GOAL_OPEN)\n",
           "",
           ("core:com.avlreminder.core.rules.StockTest",)),
    Mutant("M102", "Zusage: ein weiteres Mal später ist frei (C10c)",
           CORE + "rules/Lifecycle.kt",
           "if (occurrence.startPromised) ok(promised.copy(postponeCount = occurrence.postponeCount + 1), EventType.POSTPONED, action.at.toString())\n                    else ok",
           "ok",
           ("core:com.avlreminder.core.rules.StockTest",)),
    Mutant("M103", "Zusage: Später umgeht das Verschiebe-Limit",
           CORE + "rules/Lifecycle.kt",
           "        occurrence.startPromised || costs(occurrence, limits, now, to)",
           "        costs(occurrence, limits, now, to)",
           ("core:com.avlreminder.core.rules.StockTest",)),
    Mutant("M104", "Vorrat: Punkt außerhalb der Sitzung schließt den Termin (F3)",
           CORE + "rules/Lifecycle.kt",
           "if (occurrence.state != RUNNING || !Stock.isEmpty(reminder, done.keys)) return ok(quiet",
           "if (!Stock.isEmpty(reminder, done.keys)) return ok(quiet",
           ("core:com.avlreminder.core.rules.StockTest", "core:com.avlreminder.core.usecases.StockEngineTest")),
    Mutant("M105", "Vorrat: leere Liste plant weiter Termine (C10a)",
           CORE + "usecases/Scheduler.kt",
           "        if (stock.isEmpty(reminder)) return null\n",
           "",
           ("core:com.avlreminder.core.usecases.StockEngineTest",)),
    Mutant("M106", "Vorrat: Zeit nach dem Wechsel läuft am alten Punkt weiter",
           CORE + "usecases/StockWork.kt",
           "            action is Action.Focus -> if (current(after) != action.itemId) {\n                end(reminder, before)\n",
           "            action is Action.Focus -> if (current(after) != action.itemId) {\n",
           ("core:com.avlreminder.core.usecases.StockEngineTest",)),
    Mutant("M107", "Zusage aus der Benachrichtigung: beide Knöpfe tragen dieselben Minuten",
           APP + "alarm/AndroidAlarmPort.kt",
           "/$path/$minutes\".toUri()",
           "/$path\".toUri()",
           ("app:com.avlreminder.alarm.StockGlueTest",)),
    Mutant("M108", "Nachfrage: Fertig fehlt im Intent des Alarmdienstes",
           APP + "alarm/Notifications.kt",
           "            putBoolean(\"sessionDone\", it.done)\n",
           "",
           ("app:com.avlreminder.alarm.StockGlueTest",)),
    Mutant("M109", "Notiz nach der Sitzung geht beim Neuaufbau verloren (C10g)",
           APP + "alarm/AlarmActivity.kt",
           "        outState.putLong(STATE_NOTES, notesFor)\n",
           "",
           ("app:com.avlreminder.alarm.StockGlueTest",)),
    Mutant("M110", "Alarm: der Vorschlag bleibt neben dem getippten Punkt gewählt",
           APP + "ui/screens/AlarmContent.kt",
           "tapped = if (it in chosen) chosen - it else chosen + it",
           "tapped = if (it in chosen) chosen - it else picked + it",
           ("app:com.avlreminder.ui.StockUiTest",)),
    Mutant("M111", "Formular: ohne Sitzung wird der Vorrat still zur Runde",
           APP + "ui/screens/ReminderForm.kt",
           "checklistKind = if (stock) ChecklistKind.STOCK",
           "checklistKind = if (stock && session) ChecklistKind.STOCK",
           ("app:com.avlreminder.ui.StockUiTest",)),
    Mutant("M112", "Schnittstelle: ein geteilter Reminder wird zum Vorrat (F6)",
           APP + "claude/ClaudeApi.kt",
           "if (id != 0L && access.shared(id)) Shared",
           "if (id != 0L && false) Shared",
           ("app:com.avlreminder.claude.ClaudeApiTest",)),
    Mutant("M113", "Aufgenommene Notizen bleiben nach dem Löschen liegen",
           APP + "data/RoomReminderRepository.kt",
           " + dao.workOfReminder(id).mapNotNull { it.noteAudio }",
           "",
           ("app:com.avlreminder.data.RoomReminderRepositoryTest",)),
    Mutant("M114", "Sitzung: Doppeltipp auf Punkt fertig hakt auch den nächsten Punkt ab",
           APP + "ui/screens/StockContent.kt",
           "var ready by remember(shown) { mutableStateOf(false) }",
           "var ready by remember(shown) { mutableStateOf(true) }",
           ("app:com.avlreminder.ui.StockUiTest",)),
    Mutant("M115", "Foto-Nachweis: Auslösen ohne Prüfung, ob die Kamera bereit ist, beendet die App",
           APP + "alarm/ProofCamera.kt",
           "fun take() = shutter.release(::failed) {",
           "fun take() = run {",
           ("app:com.avlreminder.alarm.ProofCameraStartTest",)),
    Mutant("M116", "Foto-Nachweis: der Auslöser wartet nicht auf die Kamera",
           APP + "alarm/ProofCamera.kt",
           "if (busy || camera != CameraStart.READY) return",
           "if (busy) return",
           ("app:com.avlreminder.alarm.PhotoShutterTest",)),
    Mutant("M117", "Foto-Nachweis: nach einem Fehler beim Auslösen bleibt der Auslöser gesperrt",
           APP + "alarm/ProofCamera.kt",
           "            busy = false\n            onFailed(e)",
           "            onFailed(e)",
           ("app:com.avlreminder.alarm.PhotoShutterTest",)),
    Mutant("M118", "Foto-Nachweis: eine fehlende Kamera gilt als bereit",
           APP + "alarm/ProofCamera.kt",
           "else CameraStart.UNAVAILABLE",
           "else CameraStart.READY",
           ("app:com.avlreminder.alarm.ProofCameraStartTest",)),
    Mutant("M119", "Watch-App: sucht das Handy beim Öffnen nur einmal (Kevin, 2026-12-25)",
           WEAR + "WearGraph.kt",
           "if (!asked || !connected.value) asked = hello()",
           "if (!asked) { hello(); asked = true }",
           ("wear:com.avlreminder.wear.TileAndActivityTest",)),
    Mutant("M120", "Watch-App: sucht das Handy im Hintergrund weiter (Akku)",
           WEAR + "WatchActivity.kt",
           "repeatOnLifecycle(Lifecycle.State.RESUMED)",
           "repeatOnLifecycle(Lifecycle.State.CREATED)",
           ("wear:com.avlreminder.wear.TileAndActivityTest",)),
    Mutant("M121", "Tagesziel: Erledigt vor dem Mindestabstand zählt im Alarm ohne Nachfrage",
           APP + "ui/screens/AlarmContent.kt",
           'if (ui.day?.tooSoon(now) != null) tooSoon = go else go()',
           'go()',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M122", "Tagesziel: Doppeltipp auf Jetzt gemacht zählt zwei Male",
           APP + "ui/screens/DayGoalViews.kt",
           'asking = soon else busy.run(onDone)',
           'asking = soon else onDone {}',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M123", "Tagesziel: Schieben, das ein Mal kostet, bleibt trotz Limit wählbar",
           APP + "ui/screens/DayGoalViews.kt",
           'testTag("shift${t.kind}"), enabled = t.allowed,',
           'testTag("shift${t.kind}"), enabled = true,',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M124", "Tagesziel: Heute nicht mehr geht auch für das erste Mal von morgen",
           APP + "ui/screens/AlarmContent.kt",
           'enabled = ui.day == null || ui.canEndDay(now)',
           'enabled = true',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M125", "Tagesziel: Doppeltipp auf der Karte beantwortet sie zweimal",
           APP + "ui/screens/DayGoalViews.kt",
           'onClick = { busy.run { done -> onAnswer(a, done) } }',
           'onClick = { onAnswer(a) {} }',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M126", "Tagesziel: freies Schieben zählt gegen das Limit",
           CORE + "rules/Lifecycle.kt",
           '!costs(occurrence, limits, now, to) -> ok(moved, ',
           'limits.day == null -> ok(moved, ',
           ("core:com.avlreminder.core.usecases.DayGoalEngineTest",)),
    Mutant("M127", "Tagesziel: es klingelt nach spätestens weiter statt still zu werden",
           CORE + "usecases/Scheduler.kt",
           'minOf(next, missedAt, goalDay?.latestAt(now) ?: missedAt)',
           'minOf(next, missedAt)',
           ("core:com.avlreminder.core.usecases.DayGoalEngineTest",)),
    Mutant("M128", "Tagesziel: aus dem stillen Hinweis wird kein Alarm",
           CORE + "usecases/Scheduler.kt",
           'minOf(goalDay?.warnFrom(now) ?: missedAt, missedAt)',
           'missedAt',
           ("core:com.avlreminder.core.usecases.DayGoalEngineTest",)),
    Mutant("M129", "Tagesziel: ein geänderter Takt lässt den klingelnden Termin stehen",
           CORE + "usecases/Changes.kt",
           'if (stored != null && stored.schedule != schedule) goalChanged(stored, saved)',
           '',
           ("core:com.avlreminder.core.usecases.DayGoalEngineTest",)),
    Mutant("M130", "Tagesziel: der Termin vergisst Ziel und Minimum seines Tages",
           APP + "data/RoomReminderRepository.kt",
           'dayTarget = dayCount?.let { DayTarget(it, dayMinimum) }',
           'dayTarget = null',
           ("app:com.avlreminder.data.RoomRepositoryCasesTest",)),
    Mutant("M131", "Tagesziel: die Übersicht am Morgen lässt es weg",
           APP + "alarm/OverviewNotifications.kt",
           'Digests.morning(today, zone, goals)',
           'Digests.morning(today, zone)',
           ("app:com.avlreminder.alarm.DayGoalGlueTest",)),
    Mutant("M132", "Tagesziel: die Benachrichtigung nennt weder Stand noch spätestens",
           APP + "alarm/Notifications.kt",
           '?: dayText(view, nextItem) ?:',
           '?:',
           ("app:com.avlreminder.alarm.DayGoalGlueTest",)),
    Mutant("M133", "Tagesziel: das Formular schickt die Sitzung des anderen Takts mit",
           APP + "ui/screens/ReminderForm.kt",
           'session = if (session && !isDayGoal) {',
           'session = if (session) {',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M134", "Tagesziel: Keine Zeit gehabt öffnet das Formular nicht",
           APP + "ui/AvlAppUi.kt",
           'if (answer == DayGoalAnswer.TIMES) go(',
           'if (false) go(',
           ("app:com.avlreminder.ui.DayGoalUiTest",)),
    Mutant("M135", "Heute und Alarm behalten nach dem Schlafen die alte Uhrzeit",
           APP + "ui/Components.kt",
           "        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {\n",
           "        run {\n",
           ("app:com.avlreminder.alarm.DayGoalGlueTest",)),
    # UX-Etappe Teil 1 (Anf. 7.38, V1.4a5): kurze Wege, die nichts still verlieren.
    Mutant("M136", "Neue Reminder sind wieder täglich statt einmalig (UX1)",
           APP + "ui/screens/ReminderForm.kt",
           "val kind: ScheduleKind = ScheduleKind.ONCE,",
           "val kind: ScheduleKind = ScheduleKind.DAILY,",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M137", "Zurück mit der Geste verwirft das Getippte ohne Frage (UX4)",
           APP + "ui/screens/EditScreen.kt",
           "BackHandler(enabled = form != shown) { leaving = onCancel }",
           "BackHandler(enabled = form != shown) { onCancel() }",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M138", "Archivieren verwirft das Getippte ohne Frage (UX4)",
           APP + "ui/screens/EditScreen.kt",
           "leave { onArchive(!archived) }",
           "onArchive(!archived)",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M139", "Eine Frage der Sicherung, die später kommt, bleibt zugeklappt (UX2)",
           APP + "ui/Inputs.kt",
           "LaunchedEffect(initiallyOpen) { if (initiallyOpen) open = true }",
           "",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M140", "Das Passwort für die gewählte Datei öffnet die Gruppe nicht (UX2)",
           APP + "ui/screens/SettingsScreen.kt",
           "phase != LocalPhase.Idle || waiting != null || ",
           "phase != LocalPhase.Idle || ",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M141", "Das Formular mit dem Gesprochenen kommt leer an (7.35 SR9)",
           APP + "ui/MainActivity.kt",
           "Routes.spoken(title, at)",
           "Routes.NEW",
           ("app:com.avlreminder.ui.MainActivityTest",)),
    Mutant("M142", "Der Alarm sagt bei einmaligen Auslassen statt Verwerfen",
           APP + "ui/screens/AlarmContent.kt",
           'if (r.schedule.single) "Verwerfen" else "Auslassen"',
           '"Auslassen"',
           ("app:com.avlreminder.ui.FlowsTest",)),
    Mutant("M143", "Ein Notaus steht bei einmaligen als verworfen im Verlauf",
           CORE + "rules/Blockers.kt",
           "(reminder.schedule.single && occurrence.note !in SYSTEM)",
           "reminder.schedule.single",
           ("core:com.avlreminder.core.rules.BlockersTest", "app:com.avlreminder.ui.ShortWaysUiTest")),
    Mutant("M144", "Die Zeit im Formular ist abgerundet und damit schon vorbei (7.35 SR9)",
           CORE + "rules/VoiceReminders.kt",
           "spoken.minutes * 60 + 59",
           "spoken.minutes * 60",
           ("core:com.avlreminder.core.rules.VoiceRemindersTest",)),
    Mutant("M145", "Einmalige Reminder zeigen eine Statistik (7.7 P1c)",
           APP + "ui/AvlAppUi.kt",
           "onStats = existing?.takeIf(Stats::exist)?.let",
           "onStats = existing?.let",
           ("app:com.avlreminder.ui.ShortWaysUiTest",)),
    Mutant("M146", "Ein Punkt mit Nachweis wird auf Heute ohne ihn abgehakt (C11)",
           CORE + "rules/Checklists.kt",
           "reminder.proof.needsEvidence || reminder.schedule is Schedule.DayGoal -> PointTap.SCREEN",
           "reminder.schedule is Schedule.DayGoal -> PointTap.SCREEN",
           ("core:com.avlreminder.core.rules.ChecklistsTest",)),
    Mutant("M147", "Mehrmals am Tag erledigt ein Tipp schon den nächsten Termin (C11)",
           CORE + "rules/Checklists.kt",
           "        reminder.schedule.severalADay && occurrence.state == OccurrenceState.PLANNED -> PointTap.SCREEN\n",
           "",
           ("core:com.avlreminder.core.rules.ChecklistsTest",)),
    Mutant("M148", "Was die andere Person abgehakt hat, lässt sich zurücknehmen (C11)",
           CORE + "rules/Checklists.kt",
           "PointTap.TICK && !done.byOther &&",
           "PointTap.TICK &&",
           ("core:com.avlreminder.core.rules.ChecklistsTest",)),
    Mutant("M149", "Der angetippte Punkt springt ans Ende, der nächste unter den Finger (C11)",
           APP + "ui/screens/TodayCards.kt",
           "                    kept = kept + p.item.id\n",
           "",
           ("app:com.avlreminder.ui.TodayCardsUiTest",)),
    Mutant("M150", "Nach dem Zurücknehmen zählt das Intervall ab dem falschen Punkt (C5b, C11)",
           CORE + "usecases/Changes.kt",
           "firstProgressAt = rows.filter { it.itemId != itemId }.minOfOrNull { it.doneAt }",
           "firstProgressAt = occurrence.firstProgressAt",
           ("core:com.avlreminder.core.usecases.TodayCardEngineTest",)),
    Mutant("M151", "Erledigt an der Karte überspringt den Nachweis (UX8)",
           APP + "ui/screens/TodayCards.kt",
           "if (answers.proof) onProof() else act(",
           "if (false) onProof() else act(",
           ("app:com.avlreminder.ui.TodayCardsUiTest",)),
    Mutant("M152", "Ein Doppeltipp auf der Karte löst zweimal aus (UX8)",
           APP + "ui/screens/TodayCards.kt",
           "fun act(action: Action) = busy.run { done -> onAct(action, done) }",
           "fun act(action: Action) = onAct(action) {}",
           ("app:com.avlreminder.ui.TodayCardsUiTest",)),
    Mutant("M153", "Die Karte eines Vorrats bietet Erledigt an (UX8, C10i)",
           CORE + "usecases/AlarmView.kt",
           "done = canComplete && nextItem == null,",
           "done = nextItem == null,",
           ("core:com.avlreminder.core.usecases.TodayCardEngineTest",)),
    Mutant("M154", "Nach dem Abhaken auf Heute fehlt die Benachrichtigung (UX7)",
           APP + "alarm/QuickActions.kt",
           "            next != null -> Notifications.show(context, next, quiet = true)\n",
           "            next != null -> {}\n",
           ("app:com.avlreminder.ui.TodayCardsGlueTest",)),
    Mutant("M155", "Der Nachweis öffnet sich nach dem Drehen von selbst wieder (UX8)",
           APP + "alarm/AlarmActivity.kt",
           "proofFirst = savedInstanceState == null && intent",
           "proofFirst = intent",
           ("app:com.avlreminder.ui.TodayCardsGlueTest",)),
    Mutant("M156", "Die Zeile mit dem Stand kommt erst mit dem ersten Haken und schiebt die Punkte weg (C11)",
           APP + "ui/screens/TodayScreen.kt",
           "if (r.checklist.isEmpty()) null else",
           "if (itemsDone[o.id].orEmpty().isEmpty()) null else",
           ("app:com.avlreminder.ui.TodayCardsUiTest",)),
    Mutant("M157", "Das volle Signal von deutlich kommt nach einer Stunde nicht wieder (7.39 DS2)",
           CORE + "rules/Escalation.kt",
           " || now >= last.plus(CLEAR_REPEAT).minus(tolerance)",
           "",
           ("core:com.avlreminder.core.usecases.ClearSignalEngineTest",)),
    Mutant("M158", "Nach +10 min fehlt das volle Signal zur neuen Zeit (DS3)",
           CORE + "rules/Escalation.kt",
           "last == null || last <= currentAt.minus(tolerance) ||",
           "last == null ||",
           ("core:com.avlreminder.core.usecases.ClearSignalEngineTest",)),
    Mutant("M159", "Ein verschlucktes Signal zählt als gegeben (DS3)",
           CORE + "usecases/AlarmViews.kt",
           "if (session == null && level == AlarmLevel.CLEAR)",
           "if (session == null && strictness == Strictness.CLEAR)",
           ("core:com.avlreminder.core.usecases.ClearSignalEngineTest",)),
    Mutant("M160", "Eine Nachfrage der Sitzung ist nur beim ersten Mal deutlich (DS2)",
           CORE + "usecases/AlarmViews.kt",
           "clearDue = session != null || strictness",
           "clearDue = strictness",
           ("core:com.avlreminder.core.usecases.ClearSignalEngineTest",)),
    Mutant("M161", "Das Signal ersetzt die Vibration eines klingelnden Vollbild-Alarms (DS2)",
           APP + "alarm/ClearSignal.kt",
           "        if (AlarmService.ringing.value != null) return\n",
           "",
           ("app:com.avlreminder.alarm.ClearSignalTest",)),
    Mutant("M162", "Erledigen schaltet die Vibration eines anderen Vollbild-Alarms ab (DS2)",
           APP + "alarm/ClearSignal.kt",
           "if (AlarmService.ringing.value == null) vibrator",
           "vibrator",
           ("app:com.avlreminder.alarm.ClearSignalTest",)),
    Mutant("M163", "Erledigen beendet das Signal nicht (DS2)",
           APP + "alarm/Ringer.kt",
           "        ClearSignal.stop(context, occurrenceId)\n",
           "",
           ("app:com.avlreminder.alarm.ClearSignalTest",)),
    Mutant("M164", "Die Uhr erfährt nicht, dass ein Reminder klingelt (UV1)",
           APP + "AvlApp.kt",
           "                Watch.signal(ring)?.let { scope.launch { runCatching { watch.signal(it) } } }\n",
           "",
           ("app:com.avlreminder.watch.WatchGlueTest",)),
    Mutant("M165", "Die Uhr vibriert trotz „Nicht stören“ (UV3)",
           WEAR + "WearSignal.kt",
           "        if (!signal.evenInDnd && isQuiet(context)) return\n",
           "",
           ("wear:com.avlreminder.wear.PhoneListenerTest",)),
    Mutant("M166", "Die Uhr vibriert nach dem Erledigen weiter (UV1)",
           WEAR + "PhoneListenerService.kt",
           "                WearSignal.stop(context, it)\n",
           "",
           ("wear:com.avlreminder.wear.PhoneListenerTest",)),
]


@dataclass
class Verdict:
    kind: str  # "entdeckt", "UNENTDECKT", "UNGÜLTIG", "ZEITÜBERSCHREITUNG"
    ran: int = 0
    red: int = 0
    by: str = ""  # the test that noticed it, or why it is invalid


class Problem(Exception):
    """Something other than a mutant went wrong; ends the run."""


# --- Gradle -----------------------------------------------------------------------------------


def gradle_cmd() -> list[str]:
    return [str(ROOT / ("gradlew.bat" if ON_WINDOWS else "gradlew"))]


def test_task(module: str) -> str:
    return ":core:test" if module == "core" else f":{module}:testDebugUnitTest"


def results_dir(module: str) -> Path:
    return ROOT / module / "build" / "test-results" / ("test" if module == "core" else "testDebugUnitTest")


def run_with_gradle(tests: tuple[str, ...], log: Path) -> tuple[int, dict[str, tuple[int, int]]]:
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


def slow(m: Mutant) -> Verdict:
    """The mutant in the working tree, compiled and tested by Gradle; right for every kind of change."""
    path = ROOT / m.file
    original = path.read_bytes()
    try:
        path.write_bytes(original.decode("utf-8").replace(m.old, m.new).encode("utf-8"))
        code, found = run_with_gradle(m.tests, LOGS / f"{m.id}.log")
    finally:
        path.write_bytes(original)
    targets = {t.split(":", 1)[1] for t in m.tests}
    ran = sum(found.get(t, (0, 0))[0] for t in targets)
    red = sum(found.get(t, (0, 0))[1] for t in targets)
    if red:
        return Verdict("entdeckt", ran, red, "über Gradle")
    if code != 0 and ran == 0:
        return Verdict("UNGÜLTIG", by="kompiliert nicht?")
    return Verdict("UNENTDECKT", ran)


class Module:
    """What Gradle told about a module (tools/mutate/info.init.gradle)."""

    def __init__(self, name: str):
        self.name = name
        self.values: dict[str, list[str]] = {}
        for line in (INFO / f"{name}.txt").read_text(encoding="utf-8").splitlines():
            key, value = line.split("\t", 1)
            self.values.setdefault(key, []).append(value)
        for unit in ("main", "test"):
            plugins = [f"-Xplugin={p}" for p in self[unit + "Plugin"]]
            write_lines(INFO / f"{name}-{unit}.args", self[unit + "Option"] + plugins)
            write_lines(INFO / f"{name}-{unit}.libs", self[unit + "Library"])

    def __getitem__(self, key: str) -> list[str]:
        return self.values.get(key, [])


def load(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8")) if path.is_file() else {}


def save(path: Path, values: dict) -> None:
    text = json.dumps(values, ensure_ascii=False, indent=1) + "\n"
    if not path.is_file() or path.read_text(encoding="utf-8") != text:
        path.write_text(text, encoding="utf-8", newline="\n")


def write_lines(path: Path, lines: list[str]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(line + "\n" for line in lines), encoding="utf-8", newline="\n")


def build() -> dict[str, Module]:
    """Main and test classes of all modules, unchanged, with one Gradle run."""
    log = LOGS / "gradle.log"
    args = gradle_cmd() + ["-q", "-I", str(HELPERS / "info.init.gradle"), f"-Dmutate.info={INFO}"]
    args += [f":{m}:mutateInfo" for m in MODULES]
    with open(log, "w", encoding="utf-8", newline="\n") as out:
        if subprocess.run(args, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT).returncode:
            raise Problem(f"Der Build ohne Mutant scheitert. Log: {log}")
    return {m: Module(m) for m in MODULES}


# --- Java -------------------------------------------------------------------------------------


def java(tool: str) -> str:
    home = os.environ.get("JAVA_HOME")
    return str(Path(home) / "bin" / tool) if home else tool


def arg_file(path: Path, args: list[str]) -> str:
    """The command line of Windows is too short for a class path."""
    quoted = ['"' + a.replace("\\", "\\\\").replace('"', '\\"') + '"' for a in args]
    path.write_text("\n".join(quoted) + "\n", encoding="utf-8", newline="\n")
    return f"@{path}"


def compile_helpers(modules: dict[str, Module]) -> None:
    for out, sources, path in (
        ("Compile", ["Compile"], modules["core"]["compiler"]),
        ("JUnit4", ["Run", "JUnit4"], modules["app"]["runtime"]),
        ("Jupiter", ["Run", "Jupiter"], modules["core"]["runtime"]),
    ):
        folder = WORK / out
        folder.mkdir(parents=True)
        args = arg_file(WORK / f"{out}.args", ["-proc:none", "-nowarn", "-encoding", "UTF-8", "-d", str(folder), "-cp", os.pathsep.join(path)] + [str(HELPERS / f"{s}.java") for s in sources])
        done = subprocess.run([java("javac"), args], capture_output=True, text=True, encoding="utf-8", errors="replace")
        if done.returncode:
            raise Problem(f"{out}.java kompiliert nicht:\n{done.stdout}{done.stderr}")
        if out != "Compile":
            with zipfile.ZipFile(WORK / f"{out}.jar", "w") as jar:
                jar.writestr("META-INF/MANIFEST.MF", "Premain-Class: Run\nCan-Redefine-Classes: true\n")
                for f in folder.glob("*.class"):
                    jar.write(f, f.name)


Job = list[tuple[str, str]]


class Compiler:
    """The Kotlin compiler in one JVM that stays warm (tools/mutate/Compile.java)."""

    def __init__(self, modules: dict[str, Module]):
        path = os.pathsep.join([str(WORK / "Compile")] + modules["core"]["compiler"])
        args = arg_file(WORK / "compile.args", COMPILER_ARGS + ["-cp", path, "Compile", str(COMPILERS)])
        self.log = open(LOGS / "compile.log", "w", encoding="utf-8", newline="\n")
        self.process = subprocess.Popen([java("java"), args], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log, text=True, encoding="utf-8")
        self.calls = 0

    def __enter__(self) -> Compiler:
        return self

    def __exit__(self, error, *_) -> None:
        if error:
            self.process.kill()
        self.process.stdin.close()
        self.process.wait()
        self.log.close()

    def run(self, jobs: dict[str, Job]) -> dict[tuple[str, str], tuple[bool, set[str]]]:
        """Per job and source whether it compiled and what changed in its classes."""
        if not jobs:
            return {}
        self.calls += 1
        file = WORK / f"jobs{self.calls}.txt"
        lines = []
        for name, values in jobs.items():
            lines += [f"id\t{name}"] + [f"{k}\t{v}" for k, v in values] + [""]
        write_lines(file, lines)
        self.process.stdin.write(f"{file}\n")
        self.process.stdin.flush()
        answers = {}
        for line in self.process.stdout:
            if line == "fertig\n":
                return answers
            job, source, kind, notes = line.rstrip("\n").split("\t", 3)
            self.log.write(line)
            answers[job, source] = (kind == "ok", {n for n in notes.split(",") if n})
        raise Problem(f"Der Compiler endet vorzeitig. Log: {self.log.name}")


def unit(module: Module, kind: str, out: Path, sources: dict[str, Path], first: list[Path] = []) -> Job:
    """The job that compiles [sources] (id -> file) of the main or test classes of [module]; [first]: changed classes before."""
    out.mkdir(parents=True, exist_ok=True)
    job = [("out", str(out)), ("log", str(out / "kotlin.log")), ("args", str(INFO / f"{module.name}-{kind}.args")), ("libs", str(INFO / f"{module.name}-{kind}.libs"))]
    job += [("base", p) for p in module[kind + "Classes"]]
    job += [("friend", p) for p in (module["testFriend"] if kind == "test" else [])]
    return job + [("first", str(p)) for p in first] + [("src", f"{file}\t{name}") for name, file in sources.items()]


# --- Compiling the mutants ------------------------------------------------------------------------


@dataclass
class Prepared:
    folders: list[Path] = field(default_factory=list)  # the changed classes, in front of the class path
    cold: str = ""  # why it needs a JVM of its own instead of swapping the classes in a running one
    slow: str = ""  # why only Gradle can compile it
    verdict: Verdict | None = None  # already settled


def noticed(notes: set[str]) -> set[str]:
    """What other files could notice, without the bodies that changed and new classes for lambdas."""
    return {n for n in notes if not n.startswith(("body ", "new ", "init "))}


def cold(notes: set[str]) -> str:
    """Why the changed classes cannot be swapped in while the JVM runs; empty if they can."""
    if new := [n for n in notes if n.startswith("new ")]:
        return f"neue Klasse {new[0].removeprefix('new ')}"
    if once := [n for n in notes if n.startswith("init ")]:
        return f"wirkt nur beim Laden von {once[0].removeprefix('init ')}"
    return ""


def batches(chosen: list[Mutant]) -> list[list[Mutant]]:
    """Mutants to compile together: one module, no file twice, about the same number in each."""
    result = []
    for name in MODULES:
        files: dict[str, list[Mutant]] = {}
        for m in chosen:
            if m.module == name:
                files.setdefault(m.file, []).append(m)
        if files:
            groups: list[list[Mutant]] = [[] for _ in range(max(len(ms) for ms in files.values()))]
            for ms in files.values():
                for m, group in zip(ms, sorted(groups, key=len)):
                    group.append(m)
            result += groups
    return result


def compile_mutants(chosen: list[Mutant], modules: dict[str, Module]) -> dict[str, Prepared]:
    """Compiles only the changed file of every mutant, against the classes of the build.

    That is enough as long as no other file could notice the change. Constants are copied into the
    classes that use them, so those are compiled as well; for Room's queries the same text is
    changed in the code Room generated. Everything else goes through Gradle ([slow]).
    Mutants in different files are compiled together, their classes kept apart.
    """
    sources = {}
    for m in chosen:
        sources[m.id] = WORK / m.id / "src" / Path(m.file).name
        mutate(m, ROOT / m.file, sources[m.id])
    jobs = {}
    # Counter-check of the way itself: the unchanged files must give exactly Gradle's classes. Once
    # for every state of a file and of the compiler's switches.
    checked = load(MEMORY).get("geprüft", {})
    states = {m.file: state(ROOT / m.file, modules[m.module]) for m in chosen}
    for name in sorted({m.module for m in chosen}):
        files = sorted({m.file for m in chosen if m.module == name and checked.get(m.file) != states[m.file]})
        if files:
            jobs[f"original-{name}"] = unit(modules[name], "main", WORK / f"original-{name}", {f"o{i}": ROOT / f for i, f in enumerate(files)})
    groups = {f"gruppe{i}": group for i, group in enumerate(batches(chosen))}
    for name, group in groups.items():
        jobs[name] = unit(modules[group[0].module], "main", WORK / name, {m.id: sources[m.id] for m in group})
    with Compiler(modules) as compiler:
        found: dict[str, tuple[Path, set[str]] | None] = {}  # folder and changes; None: does not compile
        alone = []
        answers = compiler.run(jobs)
        for (job, _), (ok, notes) in answers.items():
            if job.startswith("original-") and (not ok or notes):
                raise Problem(f"Einzeln kompiliert kommt etwas anderes heraus als im Build ({job}: {sorted(notes)[:5]}). Log: {WORK / job / 'kotlin.log'}")
        save(MEMORY, load(MEMORY) | {"geprüft": checked | states})
        for name, group in groups.items():
            for m in group:
                ok, notes = answers[name, m.id]
                others = [n for o in group if o is not m for n in noticed(answers[name, o.id][1])]
                if ok and not any(reaches(n, sources[m.id]) for n in others):
                    found[m.id] = (WORK / name / m.id, notes)
                else:
                    alone.append(m)
        answers = compiler.run({m.id: unit(modules[m.module], "main", WORK / m.id / "main", {m.id: sources[m.id]}) for m in alone})
        for m in alone:
            ok, notes = answers[m.id, m.id]
            found[m.id] = (WORK / m.id / "main" / m.id, notes) if ok else None

        prepared = {}
        more: dict[str, Job] = {}
        expected: dict[str, tuple[str, set[str]]] = {}  # job -> mutant and what may be noticed
        for m in chosen:
            if found[m.id] is None:
                prepared[m.id] = Prepared(slow="kompiliert nicht für sich allein")
                continue
            folder, notes = found[m.id]
            seen = noticed(notes)
            if not notes:
                prepared[m.id] = Prepared(verdict=Verdict("UNGÜLTIG", by="ändert die Klassen nicht"))
            elif not seen:
                prepared[m.id] = Prepared([folder], cold(notes))
            else:
                steps = None
                if seen <= {"annotation", "metadata"} and "annotation" in seen:
                    steps = with_generated(m, sources[m.id], modules)
                elif all(n.startswith("const ") for n in seen):
                    steps = with_users(m, {n.removeprefix("const ") for n in seen}, folder, modules)
                if steps is None:
                    prepared[m.id] = Prepared(slow=f"ändert, was andere Dateien sehen: {', '.join(sorted(seen))}")
                    continue
                more.update(steps)
                expected.update({job: (m.id, seen) for job in steps})
                outs = [Path(v) / name for job in reversed(steps.values()) for k, v in job if k == "out" for name in names(job)]
                prepared[m.id] = Prepared(outs + [folder], cold(notes))
        for (job, _), (ok, notes) in compiler.run(more).items():
            mutant, seen = expected[job]
            if ok and (reason := cold(notes)):
                prepared[mutant].cold = reason
            if not ok or noticed(notes) - seen:
                prepared[mutant] = Prepared(slow=f"ändert, was andere Dateien sehen: {', '.join(sorted(noticed(notes)))}")
    return prepared


def state(file: Path, module: Module) -> str:
    """Changes with the file, the compiler, its switches and libraries, and with this way of compiling."""
    parts = [file, INFO / f"{module.name}-main.args", HELPERS / "Compile.java"]
    digest = hashlib.sha256("\n".join(module["compiler"] + [Path(p).name for p in module["mainLibrary"]]).encode())
    for part in parts:
        digest.update(part.read_bytes())
    return digest.hexdigest()[:16]


def names(job: Job) -> list[str]:
    return [v.split("\t")[1] for k, v in job if k == "src"]


def reaches(note: str, source: Path) -> bool:
    """Whether a change of another file, compiled together with [source], may have got into its classes."""
    if note.startswith("const "):
        return bool(re.search(rf"\b{re.escape(note.removeprefix('const '))}\b", source.read_text(encoding="utf-8")))
    return note.startswith("shape ")


def mutate(m: Mutant, source: Path, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(source.read_bytes().decode("utf-8").replace(m.old, m.new).encode("utf-8"))


def with_generated(m: Mutant, source: Path, modules: dict[str, Module]) -> dict[str, Job] | None:
    """The same change in the code generated from the annotation; None if it is not there exactly once."""
    generated = [Path(f) for f in modules[m.module]["mainSource"] if f.endswith(".kt") and "generated" in Path(f).parts]
    hits = [f for f in generated if f.read_text(encoding="utf-8").count(m.old) == 1]
    if len(hits) != 1:
        return None
    copy = source.parent / hits[0].name
    mutate(m, hits[0], copy)
    return {f"{m.id}-room": unit(modules[m.module], "main", WORK / m.id / "room", {"source": source, "generated": copy})}


def with_users(m: Mutant, constants: set[str], changed: Path, modules: dict[str, Module]) -> dict[str, Job] | None:
    """All files that mention the [constants] of the [changed] classes, module by module; None if that is not enough."""
    word = re.compile(r"\b(" + "|".join(map(re.escape, sorted(constants))) + r")\b")

    def users(files: list[Path]) -> dict[str, Path]:
        hits = [f for f in files if f.suffix == ".kt" and f != ROOT / m.file and word.search(f.read_text(encoding="utf-8"))]
        return {f"f{i}": f for i, f in enumerate(hits)}

    tested = [name for name in MODULES if any(t.startswith(name + ":") for t in m.tests)]
    if m.module == "core" and users(list((ROOT / "core/src/testFixtures").rglob("*.kt"))):
        return None
    steps: dict[str, Job] = {}
    first = [changed]
    kinds = [(name, "main") for name in dict.fromkeys([m.module] + tested)] + [(name, "test") for name in tested]
    for name, kind in kinds:
        files = [Path(f) for f in modules[name]["mainSource"]] if kind == "main" else list((ROOT / name / "src" / "test").rglob("*.kt"))
        if hits := users(files):
            out = WORK / m.id / f"{name}-{kind}"
            job = unit(modules[name], kind, out, hits, list(reversed(first)))
            if steps:
                job.append(("after", list(steps)[-1]))
            steps[f"{m.id}-{name}-{kind}"] = job
            first += [out / source for source in hits]
    return steps


# --- Testing ----------------------------------------------------------------------------------


@dataclass
class Step:
    """What happened with one step of a test JVM's plan (tools/mutate/Run.java)."""

    tests: list[tuple[str, str, str, int, str]] = field(default_factory=list)  # kind, class, test, milliseconds, reason
    end: str = ""  # "fertig", "unklar" or empty if the JVM did not get that far
    reason: str = ""


RUNNING: list[subprocess.Popen] = []  # the test JVMs, to end them if the run ends early


def run_jvm(name: str, module: Module, plan: list[tuple[str, ...]], folders: list[Path] = []) -> dict[str, Step]:
    """Runs [plan] in a JVM of its own, [folders] in front of the class path; the steps by id."""
    folder = WORK / "tests" / name
    (folder / "tmp").mkdir(parents=True)
    write_lines(folder / "plan.txt", ["\t".join(step) for step in plan])
    results = folder / "results.txt"
    framework = "Jupiter" if module.name == "core" else "JUnit4"
    agent = WORK / f"{framework}.jar"
    args = arg_file(folder / "java.args", JVM_ARGS + module["jvmArg"] + [
        f"-javaagent:{agent}", f"-XX:ErrorFile={LOGS / f'{name}-absturz.log'}", f"-Djava.io.tmpdir={folder / 'tmp'}",
        "-cp", os.pathsep.join([str(f) for f in folders] + module["runtime"]),
        "Run", framework, str(results), str(folder / "plan.txt")])
    with open(LOGS / f"{name}.log", "w", encoding="utf-8", newline="\n") as log:
        process = subprocess.Popen([java("java"), args], cwd=ROOT / module.name, stdout=log, stderr=subprocess.STDOUT)
        RUNNING.append(process)
        size, since = 0, time.time()
        while process.poll() is None:
            time.sleep(0.1)
            if results.is_file() and results.stat().st_size != size:
                size, since = results.stat().st_size, time.time()
            if time.time() - since > TIMEOUT_S:
                process.kill()
                process.wait()
    steps = {step[1]: Step() for step in plan}
    lines = results.read_text(encoding="utf-8").split("\n") if results.is_file() else []
    current = ""
    for row in (line.split("\t") for line in lines):
        if row[0] == "test":
            current = row[1]
            steps.setdefault(current, Step()).tests.append((row[2], row[3], row[4], int(row[5]), row[6]))
        elif row[0] in ("fertig", "unklar"):
            steps[row[1]].end, steps[row[1]].reason = row[0], row[2] if len(row) > 2 else ""
    shutil.rmtree(folder, ignore_errors=True)
    return steps


def judge(name: str, step: Step) -> Verdict | None:
    """The verdict from a step that ran to its end; None if all tests stayed green."""
    red = [t for t in step.tests if t[0] != "gruen"]
    if not red:
        return None
    kind, cls, test, _, why = red[0]
    if kind == "kaputt" or not test:
        return Verdict("UNGÜLTIG", len(step.tests), by=f"{cls}#{test}: {why}")
    return Verdict("entdeckt", len(step.tests), len(red), f"{name}:{cls}#{test}")


class Tests:
    """Counter-check and mutants, in as few JVMs as possible."""

    def __init__(self, chosen: list[Mutant], prepared: dict[str, Prepared], modules: dict[str, Module], settle):
        self.chosen, self.prepared, self.modules, self.settle = chosen, prepared, modules, settle
        self.found_by = load(FOUND_BY)
        self.seconds = load(MEMORY).get("sekunden", {})
        self.total = 0

    def step(self, kind: str, m: Mutant, module: str) -> tuple[str, ...]:
        classes = self.classes(m, module)
        by = self.found_by.get(m.id, "")
        first = by.split(":", 1)[1] if by.startswith(module + ":") and by.split(":", 1)[1].split("#")[0] in classes else ""
        folders = "|".join(str(f) for f in self.prepared[m.id].folders)
        return kind, m.id, folders, first, ",".join(classes)

    @staticmethod
    def classes(m: Mutant, module: str) -> list[str]:
        return [t.split(":", 1)[1] for t in m.tests if t.startswith(module + ":")]

    def plans(self, workers: int) -> list[tuple[str, list[tuple[str, ...]]]]:
        """Per JVM: a class unchanged, then the mutants it finds, swapped in one after the other; then the next class.

        In this order, because Robolectric keeps only a few of its environments, and a new one takes ten seconds.
        """
        weight = {}
        for t in sorted({t for m in self.chosen for t in m.tests}):
            module, cls = t.split(":", 1)
            source = next((ROOT / module / "src" / "test").rglob(cls.split("$")[0].split(".")[-1] + ".kt"))
            weight[t] = self.seconds.get(t, source.stat().st_size / 2500)
        plans = []
        for module in MODULES:
            tests = sorted((t for t in weight if t.startswith(module + ":")), key=lambda t: -weight[t])
            if not tests:
                continue
            loads = [0.0] * (min(workers, len(tests)) if module == "app" else 1)
            groups: list[list[str]] = [[] for _ in loads]
            for t in tests:
                i = loads.index(min(loads))
                loads[i] += weight[t]
                groups[i].append(t.split(":", 1)[1])
            for group in groups:
                plan: list[tuple[str, ...]] = []
                for cls in group:
                    plan.append(("gegenprobe", cls))
                    for m in self.chosen:
                        p = self.prepared[m.id]
                        if m.tests[0] == f"{module}:{cls}" and not (p.slow or p.verdict or p.cold):
                            plan.append(self.step("tauschen", m, module))
                plans.append((module, plan))
        return plans

    def warm(self, module: str, number: int, plan: list[tuple[str, ...]]) -> None:
        steps = run_jvm(f"warm-{module}{number}", self.modules[module], plan)
        # The JVM crashed or hung: the unchanged classes it did not finish once more, without any swapping.
        if left := [step for step in plan if step[0] == "gegenprobe" and not steps[step[1]].end]:
            print(f"Test-JVM warm-{module}{number} endet vorzeitig, {len(left)} Klassen der Gegenprobe noch einmal.", flush=True)
            steps |= run_jvm(f"warm-{module}{number}b", self.modules[module], left)
        for step in plan:
            done = steps[step[1]]
            if step[0] == "gegenprobe":
                bad = [f"{t[2]}: {t[4]}" for t in done.tests if t[0] != "gruen"]
                if bad or not done.tests or done.end != "fertig":
                    raise Problem(f"Gegenprobe NICHT grün: {step[1]}, {len(done.tests)} Tests, rot {bad}, {done.reason or done.end or 'nicht zu Ende gelaufen'}. Log: {LOGS / f'warm-{module}{number}.log'}")
                self.total += len(done.tests)
                self.seconds[f"{module}:{step[1]}"] = round(sum(t[3] for t in done.tests) / 1000, 1)
            else:
                m = next(m for m in self.chosen if m.id == step[1])
                verdict = judge(module, done) if done.end == "fertig" else None
                if verdict and verdict.kind == "entdeckt":
                    self.settle(m, verdict)
                else:
                    self.prepared[m.id].cold = done.reason or done.end or "Test-JVM nicht zu Ende gelaufen"

    def alone(self, m: Mutant) -> Verdict:
        """The mutant from the start in a JVM of its own; the last word if swapping was not possible or not clear."""
        ran = 0
        for module in MODULES:
            if self.classes(m, module):
                began = time.time()
                step = run_jvm(f"{m.id}-{module}", self.modules[module], [self.step("kalt", m, module)], self.prepared[m.id].folders)[m.id]
                ran += len(step.tests)
                if verdict := judge(module, step):
                    return verdict
                if step.end != "fertig":
                    return Verdict("ZEITÜBERSCHREITUNG" if time.time() - began > TIMEOUT_S else "UNGÜLTIG", ran, by=step.reason or "Test-JVM ohne vollständiges Ergebnis")
        return Verdict("UNENTDECKT", ran)

    def run(self, workers: int) -> None:
        began = time.time()
        with ThreadPoolExecutor(workers) as pool:
            plans = self.plans(workers)
            for future in as_completed([pool.submit(self.warm, module, i, plan) for i, (module, plan) in enumerate(plans)]):
                if error := future.exception():
                    pool.shutdown(wait=False, cancel_futures=True)
                    for process in RUNNING:
                        process.kill()  # the pool waits for them
                    raise error
            print(f"Gegenprobe grün: {self.total} Tests. Mit dem Tauschen der Klassen {time.time() - began:.0f} s.", flush=True)
            waiting = {}
            for m in self.chosen:
                p = self.prepared[m.id]
                if p.verdict:
                    self.settle(m, p.verdict)
                elif p.cold and not p.slow:
                    print(f"{m.id} in eigener JVM: {p.cold}", flush=True)
                    waiting[pool.submit(self.alone, m)] = m
            for future in as_completed(waiting):
                self.settle(waiting[future], future.result())
        print(f"Tests insgesamt {time.time() - began:.0f} s.", flush=True)

    def remember(self, verdicts: dict[str, Verdict]) -> None:
        self.found_by.update({i: v.by for i, v in verdicts.items() if v.kind == "entdeckt" and "#" in v.by})
        save(FOUND_BY, {m.id: self.found_by[m.id] for m in MUTANTS if m.id in self.found_by})
        save(MEMORY, load(MEMORY) | {"sekunden": self.seconds})


# --- Fitting ----------------------------------------------------------------------------------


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


def free_mb() -> int:
    if ON_WINDOWS:
        class Status(ctypes.Structure):
            _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [(n, ctypes.c_ulonglong) for n in ("total", "free", "pt", "pf", "vt", "vf", "ve")]
        status = Status(length=ctypes.sizeof(Status))
        ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
        return status.free >> 20
    text = Path("/proc/meminfo").read_text()
    return int(re.search(r"MemAvailable:\s+(\d+)", text).group(1)) >> 10


# --- Running ----------------------------------------------------------------------------------


def run(chosen: list[Mutant], workers: int | None, only_gradle: bool) -> int:
    began = time.time()
    all_tests = sorted({t for m in chosen for t in m.tests})
    verdicts: dict[str, Verdict] = {}

    def settle(m: Mutant, v: Verdict) -> None:
        verdicts[m.id] = v
        print(f"[{len(verdicts)}/{len(chosen)}] {m.id} {v.kind}: {v.red} von {v.ran} Tests rot ({v.by})", flush=True)

    def through_gradle(m: Mutant) -> None:
        if dirty(m.file):
            raise Problem(f"{m.id} geht nur über Gradle, aber {m.file} hat uncommittete Änderungen – erst committen.")
        settle(m, slow(m))
        if dirty(m.file):
            raise Problem(f"{m.file} ist nach {m.id} nicht sauber – git diff prüfen!")

    if only_gradle:
        print(f"Gegenprobe über Gradle: {len(all_tests)} Testklassen unverändert …", flush=True)
        code, found = run_with_gradle(tuple(all_tests), LOGS / "gegenprobe.log")
        total = sum(n for n, _ in found.values())
        missing = [t for t in all_tests if t.split(":", 1)[1] not in found]
        if code or not total or missing or any(b for _, b in found.values()):
            raise Problem(f"Gegenprobe NICHT grün: exit {code}, {total} Tests, ohne Ergebnis: {missing}. Log: {LOGS / 'gegenprobe.log'}")
        print(f"Gegenprobe grün: {total} Tests.", flush=True)
        for m in chosen:
            through_gradle(m)
    else:
        print("Gradle baut Haupt- und Testklassen ohne Mutant …", flush=True)
        modules = build()
        built = time.time()
        compile_helpers(modules)
        prepared = compile_mutants(chosen, modules)
        compiled = time.time()
        workers = workers or max(1, min(MAX_WORKERS, (os.cpu_count() or 2) // 2, (free_mb() - KEEP_FREE_MB) // JVM_MB))
        print(f"Build {built - began:.0f} s, {len(chosen)} Mutanten kompiliert in {compiled - built:.0f} s. Gegenprobe und Mutanten in {workers} Test-JVMs …", flush=True)
        tests = Tests(chosen, prepared, modules, settle)
        try:
            tests.run(workers)
        finally:
            for process in RUNNING:
                process.kill()
        tests.remember(verdicts)
        total = tests.total
        for m in chosen:
            if prepared[m.id].slow:
                print(f"{m.id} über Gradle ({prepared[m.id].slow}) …", flush=True)
                through_gradle(m)
        shutil.rmtree(WORK, ignore_errors=True)

    missed = [m for m in chosen if verdicts[m.id].kind != "entdeckt"]
    print(f"\nErgebnis: {len(chosen) - len(missed)}/{len(chosen)} Mutanten entdeckt (Gegenprobe {total} Tests grün) in {(time.time() - began) / 60:.1f} min.")
    for m in missed:
        v = verdicts[m.id]
        print(f"  {m.id} {v.kind}: {m.why} ({m.file}); {v.by or f'{v.ran} Tests grün'}; Log {LOGS / m.id}*.log")
    return 1 if missed else 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("ids", nargs="*", metavar="M1")
    parser.add_argument("--list", action="store_true", help="alle Mutanten zeigen")
    parser.add_argument("--check", action="store_true", help="nur prüfen, ob alle Mutanten zum Code passen (CI)")
    parser.add_argument("--gradle", action="store_true", help="jeden Mutanten einzeln über Gradle, wie bis 2026-12 (langsam, zum Nachprüfen)")
    parser.add_argument("-j", type=int, metavar="N", help="Zahl der Test-JVMs; sonst nach freiem Speicher")
    options = parser.parse_args(argv)
    if options.list:
        for m in MUTANTS:
            print(f"{m.id:4} {m.why}\n     {m.file}\n     Tests: {', '.join(t.split('.')[-1] for t in m.tests)}")
        return 0
    chosen = [m for m in MUTANTS if not options.ids or m.id in options.ids]
    if unknown := set(options.ids) - {m.id for m in MUTANTS}:
        print("Unbekannt:", ", ".join(sorted(unknown)))
        return 2
    # For the CI, in a second and without Gradle: does every mutant still fit the code? One that
    # does not stops the whole suite, and nobody runs it with every change (Review-Lauf 8).
    misfits = [problem for m in chosen if (problem := misfit(m))]
    ids = [m.id for m in MUTANTS]
    misfits += [f"{i}: Kennung doppelt vergeben." for i in sorted({i for i in ids if ids.count(i) > 1})]
    if misfits:
        print("\n".join(misfits))
        return 2
    if options.check:
        print(f"{len(chosen)} Mutanten passen zum Code.")
        return 0
    LOGS.mkdir(parents=True, exist_ok=True)
    shutil.rmtree(WORK, ignore_errors=True)
    WORK.mkdir(parents=True, exist_ok=True)
    try:
        return run(chosen, options.j, options.gradle)
    except Problem as problem:
        print(problem)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
