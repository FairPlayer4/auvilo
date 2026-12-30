# Stand und nächste Schritte

Stand: 2026-12-30. Bei jedem größeren Schritt aktualisieren. Erledigtes steht in git, in
anforderungen.md Kap. 10.1 und in den Review-Berichten (`.review/runs/`), nicht hier.

## Auf dem Gerät (S24)
- **V1.4a7, Stand `74771c7`** (`versionCode` 43), gebaut am 2026-12-30, **noch nicht installiert**, für
  Handy **und Uhr**: Stufe *deutlich* als Standard und Signal der Uhr über die Watch-App (anforderungen.md
  7.39, design.md 4 und 17). Keine Migration (Schema 17); zurück auf eine ältere Version geht nicht mehr,
  sobald ein Reminder *deutlich* ist, die ältere kann den Namen nicht lesen. **Vor der Installation:**
  Diagnose-Log lesen (pünktliche Alarme seit V1.4a6, `watch nearby`). Geprüft: Mutations-Suite 159/159
  (Gegenprobe 900 Tests), alle 25 Abläufe im Emulator grün, vier davon erst in der Wiederholung (Emulator und
  Skript, nicht die App); die Uhr nur in Tests, noch nicht auf dem Gerät. **Danach am Gerät:** K68 und K69.
- **V1.4a6, Stand `6d38894`** (`versionCode` 42), nur auf dem Handy installiert am 2026-12-29 über
  V1.4a5 (USB): UX-Etappe Teil 2, *Heute* (anforderungen.md 7.38 UX7–UX9, design.md 8 und 11.1).
  Keine Migration (Schema 17). Alle 20 Alarme vorher und nachher gleich, Berechtigungen und
  Akku-Ausnahme weiter erteilt, Start ohne Fehler. Die Uhr bleibt auf V1.4a4, für sie hat sich
  nichts geändert. Vorher geprüft: CI grün, Mutations-Suite 149/149, im Emulator alle 24 Abläufe grün
  (K62 erst in der Wiederholung, vorher verdeckten Systemhinweise des Emulators die Benachrichtigung),
  K67 mit absichtlich kaputter App rot. **Offen am S24:** ein pünktlicher Alarm nach dem Update
  (Kevin meldet sich) und K67.
- **V1.4a5, Stand `2a8db56`** (`versionCode` 41), nur auf dem Handy installiert am 2026-12-26 über
  V1.4a4 (USB): UX-Etappe Teil 1, kurze Wege (anforderungen.md 7.38, 10.1; design.md 11.1). Keine
  Migration. Alle 14 Reminder-Alarme und beide Übersichten im System gestellt, Berechtigungen und
  Akku-Ausnahme weiter erteilt, Start ohne Fehler, ein Alarm danach pünktlich (`late=0s`). Die Uhr
  bleibt auf V1.4a4, für sie hat sich nichts geändert. Vorher geprüft: CI grün, Mutations-Suite
  138/138, alle 23 Abläufe im Emulator grün, Gegenproben rot wie gewollt. Am S24
  bestätigt: *Bearbeiten* nach dem Sprechen (K66, Kevin, 2026-12-29), der Rest von K66 nur im Emulator.
- **V1.4a4, Stand `338a8f0`** (`versionCode` 40), auf Handy (USB) und Uhr (WLAN) installiert am
  2026-12-25 über V1.4a3: Tagesziel (Anf. 7.37, design.md 10.3). Migration auf Schema 17, Sicherung
  `avlreminder-v16-20261225-185148.db`; alle alten Zeilen unverändert (mit der Sicherung verglichen),
  neue Spalten leer, Alarme neu geplant, Berechtigungen weiter erteilt, Start auf beiden ohne Fehler,
  Uhr in der Nähe. Damit K61 auch auf dem S24 bestanden, bis auf das Klingeln eines alten Reminders.
- **V1.4a3, Stand `f53726e`** (`versionCode` weiter 39), auf Handy und Uhr installiert am
  2026-12-25 über V1.4a3: Foto-Nachweis stürzt beim Kamerastart nicht mehr ab, Watch-App sucht das
  Handy weiter. Keine Migration. Alle 19 gestellten Alarme vorher und nachher gleich, Berechtigungen
  und Akku-Ausnahme weiter erteilt, Start ohne Fehler, Uhr in der Nähe. K42 mit der echten Kamera
  ist noch offen.
- **V1.4a3** (`versionCode` 39), am Handy installiert am 2026-12-24 über V1.4a2-teilen1 (USB):
  Checkliste als Vorrat für Sitzungen und *Ich starte in 30 / 60 min* (Anf. 7.13 C10, design.md
  8.1 und 3.1), dazu das Lesen schwieriger QR-Codes (18.4). Migration auf Schema 16, Sicherung
  `avlreminder-v15-20261224-224135.db`; alle alten Zeilen unverändert (mit der Sicherung
  verglichen), Start ohne Fehler, Alarme neu geplant, Berechtigungen und Akku-Ausnahme weiter
  erteilt. **Uhr** am selben Tag aus demselben Stand nachgezogen (über V1.4a, WLAN), Start
  ohne Fehler. **Gerätetests am 2026-12-24** (Kevin: „Scheint alles zu funktionieren“, mit
  Diagnose-Log und Datenbank abgeglichen): K56 bestanden, die Uhr startet und beendet eine
  Sitzung am Handy. K57 zum Teil: Auswahl, Wechsel, *Punkt fertig* mit dem nächsten Punkt und
  Zeit je Punkt stimmen; die leere Liste beendet die Sitzung als *Ziel*, danach ist kein Alarm
  mehr gestellt (K59 zum Teil). Der Rest von K57 bis K60 ist seit 2026-12-25 mit der Test-App bestanden
  (*Gerätetests durch Claude*, unten); offen ist nur die Anzeige der drei Knöpfe auf der Uhr (K58).
- **V1.4a2-teilen1** (`versionCode` 38), am Handy installiert am 2026-12-23 über V1.4a2 (USB):
  Teilen mit einer zweiten Person (B3d und B3e, design.md 18). Migration von Schema 12 auf 15,
  Sicherung `avlreminder-v12-20261223-183327.db`; alle alten Zeilen unverändert (mit der
  Sicherung verglichen), Start ohne Fehler, Alarme neu geplant, Berechtigungen und
  Akku-Ausnahme weiter erteilt. **Gerätetests K50–K55 am 2026-12-23 bestanden**, mit dem
  Zweitkonto im Test-Client über die Cloud: Kontakte gegenseitig, Teilen, neuer Titel,
  Einladung annehmen und ablehnen, Löschen beendet nur hier. Vom Zweitkonto erledigt: Der
  Abgleich 10 min vor dem Termin kam bei gesperrtem Handy pünktlich (19:10:01), ein
  klingelnder Alarm endete beim Öffnen der App. Im Flugmodus erledigt, kam das Erledigt nach
  30 s ohne Zutun an, das Zurücknehmen ebenso. **Offen:** der Abgleich im Tiefschlaf (das
  Handy war nur leicht im Doze, und ein anderer Alarm weckte es zur selben Zeit), ein
  fremder QR-Code beim Scannen, Teilen mit X-Wing zwischen zwei Handys (der Test-Client kann
  nur klassisch). Die Uhr übersprang diese Version.
- **V1.4a2** (`versionCode` 37), am Handy installiert am 2026-11-28 über V1.4a (Debugging
  über WLAN): einfache Einkaufsliste, vierter Tab *Einkauf* (Anf. 7.23 E0, design.md 11.7),
  dazu das Logo aus V1.4a1. Migration auf Schema 12, Sicherung
  `avlreminder-v11-20261128-204121.db`. Start ohne Fehler, Alarme neu geplant, Akku-Ausnahme
  und *Wecker und Erinnerungen* weiter erteilt, Uhr in der Nähe (`watch nearby=true`).
  Die Uhr blieb auf V1.4a (Kevin: „Uhr erst später“).
  Gerätetest K49 am 2026-11-28 bestanden (Kevin: „war erfolgreich“); `diag.log` ohne
  Artikeltexte und ohne Fehler.
- **V1.4a1** (`versionCode` 36), auf dem Handy seit V1.4a2, auf der Uhr noch nicht: nur das Logo ohne „AVL“,
  Glocke mit Haken (7.28 PS11), auf Handy und Uhr. Keine Migration. Erst das Handy, dann
  die Uhr; am Gerät prüfen: Symbol im Launcher, in den App-Infos und auf der Uhr.
- **V1.4a** (`versionCode` 35), installiert am 2026-11-21 über V1.3c11 (Handy) und neu auf
  der Galaxy Watch4 (SM-R870, Wear OS 6, API 36), beides über Debugging per WLAN. Enthält
  V1.3c12–c14. Start ohne Fehler, Alarme neu geplant, Berechtigungen weiter erteilt; die Uhr
  bekommt den Stand vom Handy (`watch nearby=true`). Watch-App für die Sitzung
  (Anf. 7.14, design.md 17), neues Modul `:wear`. Keine Migration. Am Handy ändert sich
  nur etwas, wenn die Watch-App auf der Uhr ist: Dann kommt die Sitzung nicht mehr
  zusätzlich als gespiegelte Benachrichtigung auf die Uhr. Erst die Handy-App installieren,
  dann die Uhr (adb über WLAN, design.md 17 „Uhr als Gerät“). Gerätetests K44–K48.
- **V1.3c12 bis V1.3c14** (`versionCode` 32–34), installiert mit V1.4a (Inhalt: anforderungen.md
  10.1). Am Gerät noch prüfen: *Verschieben* im Alarm zeigt dieselben Ziele wie vorher, Notaus
  „bis morgen früh“; Sicherungsdatei exportieren (erst Datei, dann Passwort; *Abbrechen* lässt
  keine Datei liegen), Probealarm im Notaus, Foto-Nachweis mit weggescrollter Kamera.
- **V1.3c11** (`versionCode` 31), installiert am 2026-11-16 über V1.3c10: Schnellerinnerung
  per Sprache, einfachste Fassung (Anf. 7.35, design.md 11.2). Keine Migration. Start ohne
  Fehler, Alarme neu geplant, Mikrofon schon erlaubt. Auf dem S24 gibt es zwei
  Erkennungsdienste: Android System Intelligence (auf dem Gerät) und Google (Standard).
  Im Alltag testen (Gerätetest K43): Trifft die Erkennung das Muster, welche Erkennung
  läuft, reicht die Pause, bevor sie ein Stück beendet?
- **V1.3c10** (`versionCode` 30), installiert am 2026-11-16 über V1.3c7: Foto-Nachweis mit
  den Lautstärketasten auslösen (7.5 N2a). Keine Migration. Start ohne Fehler, Alarme neu
  geplant, alle Berechtigungen weiter erteilt. Enthält V1.3c9 und V1.3c8:
- **V1.3c9** (`versionCode` 29), mit V1.3c8: Einstieg für
  Tester mit Probealarm, wiederholbar unter *Einstellungen → Hilfe* (7.28 PS15, playstore.md
  N3); Sicherungsdatei, Export und Import mit Passwort, ohne Fotos und Audio (7.28 PS14, N4);
  `minSdk` 34 statt 37 für Tester mit Android 14 bis 16 (Anf. 8.1).
  Keine Migration.
- **V1.3c7** (`versionCode` 27), installiert am 2026-11-15: Hinweis vor Androids
  Standort-Dialog (7.28 PS13). Keine Migration. Start ohne Fehler, Alarme neu geplant,
  Standort „Immer erlauben“ weiter erteilt (`background=true`).
- Davor V1.3c6 (`versionCode` 26), installiert am 2026-11-15: Akku-Optimierung nur empfohlen,
  ohne `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (7.28 PS12). Keine Migration. Start ohne
  Fehler, Alarme neu geplant; die Akku-Ausnahme blieb nach dem Update bestehen
  (`deviceidle whitelist`, `batteryExempt=true`).
- Davor V1.3c5 (2026-11-15): nur der Anzeigename „AuViLo-Reminder“ (7.28 PS11),
  `applicationId` unverändert.
- Davor **V1.3c4** (`versionCode` 24), installiert am 2026-11-15: V1.3c2 bis V1.3c4 (Konto
  löschen, Passwortmanager als Hauptweg, `SCHEDULE_EXACT_ALARM`). Keine Migration (Schema 11
  wie vorher). Start ohne Fehler, Alarme neu geplant; *Wecker und Erinnerungen* per
  `appops` erteilt, `exact=true`. Android hatte die Alarme auch vorher schon exakt geplant,
  weil die App von der Akku-Optimierung ausgenommen ist (`exactAllowReason=allow-listed`).
- Davor V1.3c1 (2026-11-14, mit V1.3c0; Migration auf Schema 11, Sicherung
  `avlreminder-v10-20261114-172224.db`), V1.3b3 (2026-11-13), V1.3b2 (2026-11-12),
  V1.3b1 (2026-11-11): Sitzung mit Timer und Uhr (7.11), davor 1.3b0.6 (Ankunft im Zeitraum
  mit WLAN, 7.29) und 1.3b0.5 (Cloud-Backup Schritte 1–5). Nach dem Start jeweils:
  Berechtigungen ok, Alarme neu geplant, keine Fehler im Diagnose-Log.

## Cloud-Backup
Schritte 1–5 installiert (2026-11-07 bis 11-09), seit 2026-11-11 in `develop`.
Entscheidungen: [cloud-entscheidungen.md](cloud-entscheidungen.md), Aufbau: design.md 16,
Backend: [backend.md](backend.md). **Eigenbetrieb** seit 2026-11-07: Die App sichert
Kevins echte Daten; vor dem ersten weiteren Nutzer kommt die Sicherheitsphase (Backend
`CLAUDE.md`). Ältere Fassungen holen (R-4): Backend und `protokoll` fertig
(`fassungEinspielen`), in der App fehlen die Auswahl einer Fassung und der Aufruf.

**Teilen (Backend B3):** B3a bis B3c im Backend fertig und in der Cloud getestet; X-Wing
in der App (B3b-2). **B3d** (Teilen in der App, design.md 18) ist auf `develop` fertig
gebaut: B3d-1 Identität und Kontakte per QR (2026-12-20), B3d-2 geteilter Reminder
(2026-12-22), Migrationen auf Schema 13 und 14. **B3e** (Backend `docs/b3e-entwurf.md`) ist
auch gebaut: B3e-2 Regeln und Daten (Schema 15) und B3e-3 Abgleich (beide 2026-12-23).
Installiert am 2026-12-23 (V1.4a2-teilen1). Gerätetests K50–K55 und
Cloud-Test bestanden (siehe oben). Auf `main` seit 2026-12-23 (PR #6, Mutations-Suite
98/98). Danach auf `develop`: Lesen schwieriger QR-Codes (18.4), installiert mit V1.4a3. Offen
für B4: dritte Person, Verlassen, Herabstufen in der Oberfläche, Push, Snapshots.

**Gerätetests durch Claude** (geraetetest.md F, gebaut 2026-12-24): Test-App `geraetetest` und
`tools/geraet.py`. Alle 19 Abläufe für den Emulator am 2026-12-25 grün auf dem Stand V1.4a3 mit
der Kamera-Korrektur, Gegenprobe (Alarme pausiert) rot wie gewollt. Test-App am 2026-12-25 auf Handy
und Uhr installiert (Kevins Go), beide finden sich. Dort bestanden: K27, K45 (Start, *Abbruch*,
*Rückgängig*, *Fertig* von der Uhr), K46 (Nachfrage, *Noch dran*), K60 (Vorrat, Wechsel am Handy).
Am 2026-12-26 auf dem Stand V1.4a4 erneut im Emulator: 23 Abläufe grün (alle
außer K45, K46, K60 mit der Uhr und K61), Gegenprobe rot wie gewollt.
**Fehler der Watch-App behoben am 2026-12-25:** Beim Öffnen blieb manchmal „Keine Verbindung zum
Handy“ stehen, bis man sie neu startete (Kevin). Sie suchte nur einmal, jetzt sucht sie im
Vordergrund weiter (design.md 17). Mit der Test-App auf den Geräten bestanden: zwei Kaltstarts nach
dem Leeren, Bluetooth aus und an ohne Neustart der App.

## Offen
0. **Fokus seit 2026-12-25** (Kevin, anforderungen.md Kap. 9 und 10.2): das Vorhandene besser
   machen statt neuer Funktionen. Zurzeit läuft die
   **UX-Etappe** in vier Teilen (anforderungen.md 7.38, Plan in 10.2). Grundlage vom 2026-12-26:
   Kevins Punkte, seine Nutzung in Anzahlen und ein Durchgang durch die Oberfläche im Emulator.
   Teil 1 ist installiert (V1.4a5, oben), mit *Verwerfen* und den neuen Wörtern zu „Pause“. Von Kevin zu
   bestätigen: die Vorschläge in 7.38 zu Teil 3 und 4. Teil 2 ist installiert (V1.4a6, oben). Die Abläufe
   (V1.4b) sind nur noch Kandidat. **Seit 2026-12-30 davor:** deutlicher erinnern (anforderungen.md 7.39).
   Stufe *deutlich* und Signal der Uhr sind gebaut (V1.4a7, oben), als Nächstes kommt „Ich bin wach“
   (AZ1–AZ6). Kevin probiert aus, ob 5 s passen (`Escalation.CLEAR_SIGNAL`; nur das Handy).
1. **Gerätetests, die noch offen sind** (Tests: [geraetetest.md](geraetetest.md)). Mit der
   Test-App bestanden und deshalb nicht mehr hier (2026-12-25): K23, K27, K29, K30, K34, K37, K41,
   K45, K46, K57, K59, K60. Was die Abläufe dabei auslassen, steht in geraetetest.md F.
   - **S24 im Alltag:** Ankunft K15, K24–K26 (vorher *Zuhause* in *Orte* mit WLAN neu festlegen; im
     `diag.log` keine Ankunft direkt nach „app start“, erste Prüfung pünktlich, `late=`),
     echte Kamera K42, Sprache K43, Tagesziel K62 und K63, *deutlich* K68.
   - **S24, kurz von Hand:** K31–K33, K35, K36, K38 (nur das Antippen), K39 (nur, falls die
     Erlaubnis einmal fehlt), K40.
   - **Uhr:** K28 (zeigt sie den Chronometer?), K44, K47, K48, K58 (Knöpfe auf der Uhr), K69 (Signal je Stufe).
   - **Emulator:** mit Testkonto C15–C20; ohne Vollbild-Erlaubnis ein Alarm
     (playstore-erklaerungen.md P2).
   - **Aus den Reviews:** Ein verpasster Termin und ein Notaus-Skip nehmen die Benachrichtigung
     mit; ein abgelehnter Knopf lässt sie stehen; die Morgenübersicht kommt, auch wenn die App
     kurz nach ihrer Zeit geöffnet wird; einen Punkt aus der Benachrichtigung eines klingelnden
     Vollbild-Alarms abhaken und im Vollbild den Nachweis starten: der nächste Punkt bzw.
     „Nachweis läuft“ bleibt stehen (Lauf 6, E26).
2. Offen aus V1.3c: Vorlagen mit Sitzung.
3. **Nutzung beobachten und trimmen** (7.27): Reminder werden manchmal zu streng angelegt
   und mehrfach um 10 min geschoben; Cheats bekommen später Rückfragen. Ausgezählt am
   2026-12-26 für die UX-Etappe (7.38), vor V2 noch einmal mit einer Testsession (NT4).
4. **Vorschläge in der App:** 1, 4, 5, 6, 7 und 9 sind umgesetzt (Kevin markiert sie);
   offen VS3 (7.25).
5. **Später, stört aktuell nicht:** Kevin beschreibt die Szenarien zu Checklisten mit
   mehreren Uhrzeiten (vermuteter Fehler; Code und Tests am 2026-11-11 ohne Befund, die
   Engine-Fälle laufen seit 2026-11-12 auch gegen Room, ohne Befund), Training-Alarm am
   Morgen; aus Review-Lauf 2 optional Paket `alarm` aufteilen.
6. **Versionsname** je installiertem Stand `1.3b<n>-backup<Schritt>`, `versionCode` +1.
7. **Play-Store-Release** ohne Eile, frühestens mit V2 (7.28 PS5–PS9). Branch-Regel für
   `main` setzt Kevin. Lückenliste vom 2026-11-15: [playstore.md](playstore.md). Name
   „AuViLo-Reminder“ entschieden (7.28 PS11), Anzeigename in V1.3c5, Logo ohne „AVL“ in
   V1.4a1; `applicationId` und Paket vor dem Antrag. Seit 2026-11-28 baut ein Tag `vX` auf
   `main` signiertes AAB und APK als Artefakt (`release.yml`, 7.28 PS17); vor dem ersten Tag
   richtet Kevin Upload-Schlüssel und Environment `release` ein (playstore.md B2).
8. **Vor der Sicherheitsphase** (Backend-Prüfung 2026-11-12; Liste „Vorher fertig“ in
   Backend `docs/b2b-entwurf.md`): Format v2 kommt über `client/`. *Konto löschen* und
   die Displaysperre (SE5) sind in V1.3c2 umgesetzt, A-15 neu in V1.3c3.
9. *(erledigt: Repo veröffentlicht, 2026-11-23)*
10. **Rückmeldung senden** (Anf. 7.36, 2026-11-18): Diagnose und Vorschläge auf Einladung,
    aktive Wahl, Vorschau, ehrlicher Hinweis (nicht Ende-zu-Ende, teilweise von KI
    ausgewertet), später verschlüsselt. Nur festgehalten; Stufe 1 (Vorschläge per E-Mail
    mit Vorschau) geht ohne Backend ([rueckmeldung-entwurf.md](rueckmeldung-entwurf.md)).
11. **V1.4a4 Tagesziel** (Anf. 7.37, design.md 10.3), gebaut und installiert am 2026-12-25
    (`versionCode` 40): mindestens X Mal am Tag mit Mindestabstand und Ruhephasen.
    Migration auf Schema 17, nur neue Spalten. An der Watch-App ändert sich nichts, sie bekommt nur
    dieselbe Version. Im Emulator bestanden am 2026-12-25: K61 (Update von V1.4a3 mit Migration) bis
    K65, auch im Tiefschlaf. Dabei gefunden und behoben: Nach dem Entsperren rechnete *Heute* bis zu
    30 s mit der alten Uhrzeit und fragte fälschlich nach dem Mindestabstand (design.md 11.1).
    Offen: K62 und K63 über Nacht bzw. im Alltag auf dem S24, dann der PR nach `main`.
12. **Absturz beim Foto-Nachweis behoben** (2026-12-25, installiert mit `f53726e`): Wer auslöste,
    bevor die Kamera bereit war, beendete die App mitten im Alarm. Betrifft alle Versionen bis
    V1.4a3; gefunden und nachgeprüft im Emulator, auf dem Handy nicht nachgestellt. Jetzt
    wartet der Auslöser auf die Kamera (design.md 12). Offen: K42 mit der echten Kamera.

## Beobachtungen aus der echten Nutzung
- 2026-11-28, Kevin: „Sitzung hat gut funktioniert“ (Watch-App V1.4a im Alltag).
- Ein Reminder klingelte am 2026-10-31 in Runden um 11:30 und 12:00; prüfen, ob das zur
  eingestellten Eskalation passt.
- Morgen-Übersicht steht auf 8:00; vermutlich von Kevin so eingestellt.
