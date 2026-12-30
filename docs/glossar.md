# Glossar

> Die wichtigsten Begriffe der App, so wie sie heute in Oberfläche und Doku vorkommen
> (angelegt 2026-12-25). In Klammern der Name im Code, wo er hilft. Regeln im Einzelnen:
> [anforderungen.md](anforderungen.md) und [design.md](design.md).

## Grundbegriffe
| Begriff | Bedeutung |
|---|---|
| **Reminder** (`Reminder`) | Die Aufgabe mit allen Einstellungen, z. B. „Training“ |
| **Termin** (`Occurrence`, auch *Fälligkeit*) | Ein einzelnes Mal, z. B. Training am Montag 18:30. Pro Reminder ist höchstens einer offen |
| **Takt** (`Schedule`) | Wann der nächste Termin kommt: einmalig, täglich, Wochentage, nach Erledigung, bei Ankunft, Frist, Tagesziel |
| **Charakter** | *Überwindung* (kostet Kraft, mit Startklar-Fragen) oder *Dokumentation* |
| **Strenge** (auch *Stufe*) | *locker*, *deutlich*, *normal*, *streng*: wie auffällig sich der Reminder meldet. Standard ist *deutlich* |
| **Volles Signal** (`AlarmLevel.CLEAR`) | Die kräftige Vibration von *deutlich*: zur Uhrzeit, ohne Reaktion stündlich wieder |
| **Runde** | Einmal klingeln; ohne Reaktion kommt die nächste Runde |
| **Laut ab** | Uhrzeit, ab der ein strenger Reminder mit Alarmton klingelt |
| **Tagesgrenze** | Uhrzeit, ab der ein offener Termin als verpasst gilt |

## Was man mit einem Termin tun kann
| Begriff | Bedeutung |
|---|---|
| **Erledigt** | Geschafft, als *Ziel* oder *Minimum* |
| **Später** | Klingelt in ein paar Minuten wieder, ohne Limit |
| **Verschieben** | Neuer fester Zeitpunkt, zählt gegen das Limit |
| **Auslassen** | Dieser eine Termin fällt bewusst aus, mit Grund; neutral. Soll die Ausnahme sein |
| **Verwerfen** (`Schedule.single`) | Dasselbe bei einem Reminder mit nur einem Termin (einmalig, bei Ankunft, Frist): Er kommt nicht wieder. Im Verlauf *verworfen* |
| **Heute nicht mehr** | Nur beim Tagesziel: Der restliche Tag fällt aus |
| **Vorab** | Vor der Uhrzeit erledigen, starten, verschieben oder auslassen |
| **Zurücknehmen** | Ein versehentliches *Erledigt*, *Auslassen* oder *Abbruch* rückgängig machen |

## Wie ein Termin endet
| Begriff | Bedeutung | Serie |
|---|---|---|
| **Ziel** | ganz geschafft | zählt |
| **Minimum** | der kleine Umfang geschafft | zählt |
| **Ohne Nachweis** | abgeschlossen, aber der geforderte Nachweis fehlt | hält |
| **Ausgelassen** | bewusst, oder von der App (z. B. Notaus, Wochenziel erreicht) | hält |
| **Entfallen** | die Gelegenheit kam nicht (nicht am Ort) | hält |
| **Verpasst** | keine Reaktion bis zur Tagesgrenze oder zum nächsten Termin | bricht, außer mit Joker |
| **Abgebrochen** | Sitzung ohne Minimum beendet | wie verpasst |

## Weitere Begriffe
| Begriff | Bedeutung |
|---|---|
| **Nachweis** | Beleg für das Erledigen: Foto, Text, Audio |
| **Sitzung** (`RUNNING`) | Läuft nach *Ich starte jetzt*, mit Timer und Nachfragen |
| **Nachfrage** | Frage während der Sitzung, ob man noch dran ist |
| **Checkliste** | Punkte eines Reminders; nach dem letzten beginnt sie von vorn |
| **Vorrat** (`Stock`) | Checkliste, deren fertige Punkte nicht wiederkommen; bewertet wird die Zeit |
| **Wochenziel** | So oft pro Woche, Montag bis Sonntag |
| **Tagesziel** (`DayGoal`) | Mindestens so oft am Tag, mit Mindestabstand |
| **Ruhephase** | Beim Tagesziel: Zeit, in der nicht erinnert wird |
| **Luft** | Beim Tagesziel: Zeit, bis es knapp wird |
| **Frist** | Bis zu einem Datum, erinnert nur in den gewählten Fenstern |
| **Überfällig** | Frist abgelaufen, der Reminder meldet sich weiter |
| **Serie, Joker** | Erfolge in Folge; der Joker verzeiht einen Aussetzer |
| **Startklar-Fragen, Blocker** | Was hält mich ab, was fehlt noch zum Anfangen |

## „Pause“ und was es nicht ist
Kevin, 2026-12-26 („die neuen Begriffe zu "Pause" passen“), umgesetzt in V1.4a5: *pausiert* ist nur
ein einzelner Reminder, alles andere hat ein eigenes Wort.

| Was gemeint ist | Wort |
|---|---|
| Alle Alarme sind aus | **Notaus**: *Notaus einschalten*, „Notaus an bis 18:00“, *Notaus ausschalten* |
| Ein einzelner Reminder ruht | **pausiert** |
| Der Alarm schweigt, solange man den Nachweis macht | **Alarm still** für 10 min |
| Die automatische Sicherung steht | Automatisches Sichern **angehalten** |
| Schritt zum Ausruhen in einem Ablauf (7.12, noch nicht gebaut) | **Erholung** |
