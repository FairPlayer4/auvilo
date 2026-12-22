# core-engine
Pfade: core/src/main/kotlin/com/avlreminder/core/usecases/**, !core/src/main/kotlin/com/avlreminder/core/usecases/SharedChanges.kt, !core/src/main/kotlin/com/avlreminder/core/usecases/Watch*.kt
Tests: core/src/test/kotlin/com/avlreminder/core/usecases/**, core/src/testFixtures/**
Doku: docs/design.md 1, 3, 4
Schaden: hoch
Testlage: gut
Zuletzt: nie
Änderungen bis: 2026-11-13 @ 6c5f006 (Lauf 6)

## Offen
- [minor] `checkPlaces` als zweiter Befehl und `Changes.planTask` von Hand (Rest E28, seit Lauf 6)

## Entschieden
- 2026-11-03: Nach „Handy aus“ klingelt der heute zuletzt begonnene Termin. *Notaus* ist nur neutral, wenn die Pause vor der Fälligkeit begann. Fristen bleiben im Notaus hart. Notaus von Hand aus klingelt sofort.
- 2026-11-05: Termin mit `firedAt`/`awaitsArrival`; Speichern verschiebt nur nie geklungene Termine; Ortsprüfung außerhalb der Transaktion.
- 2026-11-13: Verschobener, angekommener Termin wartet nach geänderter Ankunftsregel wieder auf die Ankunft; `arrivedAt` bei jeder Änderung der Ankunftsregel leeren.
- 2026-11-19: E27 (Nebenläufigkeit) abgelehnt, neu nur mit Befund. `SystemZoneClock.instant()` abgelehnt.

## Wissen
- Die Engine ist eine Fassade; Umbauten verloren schon Nebenbedingungen (Lauf 6, `rebuild`).
