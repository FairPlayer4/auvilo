# app-daten
Pfade: app/src/main/java/com/avlreminder/data/**, !app/src/main/java/com/avlreminder/data/Contacts.kt, !app/src/main/java/com/avlreminder/data/Shares.kt, !app/src/main/java/com/avlreminder/data/Shopping.kt
Tests: app/src/test/java/com/avlreminder/data/**
Doku: docs/design.md 13
Schaden: hoch
Testlage: gut
Zuletzt: 2026-11-18 @ c095f25 (Lauf 7)

## Offen
- [minor] Markierung „zählt“ als Textsuffix in `event.detail` statt eigener `EventType` (E32, seit Lauf 7)

## Entschieden
- 2026-11-03: Einstellungen kommen als JSON ins Backup; *Notaus* und `claudeAccess` bleiben auf dem Gerät.

## Wissen
- Migrationen nie automatisch fixen (`.claude/review-loop.md`).
