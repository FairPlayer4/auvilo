# Gerätetest – Kerntests

> Ergänzt die automatischen Tests (`:core` JUnit + Kover, `:app` Robolectric/Compose).
> Hier steht nur, was **nach jedem Update** auf dem echten Gerät geprüft wird. Die
> vollständigen Listen pro Version (Tests 1–96) stehen in
> [geraetetest-archiv.md](geraetetest-archiv.md); die Nummern in Klammern verweisen dorthin.
> Neue Funktionen bekommen beim Release einen eigenen Abschnitt am Ende; was davon
> dauerhaft wichtig ist, wandert danach in die Kerntests, der Rest ins Archiv (zuletzt
> 2026-11-10: V1.3a bis V1.3b0.4 und der Wochenplan V1.3a).

## Vorbereitung
- [ ] Vorige Version mit echten Daten installiert lassen; neue mit `adb install -r`
      darüber installieren, **nie deinstallieren**.
- [ ] Build grün (alle Tests), Kevin hat die Installation freigegeben.

## A. Nach jedem Update (ca. 5 min)

| # | Test | Erwartung |
|---|---|---|
| K1 | Erster Start (20, 85) | Reminder, Verlauf, Nachweise da; bei Schema-Änderung Backup `avlreminder-v<alt>-….db` in `files/backup`; `diag.log` beginnt mit "state app start <version>" |
| K2 | Berechtigungen | kein rotes Banner auf *Heute*; im Diagnose-Log Berechtigungen ok |
| K3 | Alarme neu geplant | `adb shell dumpsys alarm` zeigt die nächsten Fälligkeiten; Widget zeigt die nächste |
| K4 | Reminder *normal*, einmalig in 3 min (2) | Vollbild + Vibration, kein Ton; „+10“ → nach 10 min erneut; danach *Erledigt* → Verlauf „Ziel“ |
| K5 | Darstellung Hell / Dunkel (15) | wirkt sofort; Alarm bleibt dunkel |

## B. Bei Änderungen am jeweiligen Bereich

| # | Bereich | Test | Erwartung |
|---|---|---|---|
| K10 | Eskalation | *streng*, gesperrt, vor und nach `loudFrom` (3, 4, 10) | Vollbild über Sperrbildschirm; Ton erst ab `loudFrom`; Runde 3 min, Pause 10 min |
| K11 | Nicht stören | DND an, dann aus (22, 23, 25) | still, *Heute* zeigt Hinweis; danach nächste Runde normal; mit Ausnahme trotzdem Alarm |
| K12 | Neustart | Handy neu starten bzw. über die Fälligkeit aus (11, 12) | Alarm kommt; Verpasstes wird sofort nachgeholt |
| K13 | Nachweis | Foto, Text, Audio; Nachweis offen lassen bzw. App verlassen (5, 29–33) | Alarm still; nach Ablauf bzw. ca. 1 min wieder da; Prüfungen greifen |
| K14 | Uhr | Reminder *normal* (26) | Aktionen auf der Uhr, verschwinden mit dem Alarm |
| K15 | Ort ohne WLAN, Vorlauf 0 | Reminder mit *Bei Ankunft*, *ab* 0 min; am Tag vor der Uhrzeit heimkommen, an einem anderen Tag zur Uhrzeit weg (42, 44) | Alarm nach der Verweildauer des Geofence; sonst „entfallen“ (Ankunft im Zeitraum: K24–K26) |
| K16 | Checkliste | Punkt abhaken, *Rest auf morgen* (49, 50, 52) | Alarm still; Rest morgen, zählt nicht als Verschieben |
| K17 | Wochenziel | Ziel erreicht, knapp (70, 71) | stille Angebote bzw. eine Stufe strenger |
| K18 | Übersicht, Vorab-Reminder | Übersicht morgens, Vorab 15 min (75, 92, 93) | stille Benachrichtigung; entfällt, wenn schon erledigt |
| K19 | Frist | Fenster, *Auf morgen*, Überfällig (87–89) | Ruhe außerhalb der Fenster; *Überfällig* auf *Heute* |
| K20 | Blocker | *Als Aufgabe planen*, Nachfrage (94, 96) | Aufgabe am Vorabend; Nachfrage ab der Schwelle |
| K21 | Zurücknehmen (7.31) | *Erledigt*, dann innerhalb 1 min *Zurücknehmen* auf *Heute* | wieder offen, klingelt in 10 min; Nachweis zählt wieder |
| K22 | Vorab verschieben (7.32) | im Vorab-Reminder „heute später“ | +30 min/+1/+2 Std ab der geplanten Zeit; zählt aufs Verschieben-Konto |

## C. Cloud-Backup
Auf dem **S24** nur dieses kleine Set (echte Daten, Eigenbetrieb). Alles, was Geräte sperrt,
löscht oder ein zweites Gerät braucht, läuft im **Emulator** mit einem eigenen Testkonto
(Kevin 2026-11-09; Backend-Review Lauf 9 R5).

| # | Wo | Test | Erwartung |
|---|---|---|---|
| C1 | S24 | Nach dem Update *Einstellungen → Cloud* | angemeldet, letzte Sicherung mit Zeit; `diag.log` nur `cloud:`-Zeilen ohne Inhalte |
| C2 | S24 | *Jetzt sichern* | „Gesichert (#n)“; die stündliche Sicherung läuft weiter |
| C3 | S24 | *Sicherung prüfen* | Vergleich je Tabelle, nur Anzahlen |
| C4 | S24 | *Wiederherstellen*, dann *Abbrechen* | nichts getauscht, `files/restore/` leer, Log `cloud: restore declined` |
| C10 | Emulator | zweites Gerät anmelden, dann *Mit Wiederherstellungsschlüssel freischalten* | erst „nicht freigeschaltet“ (sichern abgelehnt), danach freigeschaltet |
| C11 | Emulator | anderes Gerät sichert zuletzt, dann hier *Jetzt sichern* bzw. stündlich | von Hand: Rückfrage vor dem Ersetzen; automatisch: ruht mit Hinweis |
| C12 | Emulator | Fassung des anderen Geräts wiederherstellen, danach sichern | Rückfrage vor dem Ersetzen (W-7) |
| C13 | Emulator | anderes Gerät sperrt dieses | nächster Aufruf: Hinweis „gesperrt“, keine automatische Sicherung mehr |
| C14 | Emulator | mehr als 10 Reminder löschen, stündliche Sicherung abwarten | Bremse (R-2): nichts hochgeladen, Hinweis bis *Jetzt sichern* |
| C15 | Emulator mit Displaysperre (PIN), Testkonto | *Konto löschen* auf einem freigeschalteten Gerät, „löschen“ eintippen, Abfrage der Displaysperre erst abbrechen, dann noch einmal und mit der PIN bestätigen | nach dem Abbrechen „Nicht mit der Displaysperre bestätigt, nichts gelöscht“; nach der PIN Hinweis „auf dem Server gelöscht“, Cloud-Backup aus, Reminder unverändert; im Test-Client ist das Konto weg; neu anmelden richtet ein neues Konto ein |
| C16 | Emulator, Testkonto | zweites, nicht freigeschaltetes Gerät: *Konto löschen* | Dialog sagt „beantragt nur“; danach „Löschung des Kontos beantragt: Ab …“, keine Benachrichtigung auf diesem Gerät |
| C17 | Emulator, Testkonto | nach C16 auf dem freigeschalteten Gerät den stündlichen Lauf abwarten (spätestens etwa 24 h nach der letzten Antwort des Servers; die Uhr nicht vorstellen, sonst lehnt der Server die Erneuerung ab), dann *Löschung abbrechen* | Benachrichtigung „Cloud-Konto wird gelöscht“ mit Termin; nach dem Abbrechen weg, auf beiden Geräten kein Termin mehr |

| C18 | Emulator **ohne** Displaysperre, Testkonto | *Sicherung löschen* | keine Abfrage, Sicherung gelöscht; im Diagnose-Log `ohne_displaysperre` |

| C19 | Emulator, Testkonto (V1.3c3) | neu einrichten: *Im Passwortmanager speichern*, im Hinweis erst *Zurück*, dann *Speichern* | kein Speicher-Dialog von selbst; Hinweis nennt Ende-zu-Ende und den Papiercode des Passwortmanagers; *Zurück* öffnet nichts; nach dem Speichern *Fertig*, Hinweis auf den Papiercode bleibt |
| C20 | Emulator, ein Google-Konto **nicht** auf der Freigabeliste (V1.3c12) | Cloud-Backup einschalten (Dialog nennt „nur auf Einladung“), *Mit Google anmelden*, dann *Einladung per E-Mail anfragen* | Text „Das Cloud-Backup gibt es nur auf Einladung …“ mit der Kennung, kein Absturz, Phase wieder *Mit Google anmelden*; die Mail-App öffnet sich an die Kontaktadresse mit Betreff „AuViLo-Reminder: Einladung zum Cloud-Backup (Version …)“ und der Kennung im Text (fehlt der Text in der Mail-App, lässt sich die Kennung aus der Meldung kopieren). Nicht senden |

**Nie auf dem S24:** C13–C19 und *Dieses Gerät abmelden* (sperrt das Gerät beim Server).

## D. Neu seit 1.3b0.6 (nach dem ersten bestandenen Test in B einsortieren)

| # | Bereich | Test | Erwartung |
|---|---|---|---|
| K44 | Watch-App einrichten (7.14, V1.4a) | erst die Handy-App installieren, dann die Uhr (design.md 17 „Uhr als Gerät“); Watch-App auf der Uhr öffnen, Benachrichtigungen erlauben; Kachel *Sitzung* hinzufügen | ohne Sitzung zeigt die App „Als Nächstes: … · HH:mm“ oder „Heute nichts mehr“, kein „Keine Verbindung zum Handy“; die Kachel zeigt dasselbe; `diag.log` am Handy ohne Fehler zu `watch` |
| K45 | Sitzung auf der Uhr (G5, G7) | Reminder mit Sitzung fällig werden lassen, auf der Uhr *Ich starte jetzt* (in der App oder auf der Kachel); Handy weglegen, nach dem Minimum *Minimum* oder *Fertig*; dasselbe noch einmal mit *Abbruch* und *Rückgängig* | Timer läuft auf der Uhr, Zifferblatt zeigt die laufende Aktivität, die Kachel die Minuten; am Handy startet die Sitzung (laufende Benachrichtigung) und der Alarm hört auf; *Fertig* beendet sie am Handy, `diag.log` `watch action occ=… DONE → Ok`; nach *Abbruch* ist *Rückgängig* 60 s da und nimmt den Abbruch zurück. Kein doppeltes Gerät: auf der Uhr keine gespiegelte Sitzungs-Benachrichtigung |
| K46 | Nachfrage auf der Uhr (G6) | während der Sitzung auf die erste Nachfrage warten, auf der Uhr *Noch dran*; bei der nächsten nichts tun; einmal mit Kinomodus auf der Uhr | die Uhr vibriert mit eigenem Muster, die Nachfrage öffnet die Ansicht; das Handy klingelt wie bisher nach seiner Strenge; *Noch dran* auf der Uhr beendet die Nachfrage auf beiden; im Kinomodus vibriert die Uhr nicht, das Handy klingelt trotzdem. Beim letzten Reminder des Tages fehlt *Noch dran* |
| K47 | Ohne Verbindung (G9, G9b) | während einer Sitzung Bluetooth am Handy ausschalten (Uhr und Handy im selben WLAN lassen), auf der Uhr die App öffnen; nach 2 min Bluetooth wieder an | ohne Bluetooth „Keine Verbindung zum Handy – Stand HH:mm“, alle Knöpfe gesperrt, Nachfragen nur am Handy, und dann wieder als gespiegelte Benachrichtigung auf der Uhr (prüfen, wie schnell der Wechsel greift); mit Bluetooth wieder frei, Stand aktuell |
| K50 | Update mit B3d (design.md 18) | nach dem Update App öffnen, *Einstellungen → Cloud* und einen bestehenden Reminder mit Checkliste ansehen | Sicherung `avlreminder-v12-…` liegt in `filesDir/backup`, Reminder und Punkte unverändert, Alarme neu geplant, Cloud-Backup läuft weiter, kein Fehler im `diag.log` |
| K51 | Kontakte per QR (B3d-1; Zweitkonto im Test-Client) | *Einstellungen → Cloud → Teilen*; *Kontakt scannen*, Kamera erlauben, den Code des Zweitkontos vom Bildschirm scannen, Namen eingeben; den eigenen Code mit einem zweiten Gerät lesen | Fingerabdruck wie im Test-Client, Kontakt mit Schutzstufe in der Liste; ein anderer QR-Code tut nichts |
| K52 | Reminder teilen (B3d-2) | „Test Bad“ täglich in 15 min mit zwei Punkten anlegen, speichern, wieder öffnen, *Teilen* → Kontakt; im Test-Client die Freigabe lesen; dort den Titel ändern, App öffnen | Rückfrage nennt, was geteilt wird; Karte zeigt „geteilt mit …“; im Test-Client stehen Titel, Takt und Punkte; der neue Titel kommt an |
| K53 | Erledigen für beide, Handy gesperrt (B3d-2) | „Test Bad“ im Test-Client etwa 12 min vor dem Termin erledigen, Handy gesperrt liegen lassen; am nächsten Termin klingeln lassen und währenddessen im Test-Client erledigen, App öffnen | erst: kein Alarm, *Heute* zeigt „erledigt von …“ (im `diag.log` nachsehen, wann der Abgleich vor dem Termin wirklich lief); dann: Alarm verstummt beim Abgleich, der nächste Termin steht |
| K54 | Einladung annehmen und ablehnen (B3d-2) | im Test-Client zwei Freigaben für das S24-Konto anlegen, App öffnen; eine annehmen, eine ablehnen; App neu starten | Benachrichtigung und Karte mit Name und Titel; angenommen klingelt er mit eigenen Einstellungen; die abgelehnte kommt nicht wieder |
| K55 | Ohne Netz (B3d-2) | Flugmodus an, „Test Bad“ erledigen, Flugmodus aus, zwei Minuten warten; danach *Zurücknehmen* | Erledigt kommt ohne Zutun beim Test-Client an, das Zurücknehmen ebenso; der Alarm kam auch ohne Netz pünktlich |
| K56 | Update mit V1.4a3 (Schema 16) | erst Handy, dann Uhr aus demselben Stand installieren; App öffnen, einen Reminder mit Checkliste ansehen; Watch-App öffnen | Sicherung `avlreminder-v15-…` liegt in `filesDir/backup`, Checklisten und Haken unverändert, Alarme neu geplant; die Uhr zeigt nach dem Update wieder den Stand vom Handy |
| K57 | Vorrat: Auswahl und Wechsel (design.md 8.1) | „Test Doku“ täglich in 5 min, Sitzung mit Ziel-Dauer 5 min, *Vorrat* mit drei Punkten; klingeln lassen, Punkt 2 antippen, *Ich starte jetzt*; in der Sitzung zu Punkt 3 wechseln, *Punkt fertig* | es geht mit Punkt 2 weiter; *Fertig* fehlt bis zur Ziel-Dauer, dann kommt die Nachfrage; danach fragt der Alarm „Wo stehst du …“, beim nächsten Mal steht die Notiz am Punkt |
| K58 | *Ich starte in 30 min* aus der Benachrichtigung (3.1) **[P]** | bei klingelndem „Test Doku“ und bei Training die Benachrichtigung auf Handy und Uhr ansehen; am Handy *In 30 min* | drei Knöpfe am Handy lesbar, auf der Uhr alle; der Alarm verstummt, klingelt nach 30 min mit „Jetzt: …“; ein weiteres *In 30 min* zählt als Verschieben |
| K59 | Leere Liste | alle Punkte von „Test Doku“ abhaken, *Heute* ansehen; dort einen neuen Punkt eingeben | Karte „Liste leer – neue Punkte?“, kein Alarm mehr; nach dem neuen Punkt steht wieder ein Termin |
| K60 | Vorrat auf der Uhr (17.) | „Test Doku“ auf der Uhr starten, am Handy den Punkt wechseln | die Uhr startet den vorgeschlagenen Punkt und zeigt den Wechsel |
| K61 | Update mit V1.4a4 (Schema 17) | installieren, App öffnen, einen bestehenden Reminder ansehen | Sicherung `avlreminder-v16-…` liegt in `filesDir/backup`, Reminder und Verlauf unverändert, Alarme neu geplant |
| K62 | Tagesziel: still, dann Alarm (design.md 10.3) **[P]** | „Test Creme“ mit Tagesziel 3×, Abstand 15 min, erlaubte Zeit so, dass das erste Mal in etwa 20 min *spätestens* ist, Alarm 5 min vorher; Handy gesperrt liegen lassen, nicht reagieren | erst nur eine stille Benachrichtigung mit Stand und „spätestens …“, kein Wecker in der Statusleiste; 5 min vorher (wirksam höchstens der halbe Abstand) der Alarm, auf die Minute; ab *spätestens* wieder still, „heute höchstens 2“ |
| K63 | Tagesziel: Ruhephase **[P]** | „Test Creme“ mit einer Ruhephase, die in wenigen Minuten beginnt; Hinweis stehen lassen, Handy gesperrt | der Hinweis verschwindet mit Beginn der Ruhephase und kommt an ihrem Ende wieder |
| K64 | Tagesziel: Knöpfe | auf *Heute* *Jetzt gemacht*, gleich noch einmal; *Mehr* → *Schieben oder auslassen*, *Dieses Mal auslassen*; danach *Heute nicht mehr* mit Grund, dann unter *Erledigt* *Zurücknehmen* | beim zweiten Mal „Erst … her, trotzdem zählen?“; der Knopf nennt vorher, was es kostet; nach *Heute nicht mehr* steht der nächste Termin morgen, nach dem Zurücknehmen wieder heute |
| K65 | Tagesziel im Formular, ein ganzer Tag | „Test Creme“ im Formular als *Tagesziel* 3× mit 1 h Abstand anlegen; dreimal *Jetzt gemacht*, dazwischen das Display aus und nach mehr als 1 h gleich nach dem Entsperren tippen | Vorschau „Erstes Mal 08:00 bis 20:00, letztes spätestens 22:00.“; keine Frage nach dem Abstand; danach „geschafft“, Ruhe bis zum Morgen, dann still und wieder ab 0 |
| K66 | Kurze Wege (7.38 Teil 1, V1.4a5) | neuen Reminder tippen, *Zurück*, *Weiter bearbeiten*, *Speichern*; Mikrofon neben *+*, etwas sagen, *Bearbeiten*; *Einstellungen* ansehen; einen einmaligen klingeln lassen und *Verwerfen* mit Grund | Rückfrage „Ohne Speichern verlassen?“, der Text bleibt; ohne Zutun *Einmalig*; das Formular hat Titel und Zeit; Gruppen zu, bei fehlender Berechtigung offen; der Knopf sagt „kommt nicht wieder“, im Verlauf *verworfen* |
| K67 | Karten auf *Heute* (7.38 Teil 2, V1.4a6) | Reminder mit sechs Punkten für später heute: einen Punkt auf der Karte antippen, noch einmal antippen; einen fälligen auf *Heute* mit *+10 min* schieben, beim nächsten Klingeln *Erledigt*; einen fälligen mit Foto-Nachweis dort *Erledigt* | drei Punkte und „+3 weitere“; „1 von 6 erledigt“, der Punkt bleibt an seinem Platz und ist nach dem zweiten Tipp wieder offen; nach *+10 min* und *Erledigt* ist die Benachrichtigung weg, unter *Erledigt* steht *Zurücknehmen*; mit Nachweis öffnet sich gleich die Kamera |
| K68 | Stufe *deutlich* (7.39 DS1–DS3, V1.4a7) | neuen Reminder anlegen (Stufe steht auf *deutlich*), Handy sperren und liegen lassen, bei der zweiten Runde *+10 min*; einmal, während ein *normaler* klingelt | zur Uhrzeit 5 s kräftige Vibration und Banner, kein Vollbild; nach 10 min nur kurz, nach *+10 min* und nach einer Stunde wieder 5 s; der klingelnde *normale* vibriert weiter. **Kevin:** Sind 5 s zu lang oder zu kurz? |
| K69 | Signal der Uhr (7.39 UV1–UV3, V1.4a7) | je ein Reminder *locker*, *deutlich*, *normal* mit der Uhr am Arm; einen auf der Uhr erledigen, einen am Handy; einmal mit Kinomodus | die Uhr vibriert zweimal lang, 5 s und 10 s, die Kopie mit *Erledigt* und *+10 min* ist da und unterbricht das Muster nicht; nach dem Erledigen ist sofort Ruhe; im Kinomodus still |
| K48 | Watch-App mit Nachweis am Handy (G4) | Reminder mit Sitzung und Foto-Nachweis auf der Uhr starten, nach dem Minimum auf die Uhr schauen | *Fertig* und *Teilschritt* fehlen, die Uhr sagt „Fertig am Handy“; am Handy geht *Fertig* mit Foto wie bisher |
| K23 | Orte (7.29) | *Einstellungen → Orte und Berechtigungen*, zuhause im WLAN *Hier festlegen* | „Standort übernommen · WLAN „…“ übernommen“, Zugangspunkte gezählt; `diag.log` ohne WLAN-Namen und BSSIDs |
| K24 | Ankunft im Zeitraum (7.29) | Reminder 19:30 *Bei Ankunft*, ab 90 min; vor 18:00 heimkommen, dann um 18:30 ins WLAN | vor 18:00 kein Alarm (Diag „too early“); *Heute* „ab 18:00 bei Ankunft zuhause, sonst 19:30“; Alarm 5 min nach der Ankunft, wie Android sie erkennt: nach der Verbindungsmeldung oder spätestens nach der nächsten Prüfung (≤ 20 min, W1) |
| K25 | Schon da (F2) | zuhause bleiben, Zeitraum beginnt; dazwischen einmal die App neu starten | kein Alarm zu Beginn und keiner nach dem Neustart (Diag „same connection as before“); genau eine Prüfung um 18:00 im Log („place check … AT“, ohne oder mit kleinem `late=`), danach keine; Alarm um 19:30 |
| K26 | Nicht da (F1) | zur spätesten Uhrzeit weg, WLAN aus Reichweite | *entfällt* bzw. bei *trotzdem klingeln* Alarm; bei „unklar“ klingelt es |
| K27 | Sitzung starten (7.11) | Reminder mit *Sitzung mit Timer* (Nachfrage 2 min, max. 6 min); im Alarm *Ich starte jetzt* | Alarm endet; Sitzungsbildschirm mit Timer; laufende Benachrichtigung mit Timer, *Fertig*/*Abbruch*; *Heute* „läuft seit …“ |
| K28 | Nachfrage und Uhr | 2 min warten | Nachfrage als Banner, auf der Uhr mit *Noch dran / Fertig / Teilschritt / Abbruch*; *Noch dran* auf der Uhr → nächste in 2 min |
| K29 | Maximale Dauer | ohne Antwort bis 6 min | letzter Reminder im Vollbild ohne *Noch dran*; 5 min später *verpasst* im Verlauf, Benachrichtigung weg |
| K30 | Vorab starten (7.20 V2) | vor der Uhrzeit *Vorab* → *Ich starte jetzt*, nach 1 min *Fertig* | Verlauf „Sitzung …–… · 1 min“; zur Uhrzeit kein Alarm |
| K31 | Abbruch zurücknehmen | Sitzung starten, in der Benachrichtigung *Abbruch*, dann *Rückgängig* | „‹Titel› abgebrochen“ mit *Rückgängig*; danach läuft die Sitzung mit dem alten Start, Benachrichtigung „Die Sitzung läuft weiter …“ |
| K32 | Teilschritt nach Limit | Reminder mit Minimum 1×/Woche und Sitzung; Minimum einmal nutzen, dann Sitzung starten | laufende Benachrichtigung ohne *Teilschritt*; Sitzungsbildschirm sagt, dass das Minimum diese Woche aufgebraucht ist |
| K33 | Notaus beim Klingeln (Review-Lauf 5) | Test-Reminder klingeln lassen, in der App *Notaus einschalten* 1 h | Klingeln hört sofort auf; eine **stille** Benachrichtigung des Termins bleibt stehen, Antippen öffnet den Alarm |
| K34 | Formular-Entwurf (Review-Lauf 5) | Reminder bearbeiten, Titel ändern, ohne Speichern Dunkelmodus (Schnelleinstellungen) umschalten | Formular zeigt weiter den geänderten Titel; nach *Speichern* steht er in der Liste |
| K35 | Verschieben pro Woche (Z2b, V1.3c1) | Test-Reminder täglich, *Feineinstellungen*: Verschieben 1× *pro Woche*; heute vorab verschieben, morgen den Alarm öffnen | Zusammenfassung „Verschieben 1× pro Woche“; morgen ist *Verschieben* ausgegraut mit „wieder ab Mo …“ (nächster Montag) |
| K39 | Hinweis vor dem Standort-Dialog (7.28 PS13, V1.3c7) | in *Einstellungen → Orte* bzw. bei einem Reminder mit *Bei Ankunft* prüfen, dass *Standort „Immer erlauben“* in der Berechtigungsliste steht; nur wenn er fehlt: *Erteilen* antippen, *Nicht jetzt*, dann noch einmal und *Weiter* | erst der Hinweis „Standort im Hintergrund“, Android fragt nicht vorher; *Nicht jetzt* schließt ihn ohne Systemdialog; *Weiter* öffnet Androids Dialog bzw. die Seite mit *Immer erlauben*. Ist die Erlaubnis schon da (Kevins Handy), steht dort „erteilt“ und es gibt nichts zu tippen |
| K40 | Sicherungsdatei (7.28 PS14, V1.3c8) | *Einstellungen → Lokale Kopien → Exportieren …*, Passwort aus dem Passwortmanager zweimal, in *Downloads* speichern; dann *Importieren …*, erst ein falsches Passwort, dann das richtige, Rückfrage mit *Nein* beantworten | Export dauert etwa eine Sekunde, Hinweis „Gespeichert: AuViLo-Sicherung-….auvilo“; falsches Passwort: „Passwort falsch oder Datei verändert. Nichts geändert.“; richtiges: Vergleich wie bei einer Tageskopie (keine Unterschiede), *Nein* ändert nichts. Die Datei liegt danach nur in *Downloads* |
| K41 | Einstieg (7.28 PS15, V1.3c9) | nach dem Update: App öffnen; dann *Einstellungen → Hilfe → Einstieg zeigen*, alle Seiten mit *Weiter* durchgehen, auf *Probealarm* *Probealarm stellen*, Handy sperren, warten; danach noch einmal *Einstieg zeigen* und *Überspringen* | nach dem Update kein Einstieg von selbst (es gibt Reminder); Seite 2 zeigt die nötigen Berechtigungen als „erteilt“ und „Alles Nötige ist erlaubt.“; der Probealarm nennt die Uhrzeit und klingelt dann wie ein normaler Reminder (Vollbild über der Sperre), *Erledigt* beendet ihn; *Überspringen* führt zurück auf *Heute*. Den Probealarm danach unter *Reminder* löschen. *Einstellungen → Hilfe → Rückmeldung per E-Mail* öffnet Gmail mit Adresse und Betreff samt Version (nicht senden) |
| K42 | Foto-Nachweis mit Lautstärketasten (7.5 N2a, V1.3c10) | Reminder mit Foto-Nachweis fällig werden lassen, *Erledigt*, Kamera erscheint; einmal *Leiser* drücken, dann im neuen Versuch *Lauter* lang halten; dasselbe bei gesperrtem Handy über dem Sperrbildschirm; zuletzt außerhalb des Nachweises *Leiser* drücken | jeder Tastendruck gibt genau ein Foto, die Lautstärkeanzeige erscheint nicht, der Alarmton wird nicht leiser; außerhalb der Kamera ändert die Taste wie gewohnt die Lautstärke |
| K43 | Schnellerinnerung per Sprache (7.35, V1.3c11) | Widget *Sprach-Reminder* auf den Startbildschirm, antippen, beim ersten Mal das Mikrofon erlauben; „Zeit: in 2 Minuten. Name: Tee machen“ sagen, kurz warten, *Fertig*; *Anlegen*. Dann noch einmal mit „Name Wäsche“ ohne Zeit, *Nochmal*, dann *Abbrechen*; zuletzt antippen und gleich *Fertig* ohne etwas zu sagen | Muster steht auf dem Bildschirm, der Text erscheint beim Sprechen; Zusammenfassung „Tee machen, in 2 min“ mit der Angabe, welche Erkennung lief; nach *Anlegen* Hinweis „Erinnerung um …“ und der Reminder klingelt nach 2 min ohne Nachweis. Ohne Zeit: „Keine Zeit erkannt, Standard 10 min“; *Nochmal* hört wieder zu, *Abbrechen* legt nichts an. Ohne Sprechen: „Nichts verstanden.“ |
| K38 | Akku nur empfohlen (7.28 PS12, V1.3c6) | nach dem Update *Einstellungen* in der App öffnen; *Akku „Nicht eingeschränkt“* antippen; in der App-Info unter *Akku* nachsehen | die Ausnahme bleibt nach dem Update bestehen (Punkt grün, `diag.log` `batteryExempt=true`); das Antippen öffnet die App-Info von AuViLo-Reminder, nicht Androids Dialog; fehlt die Ausnahme, gibt es auf *Heute* keine Warnung |
| K37 | Wecker und Erinnerungen (7.28 PS10, V1.3c4) | direkt nach dem Update: `adb shell appops get com.avlreminder SCHEDULE_EXACT_ALARM`; falls aus, in der App über das rote Banner erlauben. Dann einen Test-Reminder in 5 min anlegen; *Einstellungen → Apps → AuViLo-Reminder → Wecker und Erinnerungen* aus, App öffnen; wieder an, App öffnen | nach dem Erlauben: kein rotes Banner, `diag.log` `exact=true`, Alarm pünktlich mit Vollbild. Aus: *Heute* zeigt „Ohne die Erlaubnis … funktioniert die App nicht richtig …“, eine Benachrichtigung „Erlaubnis … fehlt“, `diag.log` „exact alarms not allowed“. Wieder an: Banner und Benachrichtigung weg, im Log `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`, `dumpsys alarm` zeigt den Test-Reminder als Wecker |
| K36 | Konto-ID (Auskunft, V1.3c2) | *Einstellungen → Cloud-Backup*, Konto-ID lange drücken und kopieren | 32 Zeichen (hex), lässt sich markieren und kopieren |

## E. Nach dem Test
- Claude liest `adb logcat -d -s AvlDiag` und `files/diag/diag.log` (per `run-as`) und
  gleicht sie mit den Erwartungen ab. Simulationen (DND, Standort, Zeit) zurücksetzen.

## F. Selbst ausgeführte Tests (Claude)

Kevin, 2026-12-24: Die manuellen Tests sind fehleranfällig und kosten Zeit, Claude soll sie selbst
ausführen. Dafür gibt es `tools/geraet.py` (Aufruf und Regeln im Kopf des Skripts, die Abläufe
nennt `--list`) und eine eigene **Test-App** „AuViLo Test“ (`com.avlreminder.test`, Build-Variante
`geraetetest`): derselbe Code, eigene Daten, neben Kevins App installierbar, ohne Cloud-Backup.

```bash
./gradlew -q :app:assembleGeraetetest :wear:assembleGeraetetest
python -I -X utf8 tools/geraet.py start
python -I -X utf8 tools/geraet.py installieren
python -I -X utf8 tools/geraet.py K4 K57
python -I -X utf8 tools/geraet.py --gegenprobe
python -I -X utf8 tools/geraet.py stop
```

- **Emulator zuerst:** Nur dort stellt das Skript die Uhr vor, setzt eine PIN und startet neu.
  Der Emulator läuft mit `-read-only`, sein Abbild bleibt unverändert. Immer nur einer, und nicht
  neben einem Gradle-Lauf: Der Rechner ist sonst überlastet, und Abläufe werden grundlos rot.
- **Echte Geräte** (S24 und Uhr) nur für das, was sie brauchen: Uhr (K45, K46, K60, K69), Darstellung
  von Samsung, echte Kamera. Nach Kevins Go für die Sitzung, Regeln in CLAUDE.md.
- **Uhr aufs Ladegerät, Handy per USB und entsperrt:** Sonst trennt der Stromsparmodus der Uhr das
  Debugging über WLAN mitten im Lauf (2026-12-25). Das Handy hält das Skript wach, am Ende leert es
  die Test-App, damit nichts weiterklingelt.
- **Kevins App** wird dabei nur gelesen: K1 bis K3 und K56 nach dem Update, Ankunft (K24 bis K26)
  aus dem Diagnose-Log des Alltags. Welchen Stand die Uhr zuletzt bekam, steht dort in
  `shared_prefs/watch.xml` (Base64, `WatchCodec`).
- **Bei Kevin bleiben:** sprechen (K43), QR-Code scannen (K51), seine echte Sicherung (C2 bis C4),
  Lesbarkeit, Vibration und Ton beurteilen.
- Ein roter Ablauf ist erst ein Fund, wenn klar ist, dass es nicht am Werkzeug oder am Emulator
  liegt. Ein neuer Ablauf muss einmal rot gewesen sein.
- **Was die Abläufe nicht prüfen**, obwohl es in den Tabellen oben steht: K5 Lesbarkeit; K13
  Foto und Audio; K18 „entfällt, wenn schon erledigt“; K27 und K58 die Anzeige auf der Uhr; K34
  das Speichern danach; K41 „nach dem Update kein Einstieg von selbst“; K42 *Lauter* lang halten
  und die Lautstärkeanzeige; K66 das gesprochene Wort und *Bearbeiten* (der
  Emulator hört nichts).
- **Update prüfen (K61):** Vor dem Bau der neuen Version die alte `app-geraetetest.apk` beiseitelegen
  und mit `--alt <apk>` angeben; beide müssen auf diesem Rechner gebaut sein (gleiche Signatur).
- **Doze:** K62 und K63 erzwingen den Tiefschlaf (`dumpsys deviceidle force-idle`). Kurz vor einem
  Wecker lässt Android ihn nicht zu, geprüft wird er deshalb vor den stillen Wechseln.
- **K12 bricht manchmal ab** („Emulator nicht wieder da“): Der Emulator-Prozess beendet sich dann beim
  Neustart selbst (2026-12-25, 4 von 5 Läufen, Ursache offen; ohne die Test-App nicht beobachtet).
  Neu starten und K12 allein wiederholen. Danach fehlt der Emulator auch allen folgenden Abläufen,
  K12 also zuletzt.
- **Nicht gelöst:** Die Ankunft über das WLAN (K24) kam im Emulator nicht an, Ursache offen.
