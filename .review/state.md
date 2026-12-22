# Review-Gedächtnis
Letzter Lauf: 2026-12-22 @ 75c0294   Laufzähler: 8
Ausgangsbranch: develop
Letztes Architektur-Review: Lauf 5

## Vorgemerkt
- Änderungen seit Lauf 7 ungeprüft: `app-cloud`, `app-cloud-automatik`, `bau-ci`.
- `core-engine`, `core-regeln` und `core-modell` seit Lauf 7 nur an den Berührungspunkten gelesen.
- `app-teilen` erneut, sobald das Format des Teilens geändert ist (Backend B-E5).

## Beabsichtigte Architektur
Vom Entwickler bestätigt am 2026-11-03, angepasst am 2026-11-09 (Wahrheit, Zeit, Fassade) und am 2026-11-12 (Gerätezustand, Zeit in `:app`, Effekte).

- **Schichten:** `:core` ist reines Kotlin (model, rules, ports, usecases) und kennt kein Android. `:app` ist Android (ui, alarm, data, location, system, widget, claude) und hängt von `:core` ab, nie umgekehrt. Regeln gehören nach `:core`, `:app` setzt sie nur um.
- **Änderungen:** Alle Änderungen an Remindern und Fälligkeiten laufen über `ReminderEngine`, auch aus UI, Receivern, Benachrichtigungen und der Claude-Schnittstelle. Die Engine ist eine Fassade mit internen Teilen (`Scheduler` mit `Arrivals` und `SessionTimer`, `AlarmViews`, `Changes`).
- **Wahrheit:** Die Room-DB und die Einstellungen im DataStore (die mit ins Backup gehen) sind die Wahrheit. Alarme, Geofences, Übersicht und Vorab-Reminder werden daraus abgeleitet und per `sync` neu aufgebaut. Gerätezustand, der nicht ins Backup geht (Cloud-Status, WLAN-Entprellung, Schlüsseldateien, *Notaus*, `claudeAccess`), ist eine eigene Kategorie.
- **Effekte:** Ein Befehl der Engine plant, klingelt und beendet über `EngineContext`, erst nach dem Speichern.
- **Zeit und Container:** In `:core` kommt Zeit nur über `Clock`; in `:app` gilt das für jede Zeit, nach der die App etwas entscheidet (`graph.clock`), Log-Stempel und Dateinamen ausgenommen. Keine DI-Bibliothek, nur `AppGraph`. Engine-Aufrufe laufen nacheinander über `withEngine`.
- **Vertrauensgrenzen:**
  - adb-Provider `com.avlreminder.claude`: `DUMP`, nur im Debug-Build, Schalter in der App.
  - Exportierte Receiver und PendingIntents.
  - Migrationen (Datenverlust), mit Backup vor jeder Migration.
  - Private Inhalte (Nachweise, Positionen) dürfen nicht ins Log.

## Trends
| Muster | beobachtet in Lauf | Riegel | wirkt? |
|---|---|---|---|
| Regeln entstehen in `:app` statt in `:core` | 1, 2, 5, 6, 7, 8 | `TimeRuleTest`, Abnahmeregel in CLAUDE.md (V1.3c14) | weitgehend, in Lauf 8 nur beim Teilen (Backend B-E4) |
| Android-Schicht dünn getestet | 1, 2, 4, 5, 6, 7, 8 | Abnahmeregel „Test durch die echte Komponente“, `tools/mutate.py` (V1.3c14) | teils, bei der Sprache nicht befolgt |
| Zeit in `:app` uneinheitlich | 4, 5 | `ClockRuleTest`, `AppGraph.clock` | ja, in Lauf 6 und 7 ausgeblieben |
| Doku läuft dem Code hinterher | 3, 4, 8 | „Etappe erst fertig, wenn eingearbeitet“, `DocQuoteTest` | teils, in Lauf 8 nur SR3 |
| Doppeltes Tippen löst den Befehl zweimal aus | 6, 7, 8 | `rememberBusy`, `BusyTest`, Mutanten M5 und M68 | teils, bei der Sprache nicht benutzt |
| Umbauten verlieren Nebenbedingungen | 6 | – | – |

## Empfehlungen
| Nr. | seit Lauf | Empfehlung | Aufwand | Stand |
|---|---|---|---|---|
| E26 | 6 | Folge-Benachrichtigung mit gleicher ID am Gerät prüfen | klein | Gerätetest (geraetetest.md), erst bei Befund eigene IDs |
| E29 | 7 | Format der Sicherungsdatei mit festem Testvektor festnageln | klein | Frage 7 im Backend |
| E32 | 7 | Eigener `EventType` statt Textsuffix `COUNTED` | klein | mit der nächsten Schema-Änderung |
| E33 | 7 | Gerätetest auf Android 14 vor dem Play-Store-Release | mittel | geraetetest.md |
| E34 | 7 | Standort-Hinweis im Ablauf, mit dem Video P5 | klein | playstore.md |

## Offene Fragen an den Entwickler
Die Fragen aus Lauf 8 (Verbund) stehen in `../avlreminder-backend/.review/state.md`. Sonst:
Keine. Kleine offene Unklarheiten stehen in anforderungen.md Kap. 11.

## Getroffene Entscheidungen
- 2026-11-03: `.review/` liegt im Repository; das Architekturbild ist bestätigt.
- 2026-11-03: Titel im Diagnose-Log sind in der Entwicklungsphase erlaubt; vor einem offiziellen Release wird das ausgebaut.
- 2026-11-19: Eine Empfehlung ist höchstens zwei Läufe offen, dann Etappe oder abgelehnt. Ein Trend bekommt ab der dritten Beobachtung einen Test, der von selbst rot wird.
- 2026-11-19: `state.md` führt je Lauf Mutations-Suite entdeckt/gesamt und die Stellen in `TimeRuleTest` (`.claude/review-loop.md`).

## Kennzahlen
| Lauf | Einheiten | Funde ab minor | abgelehnt/widerlegt | Mutanten unentdeckt | offene Empfehlungen |
|---|---|---|---|---|---|
| 7 | 4 | – | 0 | 0 von 3 | 11 |
| 8 (Verbund) | 4 | rund 25 | 0, 5 herabgestuft | 0 von 71 | 5 |

Mutations-Suite und Zeitrechnung in `:app` (`TimeRuleTest`):
| Stand | Suite entdeckt/gesamt | Zeitrechnung |
|---|---|---|
| Lauf 7 | – | 33 Stellen in 17 Dateien |
| V1.3c14 (2026-11-19) | 15/15 | 23 in 14 |
| Lauf 8 (2026-12-22) | 71/71 | 24 in 15 |
