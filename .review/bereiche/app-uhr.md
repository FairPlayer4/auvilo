# app-uhr
Pfade: wear/src/main/**, app/src/main/java/com/avlreminder/watch/**, core/src/main/kotlin/com/avlreminder/core/usecases/Watch*.kt
Tests: wear/src/test/**, app/src/test/java/com/avlreminder/watch/**, core/src/test/kotlin/com/avlreminder/core/usecases/Watch*.kt
Doku: docs/anforderungen.md 7.14, docs/design.md 17
Schaden: mittel
Testlage: gut
Zuletzt: 2026-12-22 @ 75c0294 (Lauf 8)

## Offen
- [minor] „Als Nächstes“ nennt keinen Tag, ein Termin in vier Tagen sieht aus wie heute, `WatchScreen.kt` › `next` (seit Lauf 8)
- [minor] Nach *Fertig* oder *Teilschritt* auf der Uhr gibt es kein *Rückgängig*, `WatchCommandService.kt` › `act` (seit Lauf 8, Frage 6)
- [minor] Eine Nachfrage bleibt stehen, wenn die Verbindung beim Beantworten am Handy weg war, `WatchSync.kt` › `ended` (seit Lauf 8)
- [minor] „Keine Verbindung“ bleibt nach dem Wiederverbinden stehen, `WatchRoute.kt` (seit Lauf 8)
- [test] `WatchCodecTest` hält nur die Bytes von `WatchResult` fest (seit Lauf 8)

## Entschieden
Nichts.

## Wissen
Nichts.
