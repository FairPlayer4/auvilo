# Anforderungen – Archiv

> Die Entscheidungen aus [anforderungen.md](anforderungen.md) Kap. 9 bis 2026-10-31, neueste
> zuerst. Kap. 7 dort enthält immer den gültigen Stand; diese Einträge sind Historie.
> Überholte Einträge, die schon durch spätere ersetzt waren, stehen nur noch im Git-Verlauf.
> Am Ende: erledigte Abschnitte aus Kap. 7.

| Datum | Entscheidung |
|---|---|
| 2026-10-31 | Mehrmals täglich: Serie hält mit mindestens einem eingehaltenen Termin pro Tag. Wochenend-Zeiten gelten auch für die Tagesgrenze (7.25) |
| 2026-10-31 | V1.2b bestätigt wie Entwurf. UI-Feinschliff aus den ersten Vorschlägen noch vor der Testsession; mehrmals täglich und Wochenend-Zeiten nach V1.3 (7.25) |
| 2026-10-29 | Reminder-Liste: abgeschlossene Einmal-Reminder automatisch eingeklappt, Archivieren von Hand, Gruppen und Sortierung (V1.2). Einmal-Reminder mit neuer Zeit wird wieder eingeplant und eingeschaltet (Bugfix, sofort) |
| 2026-10-29 | V1.2 in drei Etappen: a Alltag (Vorschläge, Liste), b Ziele über die Zeit, c Fristen und Blocker; Vorab-Reminder (T6) in V1.2c |
| 2026-10-28 | "Verbesserung vorschlagen" in der App: von überall erreichbar, Kontext automatisch, lokal gespeichert, als Text teilbar (V1.2) |
| 2026-10-27 | Alarm verstummt, solange der Nachweis läuft (mit Frist, Standard 10 min); Text-Nachweis mit Mindestzeichen und Audio-Nachweis mit Mindestdauer, Nachweise kombinierbar – alles V1.1; Audio von der Uhr in V1.4 |
| 2026-10-27 | Spike abgeschlossen: 13/13 Alarme pünktlich, Update + Neustart überstanden, kein Problem mit Samsungs Akkumanagement. Ankunft zuhause in V1.1 erst nach Verweildauer werten (Geofence grob) |
| 2026-10-26 | Vollbild-Alarme ("normal", "streng") erscheinen nicht auf der Uhr → zusätzliche spiegelbare Benachrichtigung in V1.1 (G1b) |
| 2026-10-26 | Feste Ruhezeit (außerhalb 7–21 Uhr still) entfällt ab V1.1; stattdessen gilt "Nicht stören" des Handys. Pro Reminder "auch bei Nicht stören" für besondere Ereignisse (ersetzt die Aufsteh-Wecker-Ausnahme). Laut weiterhin ab 18 Uhr; verpasst ab Tagesgrenze, Standard 23 Uhr |
| 2026-10-26 | Verschiebe-Knöpfe pro Reminder (1–2, z. B. +10 oder +30/+60 min), V1.1; kurzes Verschieben ohne Limit, aber gezählt, nicht über die Tagesgrenze |
| 2026-10-25 | Mehrere Personen (V3) möglichst ohne Backend über lokale Synchronisation im Haushalt → ersetzt 2026-12-23 durch das Teilen über das Backend (7.18) |
| 2026-10-25 | Sensible Daten grundsätzlich nur lokal auf dem Gerät |
| 2026-10-25 | GPS-Routen erst V2/V3 – punktuelle Ortserkennung reicht vorerst → gestrichen 2026-12-25 |
| 2026-10-25 | Bewegungsdaten von Handy und Uhr als Forschungsprojekt (messen, später auswerten), V2 → gestrichen 2026-12-25 |
| 2026-10-25 | Startklar-Fragen (Ziel, Hindernisse, Startbereitschaft, erster Schritt) Pflicht bei Überwindung, änderbar mit Verlauf (V1.1); Blocker als Vorbereitungsaufgaben, Nachfragen bei wiederholtem Verschieben, "Blocker gelöst" als Minimum (V1.2) |
| 2026-10-25 | Aufsteh-Wecker zweistufig (normal, dann nicht abschaltbar bis Nachweis), V2; einfachste Variante (Schritte) als PoC früher möglich, Home-Assistant-Varianten später |
| 2026-10-25 | Haushaltsinventar (grob, "zuletzt gesehen", Import aus externer KI-Erfassung) und Einkaufsliste mit Geschäfts-Trigger, V3 – vielleicht nie; keine Anbindung an externe Listen-Apps; geteilte Liste ggf. über Home Assistant, Backend nur wenn wirklich nötig – Entscheidung in V3 → Inventar gestrichen 2026-12-25, Einkaufsliste bleibt (7.23) |
| 2026-10-25 | Reminder vorab erledigen (V1.1) und vorgezogen starten (V1.3); "vor dem Reminder erledigt" wird positiv ausgewiesen |
| 2026-10-25 | Raumerkennung über Bluetooth-Empfänger mit der Uhr als Sender, ergänzt um aktive Methoden (Bewegung, Präsenzmelder, Taster) |
| 2026-10-25 | Watch-App ist Fernbedienung und Anzeige, Logik bleibt auf dem Handy (Handy immer in der Nähe); laufende Reminder komplett über die Uhr bedienbar |
| 2026-10-25 | Leitprinzip 10: nicht ans Handy gebunden |
| 2026-10-25 | Eigene Watch-App in V1.4 – Bedienung laufender Reminder ohne Handy |
| 2026-10-25 | NFC-Kontrollpunkte nach V3 – zu unflexibel; stattdessen Raumerkennung per Bluetooth und Taster über Home Assistant, V2 (ggf. V3) → NFC gestrichen 2026-12-25 |
| 2026-10-25 | Watch: Benachrichtigungen samt Aktionen kommen bereits an – kein eigener Spike nötig |
| 2026-10-25 | Training: nur Dauer und erledigte Schritte/Sätze; Wiederholungen/Gewicht bleiben V2 |
| 2026-10-25 | Dauer wird getrackt und mit früheren Sitzungen verglichen (schnell fertig werden soll sich lohnen) |
| 2026-10-25 | Maximale Dauer pro Sitzung; danach letzter Reminder so streng wie möglich, kurze Reaktionszeit, dann nicht erfüllt – mit erledigten Teilschritten zählt das Minimum |
| 2026-10-25 | Nachfragen in Sitzungen zeitbasiert (Standard alle 10 min), Strenge der Nachfragen einstellbar |
| 2026-10-25 | Restpunkte verschieben zählt nicht gegen das Limit, wenn am Tag mindestens ein Punkt erledigt wurde |
| 2026-10-25 | Checkliste = Block: Intervall ab dem ersten erledigten Punkt, nächste Runde mit allen Punkten |
| 2026-10-25 | Checklisten mit einzeln verschiebbaren Punkten |
| 2026-10-25 | Durchführung mit Timer ("Ich starte jetzt") und Nachfrage-Muster; Abläufe für geregeltes Training, begrenzt aufs Wichtigste – keine Trainings-App |
| 2026-10-25 | Galaxy Watch vorgezogen auf V1.3, zuerst über Benachrichtigungen |
| 2026-10-25 | Alles bis einschließlich V1.3 kommt vor V2 |
| 2026-10-24 | Strenge hochgestuft: *locker* = Banner + Vibration alle 10 min, *normal* = Vollbild wie Wecker ohne Ton |
| 2026-10-18 | V1 in Etappen V1.0 / V1.1 / V1.2 → erweitert um V1.3 und V1.4 (2026-10-25), Stand in 10.1 |
| 2026-10-18 | Wochen Mo–So; Rettungs-Erinnerung am Wochenende; Joker 1/Woche (täglich) bzw. 1/Monat (wöchentlich) |
| 2026-10-18 | Besprechungen: Schnellknopf statt Kalenderabgleich |
| 2026-10-18 | Widget für Ein-Klick-Erstellung; Strenge-Vorlagen in V1 (Startwerte siehe 7.9) |
| 2026-10-18 | Dokumentation per Freitext + Audio; Zahlenwerte später |
| 2026-10-18 | Auslassen zählt neutral; Serie hält bei Minimum; ein Aussetzer pro Woche/Monat erlaubt |
| 2026-10-18 | Reminder kennen Ausführungsfenster; Fristen erinnern häufig, "auf morgen" möglich |
| 2026-10-18 | Wiederkehrendes standardmäßig ab letzter Erledigung, kalendarisch optional |
| 2026-10-18 | Training: Tagesangebot (Ankunft / 19 Uhr / sonst entfällt) + Wochenziel 3–4×, nie eine Woche ohne → Zeitraum ab 2026-11-04 (7.29) |
| 2026-10-18 | Eskalation = Vollbild oder wiederholte Benachrichtigung bis Reaktion; **7–21 Uhr sichtbar** (Vollbild + Vibration), **18–21 Uhr laut** → ersetzt durch „Nicht stören“ und Tagesgrenze (2026-10-26) und *laut ab* (7.3) |
| 2026-10-18 | Übersicht morgens und abends (einstellbar), inkl. Rückblick |
| 2026-10-18 | Motivations-Audio nur auf Klick |
| 2026-10-18 | Motivation über Statistik, Serien, Fortschritt (Woche/Monat/Jahr/gesamt); keine Belohnungssysteme |
| 2026-10-18 | Nachweisart pro Reminder; fehlender Nachweis = "nicht erfolgreich" → präzisiert 2026-11-05 (7.5) |
| 2026-10-18 | Minimum entscheidet der Nutzer; Limits für Minimum und Verschieben pro Reminder |
| 2026-10-18 | Feste, flexible und ortsbasierte Reminder in V1 |
| 2026-10-18 | KI später: teils lokal, teils über Backend |
| 2026-10-18 | Positive Verstärkung vor negativer; negative nur taktisch und begrenzt |
| 2026-10-18 | Nur Android 17 (API 37), Zielgerät S24 Ultra, nur Privatgeräte |
| 2026-10-18 | V1 lokal, nur ein Nutzer, Sideload |

## 7.34 Repo veröffentlichen (2026-11-14, erledigt 2026-11-23)
Kevin will das App-Repo `FairPlayer4/avlreminder` und das Backend-Repo in den nächsten
Wochen öffentlich machen. Prüfung vom 2026-11-14 (Arbeitsbaum, alle 226 Commits auf allen
Branches, CI): **keine Secrets** (keine Schlüssel, Tokens, Keystores, Passwörter; gelöschte
Dateien ohne echte BSSIDs oder Koordinaten). Das einzige CI-Secret `BACKEND_DEPLOY_KEY`
bleibt auch im öffentlichen Repo verborgen und geht nicht an PRs aus Forks.

Was vorher zu tun ist, in dieser Reihenfolge (Vorschlag, noch nicht entschieden):
- OV1 **Server absichern:** Laut Backend kann jedes Google-Konto ein Konto anlegen. Mit
  der öffentlichen Server-URL und Web-Client-ID (`CloudConfig.kt`, beide kein Secret)
  könnten Fremde sichern: Kosten bis zum Kill-Switch, danach ist Kevins Backup gesperrt,
  und fremde Daten lägen ohne Datenschutzerklärung (PS3) auf dem Server. Gehört zur
  Sicherheitsphase ([backend.md](backend.md)). Präzisiert 2026-11-14:
  - **Zugang nur nach Freigabe** (Backend ID7): Der Server nimmt nur Google-Konten an,
    deren Kennung (HMAC aus Pfeffer und `sub`, bleibt über *Konto löschen* hinweg gleich)
    auf einer Liste steht; leer heißt niemand. Sonst legt er nichts an und antwortet mit
    der Kennung. Die App zeigt dann „Zugang nicht freigegeben. Schick diesen Code an den
    Betreiber: …“, Kevin trägt ihn ein. Wer mehr will, betreibt einen eigenen Server.
    **Umgesetzt und deployt 2026-11-14** (Backend PR #25; App: Fehlertext mit Kennung,
    markierbar zum Kopieren; ein später entzogener Zugang beendet die Sitzung wie eine
    abgelehnte Anmeldung und meldet sich sofort).
  - **Konfigurierbarer Server:** URL und Web-Client-ID als Gradle-Property bzw. aus
    `local.properties`; ohne Wert ist das Cloud-Backup im Build ausgeblendet, fremde
    Builds treffen nicht Kevins Server. **Umgesetzt 2026-11-14** (`avlCloudServerUrl`,
    `avlCloudWebClientId`; Einrichtung in cloud-entscheidungen.md): ohne Werte keine
    Cloud-Einstellungen, die stündliche Sicherung stoppt, der Build warnt.
  - **Kosten bei Angriffen** (Backend ID8): Die Adresse gilt nicht als Geheimnis, sie
    bleibt auch nach dem Zurücksetzen der Sicherheitsphase gleich (gleiches Projekt).
    Geschützt wird über Grenzen: signierte Sitzungs-Token, damit gefälschte kein
    Firestore-Lesen kosten, und ein Alarm auf die Anfragezahl, der den Kill-Switch
    direkt auslöst, statt auf die verzögerten Budgetdaten zu warten. **Umgesetzt und
    deployt 2026-11-14** (Kill-Switch ab mehr als 10.000 Anfragen je Stunde).
- OV2 **Echte Testdaten nicht veröffentlichen:** In `testdata/real-*.json` sind Texte
  ersetzt und Orte verschoben, aber die Zeiten echt; öffentlich verraten sie Kevins
  Tagesablauf (z. B. Ankunft zuhause). Die Dateien bleiben lokal (`.gitignore`);
  `RealDataTest` überspringt sich ohne Datei. **Umgesetzt 2026-11-14**; in den alten
  Commits steht die Datei weiter, deshalb OV5.
- OV3 **Lizenz** (`LICENSE`) wählen; ohne sie darf niemand den Code verwenden.
  **Entschieden 2026-11-14: Apache-2.0** für App und Backend (freizügig mit Patentklausel;
  GPL verträgt sich schlecht mit den proprietären Play-Services-Bibliotheken der App).
  `LICENSE` und Hinweis im README in beiden Repos.
- OV4 **Backend:** Muss nicht öffentlich werden, aber ohne `client/` und `proto/` kann
  niemand außer Kevin die App bauen (Composite Build, cloud-entscheidungen.md A-2), und
  PR-Builds aus Forks scheitern am Deploy-Key. Empfehlung: das Backend-Repo nach eigener
  Prüfung mit veröffentlichen (die Verschlüsselung aus `client/protokoll` steckt ohnehin in
  der APK, „der Server sieht keine Inhalte“ wird erst so überprüfbar); danach Deploy-Key
  und Secret löschen. Alternative: nur `client/` und `proto/` in ein eigenes öffentliches
  Repo. Zugleich die Neuentscheidung zu A-2. **Obsolet 2026-11-14:** Das Backend wird
  ganz mit veröffentlicht; Deploy-Key und Secret danach löschen bleibt (OV6/OV7).
- OV5 **Historie bereinigen statt verwerfen:** 45 Commits vom 18. bis 31.10. tragen Kevins
  Arbeits-Adresse; falls diese Anfänge auf dem Firmenrechner entstanden
  sind, vorher klären, ob der Arbeitgeber Rechte daran haben könnte (§ 69b UrhG).
  **Geklärt (Kevin, 2026-11-23):** rein privates Projekt, mit dem Arbeitgeber ist
  abgesprochen, dass er keine Rechte daran hat; gewechselt wurde nur auf den privaten
  Rechner (Admin, Docker). Mit
  `git filter-repo` die Autoren per `--mailmap` auf die GitHub-noreply-Adresse setzen und
  `testdata/real-*` aus allen Commits entfernen; Commits und Nachrichten bleiben. Das
  Ergebnis in ein **neues** GitHub-Repo pushen, nicht per Force-Push ins alte: GitHub hält
  alte Commits über `refs/pull/*` erreichbar. Das alte Repo bleibt privat als Archiv (mit
  PRs und CI-Läufen). Kurz vor der Veröffentlichung, danach alle Klone und Worktrees neu.
  **Kevin, 2026-11-14:** nur bei Bedarf, kurz vorher prüfen. Stand der Prüfung vom
  2026-11-14: Für die **App** ist er gegeben (90 Autor-/Committer-Einträge mit der
  Arbeits-Adresse, ein Commit mit `testdata/real-*.json`, ältere Doku-Stände mit einem
  echten Reminder-Titel und Benutzerpfaden). Das **Backend** braucht ihn nicht: nur die
  Gmail-Adresse und GitHub-Adressen, keine Testdaten, kein Rechnungskonto in der Historie.
  Die Mailmap setzt die Arbeits-Adresse auf die Gmail-Adresse (nicht noreply, siehe OV7).
  **Neue Repos (Vorschlag 2026-11-23):** beide neu als `FairPlayer4/auvilo` und
  `FairPlayer4/auvilo-backend`, erst privat; das Backend ohne Umschreiben. Umstellung,
  OV6, OV7 und Veröffentlichen an einem Tag (sonst Nachtragen von Commits und wieder ein
  Deploy-Key). Lokale Ordner, GCP-Projekt, Zweck-Labels und `applicationId` bleiben.
  **Probelauf 2026-11-23** (Skript, Mailmap und Ersetzungen in `E:\src\umzug-auvilo`,
  außerhalb der Repos): frischer Klon, Mailmap, `testdata/real-*` entfernt, Benutzerpfade
  durch `%USERPROFILE%` und die Arbeits-Domain ersetzt, in Inhalten und Nachrichten.
  Ergebnis: 288 Commits (vorher 289, der fehlende ist der Dependabot-Branch), nur noch
  Gmail- und GitHub-Adressen, keine Treffer für Arbeits-Domain, Benutzerpfad und
  `testdata/real-*` (Gegenprobe am alten Klon: 90, 27, 3); Spitzen von `main` und `develop`
  gleich bis auf zwei Zeilen hier, die diese Werte nannten (seitdem umformuliert, damit
  die Bäume identisch werden); gitleaks 8.30.1 ohne Funde (Gegenprobe mit einem
  Test-Schlüssel schlägt an). Der echte Reminder-Titel (einziger in der Historie, aus
  `stand.md`) wird über `privat.txt` im selben Ordner ersetzt (`PRIVAT=…`): vorher 9 Treffer,
  danach 0. **Umgestellt 2026-11-23:** derselbe Lauf auf dem Stand von GitHub, gitleaks ohne
  Funde, gepusht nach `FairPlayer4/auvilo` (`main` weicht an der Spitze nur in den zwei
  umformulierten Zeilen ab, `develop` ist gleich); der lokale Klon zeigt auf das neue
  Repo, alte Objekte sind entfernt.
- OV6 **CI** (erst kurz vorher): wieder bei PRs bauen (für öffentliche Repos kostenlos, Kap. 9, 2026-11-13);
  „Require approval for fork PR workflows“ lassen. **Umgesetzt 2026-11-23** in beiden Repos
  (`main`, `develop`, PRs; Backend ohne Deploy-Key).
- OV7 **GitHub-Einstellungen** (erst kurz vorher): Secret Scanning mit Push Protection,
  Dependabot-Alerts, Branch-Schutz für `main`. **Keine noreply-Adresse** (Kevin,
  2026-11-14): `kevin.bartik@gmail.com` wird eine rein geschäftliche, öffentliche Adresse
  und steht schon in fast allen Commits. „Keep my email addresses private“ bleibt aus,
  sonst blockt GitHub Pushes mit dieser Adresse.
  **Umgesetzt 2026-11-23** in beiden Repos (nach dem Umschalten auf öffentlich): Secret
  Scanning mit Push Protection, Dependabot-Alerts, Actions nur mit auf Commit-SHA
  festgelegten Actions (`sha_pinning_required`), Fork-PRs erst nach Freigabe für alle
  Externen. Regeln: `main` nur per PR (0 Freigaben, kein Force-Push, nicht löschbar),
  `develop` ohne Force-Push und nicht löschbar; keine Ausnahmen, auch nicht für Kevin.
  Gegenprobe: ein direkter Push auf `main` wird abgelehnt (GH013). Keine Pflicht-Checks:
  Reine Doku-PRs starten wegen `paths-ignore` keine CI und blieben sonst hängen.
  Probe-Läufe danach grün: App-Build auf `develop` (Backend ohne Deploy-Key), Backend-CI auf
  `develop`, Deploy von Hand aus `auvilo-backend`.
  Alte Repos am selben Tag aufgeräumt: Deploy-Key und Secret `BACKEND_DEPLOY_KEY` gelöscht,
  `avlreminder` und `avlreminder-backend` archiviert (privat, schreibgeschützt).
- OV8 **Durchsehen (optional):** `CLAUDE.md`, `docs/` und `.review/` nennen durchgehend
  Kevin, sein Handy und seinen Benutzerpfad; heikle Lebensdetails stehen nicht drin. Mit dem
  Repo werden auch alte CI-Logs und Artefakte (Debug-APK, 14 Tage) und die PR-Texte
  öffentlich, beim neuen Repo aus OV5 nicht. **Bereinigt 2026-11-14:** Benutzerpfade
  durch `%USERPROFILE%` ersetzt, der echte Reminder-Titel in `stand.md` entfernt; Kevin,
  das S24 und Testtitel bleiben (kein Geheimnis). Das Backend war schon sauber. Ältere
  Stände stehen in der Historie, das deckt OV5 ab.

Reihenfolge (Kevin, 2026-11-14): OV2, OV3, OV8 jetzt in App und Backend; OV1 Rest
(konfigurierbarer Server) vorher, erledigt; OV5 kurz vorher prüfen (für die App nötig); OV6, OV7
kurz davor.
