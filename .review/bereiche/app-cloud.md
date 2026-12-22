# app-cloud
Pfade: app/src/main/java/com/avlreminder/cloud/**, !app/src/main/java/com/avlreminder/cloud/CloudIdentity.kt, !app/src/main/java/com/avlreminder/cloud/CloudShares.kt, !app/src/main/java/com/avlreminder/cloud/ShareCodec.kt, !app/src/main/java/com/avlreminder/cloud/TinkXwing.kt, !app/src/main/java/com/avlreminder/cloud/ContactStore.kt, !app/src/main/java/com/avlreminder/cloud/LogstandFile.kt, !app/src/main/java/com/avlreminder/cloud/OwnOperationsFile.kt, !app/src/main/java/com/avlreminder/cloud/CloudWorker.kt, !app/src/main/java/com/avlreminder/cloud/AutomaticBackup.kt
Tests: app/src/test/java/com/avlreminder/cloud/CloudBackupTest.kt, app/src/test/java/com/avlreminder/cloud/KeyFileTest.kt, app/src/test/java/com/avlreminder/cloud/BackupPayloadTest.kt, app/src/test/java/com/avlreminder/cloud/ScreenLockTest.kt, app/src/test/java/com/avlreminder/cloud/AppBackupSourceTest.kt, app/src/test/java/com/avlreminder/cloud/CloudLogTest.kt, app/src/test/java/com/avlreminder/cloud/ConnectCloudServerTest.kt
Doku: docs/cloud-entscheidungen.md, docs/design.md 16
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-11-09 (Lauf 10 des Backends)

## Offen
- [minor] Rückfrage hält den Mutex; halb gescheitertes Löschen; `cannotActOnServer`; `compareNow` (seit Backend-Lauf 10)

## Entschieden
- 2026-11-09: abgelehnte Sitzung benachrichtigt, 3-Tage-Hinweis am Konto; Worker: unbeantwortet = nein.

## Wissen
- Bis zum Umzug des Gedächtnisses führte das Backend-Repo diesen Bereich. `CloudServer`/`CloudErrors` prüft auch `schnittstelle-backup` im Backend.
