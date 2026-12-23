# core-regeln
Pfade: core/src/main/kotlin/com/avlreminder/core/rules/**, !core/src/main/kotlin/com/avlreminder/core/rules/Shared.kt, !core/src/main/kotlin/com/avlreminder/core/rules/Shopping.kt, !core/src/main/kotlin/com/avlreminder/core/rules/VoiceReminders.kt
Tests: core/src/test/kotlin/com/avlreminder/core/rules/**, core/src/test/kotlin/com/avlreminder/core/scenarios/**
Doku: docs/design.md 2–10, 3.1, 6
Schaden: hoch
Testlage: gut
Zuletzt: nie
Änderungen bis: 2026-11-18 @ c095f25 (Lauf 7)

## Offen
Nichts.

## Entschieden
- 2026-11-03: Checkliste mit mehreren Uhrzeiten läuft über die Termine, ein Punkt pro Termin; das Minimum-Limit zählt Tage. Die NT2-Karte braucht kein *Minimum*.
- 2026-11-12: Eine Sitzung zählt in der Woche ihres Starts (`countedAt`); F2 über die geplante erste Prüfung, wiederholte WLAN-Meldung ist keine Ankunft; F2 `plannedCheck <= start`.
- 2026-11-12: *Teilschritt* nach aufgebrauchtem Limit ausgeblendet.

## Wissen
- Teile waren in den Läufen 1, 4, 6 und 7 dran, nie der ganze Bereich. Kover ≥ 90 %.
