# app-sprache
Pfade: app/src/main/java/com/avlreminder/voice/**, app/src/main/java/com/avlreminder/widget/VoiceWidget.kt, core/src/main/kotlin/com/avlreminder/core/rules/VoiceReminders.kt
Tests: app/src/test/java/com/avlreminder/voice/**, core/src/test/kotlin/com/avlreminder/core/rules/VoiceRemindersTest.kt
Doku: docs/anforderungen.md 7.35, docs/design.md 11.2
Schaden: mittel
Testlage: gut
Zuletzt: 2026-12-22 @ 75c0294 (Lauf 8)

## Offen
- [minor] Leere Ergebnisse statt Fehlern umgehen die Grenze für Neustarts, `VoiceSession.kt` › `onPiece` (seit Lauf 8)
- [minor] *Mikrofon erlauben* tut nach zweimaligem Ablehnen nichts (seit Lauf 8)
- [minor] Genau beim Speichern gedreht, steht *Anlegen* wieder frei da, obwohl der Reminder schon angelegt sein kann (seit Lauf 8)
- [doku] SR3 nennt „um 15 Uhr“ und 7.35 führt es als umgesetzt; der Parser kann es nicht (seit Lauf 8)

## Entschieden
Nichts.

## Wissen
Nichts.
