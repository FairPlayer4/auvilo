# app-teilen
Pfade: app/src/main/java/com/avlreminder/cloud/CloudIdentity.kt, app/src/main/java/com/avlreminder/cloud/CloudShares.kt, app/src/main/java/com/avlreminder/cloud/ShareCodec.kt, app/src/main/java/com/avlreminder/cloud/TinkXwing.kt, app/src/main/java/com/avlreminder/cloud/ContactStore.kt, app/src/main/java/com/avlreminder/cloud/LogstandFile.kt, app/src/main/java/com/avlreminder/cloud/OwnOperationsFile.kt, app/src/main/java/com/avlreminder/data/Contacts.kt, app/src/main/java/com/avlreminder/data/Shares.kt, app/src/main/java/com/avlreminder/ui/screens/Sharing.kt, app/src/main/java/com/avlreminder/ui/screens/ShareViews.kt, app/src/main/java/com/avlreminder/ui/QrCodes.kt, core/src/main/kotlin/com/avlreminder/core/rules/Shared.kt, core/src/main/kotlin/com/avlreminder/core/usecases/SharedChanges.kt
Tests: app/src/test/java/com/avlreminder/cloud/CloudSharesTest.kt, app/src/test/java/com/avlreminder/cloud/ShareCodecTest.kt, app/src/test/java/com/avlreminder/cloud/SharingFakes.kt, app/src/test/java/com/avlreminder/cloud/SharingStoresTest.kt, app/src/test/java/com/avlreminder/cloud/TinkXwingTest.kt, app/src/test/java/com/avlreminder/ui/ShareUiTest.kt, app/src/test/java/com/avlreminder/ui/SharingUiTest.kt, app/src/test/java/com/avlreminder/ui/QrCodesTest.kt, core/src/test/kotlin/com/avlreminder/core/rules/SharedTest.kt, core/src/test/kotlin/com/avlreminder/core/usecases/SharedEngineTest.kt, app/src/androidTest/**
Doku: docs/design.md 18, Backend docs/b3-entwurf.md
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-12-22 @ 75c0294 (Lauf 8)

## Offen
- [major] Haben beide erledigt und eine Person nimmt zurück, verschwindet auch das Erledigt der anderen: ein Feld je Termin, `ShareCodec.kt` › `operations` (seit Lauf 8, B-E5)
- [major] Uhrzeit kurz vor dem Termin geändert: Der Termin heißt auf beiden Handys verschieden, Erledigen wirkt nicht mehr für beide, vorab gesetzte Haken gehen verloren, `Shared.kt` › `closing` (seit Lauf 8, B-E5)
- [minor] Ein auf morgen verschobener Termin klingelt, obwohl die andere Person an dem Tag erledigt hat (seit Lauf 8, beschlossen: b3e-entwurf.md E-B3e-3)
- [minor] Frist verschoben und zurückverschoben gilt drüben sofort als erledigt (seit Lauf 8, B-E5)
- [minor] Mitgliederliste wird nur bei der Einladung geprüft; `number = 0` nach `PARTLY` schaltet den Rückschritt-Schutz ab (seit Lauf 8, B-E4)
- [minor] Offline-Änderung von Montag überschreibt eine von Dienstag, wenn sie später gesendet wird; design.md 18.2 verspricht anderes (seit Lauf 8)
- [minor] Mehrmals am Tag: Haken in einem hier schon geschlossenen Termin fehlen (seit Lauf 8)
- [minor] Beim ersten Teilen gehen eigene Erledigungen der letzten 60 Tage mit, `Shared.kt` › `KEEP_DAYS` (seit Lauf 8)
- [minor] Abstand über 3660 Tage: ein Abgleich startet den nächsten, nur über die Claude-Schnittstelle erreichbar (seit Lauf 8)

## Entschieden
Nichts.

## Wissen
- Nach einem Erledigt aus der Zukunft bis 1 Tag (Uhr geht vor) meldet der Abgleich `PARTLY` und kommt später darauf zurück.
