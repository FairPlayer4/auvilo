# app-alarm
Pfade: app/src/main/java/com/avlreminder/alarm/**, app/src/main/java/com/avlreminder/system/**, app/src/main/java/com/avlreminder/ui/screens/AlarmContent.kt, app/src/main/java/com/avlreminder/ui/screens/SessionContent.kt
Tests: app/src/test/java/com/avlreminder/alarm/**, app/src/test/java/com/avlreminder/system/**, app/src/test/java/com/avlreminder/ui/SessionUiTest.kt
Doku: docs/design.md 3.1, 4, 5, 11.2, 12
Schaden: hoch
Testlage: mittel
Zuletzt: 2026-11-03 (Lauf 1)
Änderungen bis: 2026-11-18 @ c095f25 (Lauf 7)

## Offen
- [minor] Folge-Benachrichtigung mit gleicher ID, Gerätetest (E26, seit Lauf 6)
- [minor] Verhalten unter Android 14 nur am Emulator belegbar (E33, seit Lauf 7)
- [minor] Abgelehnte Aktion in `ActionReceiver` und mehrere Vollbild-Alarme nur am Gerät prüfbar (seit Lauf 1)

## Entschieden
- 2026-11-19: Neustart vor dem Entsperren und kein Vollbild ohne *Wecker und Erinnerungen* sind bekannte Grenzen (design.md 12).
- 2026-11-19: Lautstärketasten nur bei mindestens halb sichtbarer Vorschau; Probealarm-Doku am Code (1–2 Minuten).
- 2026-11-13: *Teilschritt* ohne Bildschirm nur ohne Nachweis-Pflicht, wie *Erledigt*.
- 2026-11-12: *Abgebrochen* ist 60 s zurücknehmbar; Notaus lässt eine stille Benachrichtigung.

## Wissen
Nichts.
