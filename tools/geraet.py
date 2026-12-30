"""Gerätetests durch Claude (docs/geraetetest.md F): die Test-App per adb bedienen und prüfen.

Aufruf (Git Bash, aus dem Repo):
    python -I -X utf8 tools/geraet.py --list
    python -I -X utf8 tools/geraet.py start            # Emulator, Abbild bleibt unverändert
    python -I -X utf8 tools/geraet.py installieren     # Test-App aus app/build/outputs
    python -I -X utf8 tools/geraet.py K57 K58          # Abläufe; ohne Nummern alle
    python -I -X utf8 tools/geraet.py --gegenprobe     # Alarme pausiert: K4 muss rot werden
    python -I -X utf8 tools/geraet.py stop
    python -I -X utf8 tools/geraet.py --serial <Handy> --uhr <Uhr> installieren
    python -I -X utf8 tools/geraet.py --serial <Handy> K27                 # nur nach Kevins Go
    python -I -X utf8 tools/geraet.py --serial <Handy> --uhr <Uhr> K45 K60 # ebenso, Handy entsperrt

Bedient wird ausschließlich die Test-App `com.avlreminder.test` ("AuViLo Test"). Kevins App fasst
dieses Skript nicht an. Uhrzeit, PIN und Neustart ändert es nur im Emulator; auf einem echten
Gerät werden solche Abläufe übersprungen. Jeder Ablauf beginnt mit leeren Daten der Test-App.

Neuer Ablauf: Funktion mit @ablauf("K99", "worum es geht"), Prüfungen mit g.pruefe(Text, Bedingung).
Texte werden genau verglichen; "Punkt fertig" trifft also nicht "Punkt fertig – womit weiter?".
Die Uhr nie über einen Alarm hinwegstellen, sondern kurz davor (g.vor_termin): sonst plant die App
bei TIME_SET neu.
"""
from __future__ import annotations

import argparse
import base64
import json
import re
import struct
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PAKET = "com.avlreminder.test"
KLASSEN = "com.avlreminder"
AVD, PORT = "Pixel_API37", 5590  # nicht 5554/5580: Dort starten andere Sessions ihren Emulator
APK = ROOT / "app/build/outputs/apk/geraetetest/app-geraetetest.apk"
UHR_APK = ROOT / "wear/build/outputs/apk/geraetetest/wear-geraetetest.apk"
PIN = "1234"  # nur im Emulator
BEGINN = datetime(2026, 12, 28, 10, 0)  # ein Montag, weit weg von der Tagesgrenze
RECHTE = ["POST_NOTIFICATIONS", "CAMERA", "RECORD_AUDIO", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION"]

ABLAEUFE: dict[str, tuple[str, bool, object]] = {}


def ablauf(nummer: str, titel: str, nur_emulator: bool = True):
    def merken(f):
        ABLAEUFE[nummer] = (titel, nur_emulator, f)
        return f
    return merken


class Abbruch(Exception):
    """Ein Ablauf kann nicht weiter: Ein Element fehlt oder die Schnittstelle lehnt ab."""


def einstellungen(werte: dict[str, int | str]) -> bytes:
    """Die DataStore-Datei der App (PreferenceMap als Protobuf); große Zahlen sind long."""
    def varint(n: int) -> bytes:
        out = b""
        while True:
            n, rest = n >> 7, n & 0x7F
            out += bytes([rest | (0x80 if n else 0)])
            if not n:
                return out

    def feld(nummer: int, daten: bytes) -> bytes:
        return varint(nummer << 3 | 2) + varint(len(daten)) + daten

    out = b""
    for name, wert in werte.items():
        if isinstance(wert, str):
            inhalt = feld(5, wert.encode())
        else:
            inhalt = varint((4 if wert >= 2**31 else 3) << 3) + varint(wert)
        out += feld(1, feld(1, name.encode()) + feld(2, inhalt))
    return out


def eben(text: str) -> str:
    return " ".join(text.split())


class Geraet:
    def __init__(self, serial: str, pausiert: bool = False):
        self.serial = serial
        self.pausiert = pausiert
        self.uhr: Geraet | None = None
        self.alt: str | None = None
        self.funk = "_adb-tls-connect" in serial
        self.start = time.time()
        self.fehler: list[str] = []
        self.geprueft = 0
        self.emulator = serial.startswith("emulator-") and "1" in self.sh("getprop ro.boot.qemu; getprop ro.kernel.qemu")

    # -- adb ------------------------------------------------------------------------------------
    def adb(self, *a: str, t: float = 20, roh: bool = False):
        r = subprocess.run(["adb", "-s", self.serial, *a], capture_output=True, timeout=t)
        return r.stdout if roh else r.stdout.decode("utf-8", "replace")

    def sh(self, befehl: str, t: float = 20) -> str:
        return self.adb("shell", befehl, t=t).replace("\r", "")

    def nur_emulator(self, was: str):
        if not self.emulator:
            raise Abbruch(f"{was} nur im Emulator")

    # -- Meldungen ------------------------------------------------------------------------------
    def sag(self, text: str):
        print(f"  [{time.time() - self.start:5.1f}s] {text}", flush=True)

    def pruefe(self, was: str, bedingung, gesehen=None):
        self.geprueft += 1
        self.sag(("ok      " if bedingung else "FEHLER  ") + was + ("" if bedingung or gesehen is None else f" – gesehen: {gesehen}"))
        if not bedingung:
            self.fehler.append(was)

    def bis(self, f, sekunden: float = 10, pause: float = 0.3):
        ende = time.time() + sekunden
        while True:
            wert = f()
            if wert or time.time() > ende:
                return wert
            time.sleep(pause)

    # -- Oberfläche -----------------------------------------------------------------------------
    def baum(self) -> list[dict]:
        for _ in range(3):
            x = self.adb("exec-out", "uiautomator dump /dev/tty", t=15)
            i, j = x.find("<?xml"), x.rfind("</hierarchy>")
            if i >= 0 and j > 0:
                return [n.attrib for n in ET.fromstring(x[i:j + 12]).iter("node")]
            time.sleep(4 if self.funk else 0.3)  # die Uhr ist über WLAN manchmal kurz weg
        raise Abbruch(f"Oberfläche nicht lesbar: {x.strip()[:100]}")

    @staticmethod
    def texte(baum: list[dict]) -> list[str]:
        return [eben(t) for a in baum for t in (a.get("text"), a.get("content-desc")) if t]

    @staticmethod
    def finde(baum: list[dict], text: str, teil: bool = False) -> list[dict]:
        def passt(t: str) -> bool:
            return text in eben(t) if teil else eben(t) == text
        return [a for a in baum if passt(a.get("text", "")) or passt(a.get("content-desc", ""))]

    @staticmethod
    def mitte(a: dict) -> tuple[int, int]:
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", a["bounds"]))
        return (x1 + x2) // 2, (y1 + y2) // 2

    def warte(self, text: str, sekunden: float = 10, teil: bool = False) -> list[dict]:
        """Der Baum, sobald der Text da ist."""
        ende = time.time() + sekunden
        while True:
            b = self.baum()
            if self.finde(b, text, teil):
                return b
            if time.time() > ende:
                raise Abbruch(f"„{text}“ nicht da; gesehen: {self.texte(b)[:14]}")

    def tippe(self, text: str, teil: bool = False, neben: str | None = None, sekunden: float = 10, pause: float = 0.5):
        """Tippt auf den Text; `neben`: der auf der Höhe dieses anderen Textes."""
        b = self.warte(text, sekunden, teil)
        treffer = self.finde(b, text, teil)
        if neben:
            hoehe = self.mitte(self.finde(b, neben)[0])[1]
            treffer.sort(key=lambda a: abs(self.mitte(a)[1] - hoehe))
        x, y = self.mitte(treffer[0])
        self.sh(f"input tap {x} {y}")
        self.sag(f"tippe   {text}")
        time.sleep(pause)

    def rolle_zu(self, text: str, schritte: int = 14, oben: bool = True):
        vorher = None
        for _ in range(schritte):
            b = self.baum()
            hoch = max(self.mitte(a)[1] for a in b) * 2
            t = self.finde(b, text)
            # Bis in die obere Hälfte, damit auch steht, was darunter kommt; am Ende der Liste reicht sichtbar.
            if t and (not oben or self.mitte(t[0])[1] < hoch * 0.45 or self.texte(b) == vorher):
                return b
            vorher = self.texte(b)
            x, y = self.mitte(b[0])  # Bildschirmmitte, Handy und Uhr sind verschieden groß
            self.sh(f"input swipe {x} {y * 7 // 5} {x} {y * 3 // 5} 220")
            time.sleep(0.3)
        raise Abbruch(f"„{text}“ beim Rollen nicht gefunden")

    def schreibe(self, text: str, feld: int = 0):
        felder = [a for a in self.baum() if a.get("class", "").endswith("EditText")]
        if len(felder) <= feld:
            raise Abbruch("kein Textfeld")
        x, y = self.mitte(felder[feld])
        self.sh(f"input tap {x} {y}")
        time.sleep(0.5)
        self.sh("input text '" + text.replace(" ", "%s") + "'")
        time.sleep(0.3)

    def helligkeit(self) -> float:
        """Mittlere Helligkeit (0 bis 255) am linken Rand; das Bild wird nicht gespeichert."""
        d = self.adb("exec-out", "screencap", roh=True)
        b, h = struct.unpack("<II", d[:8])
        kopf = len(d) - b * h * 4
        punkte = [d[kopf + (y * b + 12) * 4 + k] for y in range(h // 4, h * 3 // 4, 20) for k in range(3)]
        return sum(punkte) / len(punkte)

    # -- Test-App -------------------------------------------------------------------------------
    def leer(self, einstieg: bool = False, **werte: int | str):
        """Test-App mit leeren Daten, allen Rechten und freigegebener Schnittstelle."""
        if self.emulator:
            self.sh(f"cmd uimode night no; cmd notification set_dnd off; locksettings clear --old {PIN} >/dev/null 2>&1; cmd statusbar collapse; cmd alarm set-timezone Europe/Berlin")
        self.sh(f"pm clear {PAKET}")
        if self.emulator:
            self.uhr_auf(BEGINN)
        self.sh("; ".join(f"pm grant {PAKET} android.permission.{r}" for r in RECHTE)
                + f"; appops set {PAKET} SCHEDULE_EXACT_ALARM allow; appops set {PAKET} USE_FULL_SCREEN_INTENT allow")
        alle: dict[str, int | str] = {"claudeAccess": 1, "arrivalHintSeen": 1, **({} if einstieg else {"introSeen": 1}), **werte}
        if self.pausiert:
            alle |= {"alarmsPausedFrom": 1_700_000_000_000, "alarmsPausedUntil": 4_000_000_000_000}
        daten = base64.b64encode(einstellungen(alle)).decode()
        self.sh(f"run-as {PAKET} sh -c 'mkdir -p files/datastore; echo {daten} | base64 -d > files/datastore/settings.preferences_pb'")
        self.oeffne()
        if not self.bis(lambda: self.api("status").get("enabled"), 15):
            raise Abbruch("Schnittstelle der Test-App nicht frei")

    def oeffne(self):
        self.sh(f"input keyevent 224; wm dismiss-keyguard; am start -W -n {PAKET}/{KLASSEN}.ui.MainActivity >/dev/null")

    def api(self, methode: str, o: dict | None = None) -> dict:
        arg = "" if o is None else " --arg '" + json.dumps(o, ensure_ascii=False).replace("'", "’") + "'"
        x = self.sh(f"content call --uri content://{PAKET}.claude --method {methode}{arg}")
        m = re.search(r"json=(\{.*\})\}\]", x, re.S)
        return json.loads(m.group(1)) if m else {"ok": False, "error": x.strip()[:200]}

    def reminder(self, nummer: int) -> dict:
        return self.api("reminder", {"id": nummer})

    def termin(self, nummer: int) -> dict:
        return self.reminder(nummer).get("next") or {}

    def neu(self, titel: str, um: datetime | None = None, einmalig: bool = False, **felder) -> tuple[int, datetime]:
        """Legt einen Reminder an, ohne `um` zur nächsten vollen Minute."""
        um = um or (self.jetzt() + timedelta(seconds=70)).replace(second=0, microsecond=0)
        takt = {"type": "once", "at": um.strftime("%Y-%m-%dT%H:%M")} if einmalig else {"type": "daily", "times": [um.strftime("%H:%M")]}
        r = self.api("save", {"reminder": {"title": titel, "schedule": takt, "strictness": "NORMAL", "character": "DOCUMENT", **felder}})
        if not r.get("ok"):
            raise Abbruch(f"anlegen abgelehnt: {r.get('error')}")
        self.sag(f"angelegt „{titel}“ um {um:%H:%M}")
        return r["id"], um

    def neu_ziel(self, titel: str, **ziel) -> int:
        """Legt ein Tagesziel an (design.md 10.3)."""
        r = self.api("save", {"reminder": {"title": titel, "schedule": {"type": "daygoal", **ziel}, "strictness": "NORMAL", "character": "DOCUMENT"}})
        if not r.get("ok"):
            raise Abbruch(f"anlegen abgelehnt: {r.get('error')}")
        self.sag(f"angelegt „{titel}“, {ziel['count']}× am Tag")
        return r["id"]

    def stand(self) -> str:
        """„1 von 3 · nächstes ab 11:00“, der Stand des einzigen Tagesziels."""
        return (self.api("today").get("dayGoals") or [{}])[0].get("text", "")

    def doze(self, an: bool):
        """Tiefschlaf wie nachts auf dem Tisch: Display aus, ohne Ladekabel."""
        self.nur_emulator("Doze")
        if an:
            self.sh("dumpsys battery unplug; input keyevent 223; dumpsys deviceidle enable all")
            self.sag("Doze: " + self.sh("dumpsys deviceidle force-idle").strip())
        else:
            self.sh("dumpsys deviceidle unforce; dumpsys battery reset")

    def im_doze(self) -> bool:
        return self.sh("dumpsys deviceidle get deep").strip() == "IDLE"

    def diag(self, zeilen: int = 40) -> list[str]:
        return self.adb("exec-out", f"run-as {PAKET} tail -n {zeilen} files/diag/diag.log").splitlines()

    def meldungen(self) -> str:
        """Nur die Benachrichtigungen der Test-App, mit Titel, Text und Knöpfen."""
        x = self.sh("dumpsys notification --noredact")
        x = x[:x.find("mArchive")] if "mArchive" in x else x
        return "\n".join(t for t in x.split("NotificationRecord(")[1:] if f"pkg={PAKET} " in t[:200])

    def alarm_vibrationen(self) -> list[tuple[str, int]]:
        """Beendete Vibrationen der Test-App als Alarm: Zeile und Dauer in ms, die neueste zuletzt."""
        zeilen = [z for z in self.sh("dumpsys vibrator_manager").splitlines() if PAKET in z and "usage: ALARM" in z]
        return [(z, int(m.group(1))) for z in zeilen if (m := re.search(r"duration: *(\d+)ms", z)) and "| start: " in z]

    def neue_vibration(self, vorher: list[tuple[str, int]]) -> int | None:
        """Dauer der neuesten, die in `vorher` fehlt; Android behält die Liste auch nach dem Leeren der App."""
        neu = [v for v in self.alarm_vibrationen() if v not in vorher]
        return neu[-1][1] if neu else None

    # -- Zeit und Display -----------------------------------------------------------------------
    def jetzt(self) -> datetime:
        return datetime.strptime(self.sh("date +%Y-%m-%dT%H:%M:%S").strip(), "%Y-%m-%dT%H:%M:%S")

    def uhr_auf(self, ziel: datetime):
        self.nur_emulator("Uhr stellen")
        epoche, lokal = self.sh("date '+%s %Y-%m-%dT%H:%M:%S'").split()
        neu = int(epoche) + int((ziel - datetime.strptime(lokal, "%Y-%m-%dT%H:%M:%S")).total_seconds())
        # In Python gerechnet: Die Shell von Android rechnet mit 32 Bit.
        self.sh(f"cmd alarm set-time {neu * 1000}")

    def vor_termin(self, ziel: datetime, sekunden: int = 4):
        """Kurz vor den Zeitpunkt; auf einem echten Gerät wird einfach gewartet."""
        rest = (ziel - self.jetzt()).total_seconds()
        if self.emulator and rest > sekunden + 2:
            self.uhr_auf(ziel - timedelta(seconds=sekunden))
        elif rest > 0:
            time.sleep(rest)

    def sperren(self, pin: bool = False):
        if pin:
            self.nur_emulator("PIN setzen")
            self.sh(f"locksettings set-pin {PIN}")
        self.sh("input keyevent 223")
        time.sleep(0.6)

    def entsperren(self):
        self.nur_emulator("Entsperren")
        self.sh("input keyevent 224; wm dismiss-keyguard")
        for _ in range(4):  # gleich nach einem Neustart kommt das PIN-Feld spät, dann geht die Eingabe verloren
            if not self.gesperrt():
                return
            time.sleep(1.5)
            self.sh(f"input text {PIN}; input keyevent 66")
            if self.bis(lambda: not self.gesperrt(), 8):
                return
            self.sh("input keyevent 224; wm dismiss-keyguard")
        raise Abbruch("Entsperren hat nicht geklappt")

    def gesperrt(self) -> bool:
        return "isKeyguardShowing=true" in self.sh("dumpsys window | grep isKeyguardShowing")

    def vorn(self) -> str:
        return self.sh("dumpsys window | grep mCurrentFocus")

    def klingelt(self, ziel: datetime, vollbild: bool = True) -> str:
        """Wartet, bis der Termin klingelt; gibt die Stufe aus dem Diagnose-Log zurück."""
        self.vor_termin(ziel)
        ab = ziel.strftime("%Y-%m-%d %H:%M:%S")

        def zeile():
            return [z for z in self.diag(12) if " ring occ=" in z and z[:19] >= ab]
        z = self.bis(zeile, 14)
        stufe = re.search(r"level=(\w+)", z[-1]).group(1) if z else "keine"
        if vollbild and z:
            self.bis(lambda: "AlarmActivity" in self.vorn(), 6)
        self.sag(f"Klingeln um {ziel:%H:%M}: {stufe}")
        return stufe


VORRAT = {"checklistKind": "STOCK", "checklist": [{"title": f"Test Punkt {i}"} for i in (1, 2, 3)],
          "session": {"checkMinutes": 2, "goalMinutes": 5, "maxMinutes": 10}}
SITZUNG = {"session": {"checkMinutes": 2, "maxMinutes": 6}}


# -- Abläufe ------------------------------------------------------------------------------------

@ablauf("K4", "normal, einmalig: Vollbild, +10, Erledigt")
def k4(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Einmal", einmalig=True)
    g.sperren()
    g.pruefe("klingelt als Vollbild ohne Ton", g.klingelt(um) == "FULLSCREEN")
    g.pruefe("Alarm liegt über der Sperre", "AlarmActivity" in g.vorn())
    g.tippe("Später +10 min")
    neu = datetime.fromisoformat(g.termin(nr)["currentAt"])
    g.pruefe("+10 verschiebt um 10 min", 590 <= (neu - um).total_seconds() <= 640, neu)
    g.sperren()  # bei eingeschaltetem Display zeigt Android nur ein Banner
    g.pruefe("klingelt danach wieder", g.klingelt(neu) == "FULLSCREEN")
    g.tippe("Erledigt")
    g.pruefe("Verlauf sagt Ziel", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "GOAL", 5))


@ablauf("K5", "Darstellung hell und dunkel")
def k5(g: Geraet):
    g.leer()
    g.tippe("Einstellungen")
    g.rolle_zu("App", oben=False)
    g.tippe("App")
    g.rolle_zu("DARSTELLUNG")
    g.tippe("Dunkel")
    g.pruefe("Dunkel wirkt sofort", g.bis(lambda: g.helligkeit() < 60, 5), round(g.helligkeit()))
    g.tippe("Hell")
    g.pruefe("Hell wirkt sofort", g.bis(lambda: g.helligkeit() > 180, 5), round(g.helligkeit()))
    _, um = g.neu("Test Farbe")
    g.sperren()
    g.klingelt(um)
    g.pruefe("der Alarm bleibt dunkel", g.helligkeit() < 60)


@ablauf("K10", "streng: Ton erst ab „laut ab“, Runden alle 10 min, über der PIN-Sperre")
def k10(g: Geraet):
    g.leer(loudFrom=10 * 60 + 5)
    _, um = g.neu("Test Streng", strictness="STRICT", proof={"kind": "EVIDENCE", "photo": True})
    g.sperren(pin=True)
    g.pruefe("vor „laut ab“ ohne Ton", g.klingelt(um) == "FULLSCREEN")
    g.pruefe("Vollbild über der PIN-Sperre", "AlarmActivity" in g.vorn() and g.gesperrt())
    zeile = [z for z in g.diag(6) if "alarm set" in z][-1]
    g.sag(zeile[24:100])
    naechste = um + timedelta(minutes=10)
    stufe = g.klingelt(naechste)
    g.pruefe("nächste Runde nach 10 min, jetzt mit Ton", stufe not in ("FULLSCREEN", "SILENT", "keine"), stufe)


@ablauf("K11", "„Nicht stören“: still, Hinweis auf Heute, danach normal, Ausnahme")
def k11(g: Geraet):
    g.leer()
    g.sh("cmd notification set_dnd priority")
    _, um = g.neu("Test DND")
    g.pruefe("mit „Nicht stören“ still", g.klingelt(um, vollbild=False) == "SILENT")
    g.oeffne()
    g.pruefe("Heute nennt „Nicht stören“", g.warte("„Nicht stören“ aktiv", 35, teil=True))
    g.sh("cmd notification set_dnd off")
    g.pruefe("nächste Runde klingelt normal", g.klingelt(um + timedelta(minutes=10), vollbild=False) == "FULLSCREEN")
    g.sh("cmd notification set_dnd priority")
    _, um = g.neu("Test Ausnahme", ignoreDnd=True)
    g.pruefe("mit Ausnahme klingelt es trotzdem", g.klingelt(um, vollbild=False) == "FULLSCREEN")
    g.sh("cmd notification set_dnd off")


@ablauf("K12", "Neustart über die Fälligkeit hinweg")
def k12(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Neustart")
    g.sh(f"locksettings set-pin {PIN}")
    g.adb("reboot")
    time.sleep(6)

    def oben():
        try:
            return g.sh("getprop sys.boot_completed", t=4).strip() == "1"
        except subprocess.TimeoutExpired:
            return False
    if not g.bis(oben, 70, 1):
        raise Abbruch("Emulator nicht wieder da")
    g.uhr_auf(um + timedelta(minutes=2))
    g.bis(g.gesperrt, 10)
    time.sleep(3)
    g.entsperren()
    g.pruefe("BOOT_COMPLETED kommt an", g.bis(lambda: any("BOOT_COMPLETED" in z for z in g.diag()), 45, 1))
    g.pruefe("Verpasstes klingelt gleich", g.bis(lambda: any(" ring occ=" in z for z in g.diag(15)), 15, 1))
    g.pruefe("Termin ist noch offen", g.termin(nr).get("state") in ("DUE", "ESCALATING"), g.termin(nr))


@ablauf("K13", "Textnachweis; App verlassen bringt den Alarm zurück")
def k13(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Text", proof={"kind": "EVIDENCE", "photo": False, "textMinChars": 5})
    g.sperren()
    g.klingelt(um)
    g.tippe("Erledigt")
    g.warte("Nachweis")
    g.sh("input keyevent 3")
    g.pruefe("klingelt nach etwa einer Minute", g.bis(lambda: sum(" ring occ=" in z for z in g.diag()) >= 2, 75, 2))
    g.sperren()
    g.oeffne()
    g.tippe("Test Text")  # öffnet den angefangenen Nachweis
    g.schreibe("abc")
    g.sh("input keyevent 4")
    g.tippe("Abschließen")
    g.pruefe("mit zu kurzem Text schließt er nicht ab", not g.reminder(nr)["recent"] and g.finde(g.baum(), "Nachweis"))
    g.schreibe("defgh")
    g.sh("input keyevent 4")
    g.tippe("Abschließen")
    g.pruefe("danach als Ziel erledigt", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "GOAL", 5))


@ablauf("K18", "Vorab-Reminder und Morgenübersicht still (bis 10 min)")
def k18(g: Geraet):
    g.leer()
    # Beide haben Spielraum (setWindow, bei Android 17 mindestens 10 min). Ein exakter Alarm nimmt
    # sie nicht mit, und über ihre Zeit hinwegspringen verwirft sie: also einmal abwarten, zusammen.
    zeit = BEGINN + timedelta(hours=21, minutes=30)
    g.neu("Test Vorab", um=zeit + timedelta(minutes=15), preNotice={"beforeMinutes": 15})
    g.uhr_auf(zeit - timedelta(seconds=5))

    def da():
        return "Test Vorab" in g.meldungen() and any("overview morning shown" in z for z in g.diag())
    g.bis(da, 11 * 60, 5)
    g.pruefe("Vorab-Benachrichtigung kommt", "Test Vorab" in g.meldungen())
    g.pruefe("Morgenübersicht kommt", any("overview morning shown" in z for z in g.diag()), g.diag(4))
    g.pruefe("ohne zu klingeln", not any(" ring occ=" in z for z in g.diag()))


@ablauf("K23", "Ort: „Hier festlegen“ übernimmt Standort und WLAN")
def k23(g: Geraet):
    g.leer()
    g.adb("emu", "geo", "fix", "9.0", "50.0")
    g.tippe("Einstellungen")
    g.rolle_zu("Orte und Berechtigungen", oben=False)
    g.tippe("Orte und Berechtigungen")
    g.rolle_zu("Hier festlegen")
    g.adb("emu", "geo", "fix", "9.0", "50.0")
    g.tippe("Hier festlegen", pause=2)
    b = g.warte("Standort übernommen", 12, teil=True)
    g.pruefe("WLAN übernommen", g.finde(b, "WLAN „AndroidWifi“ übernommen", teil=True))
    g.pruefe("diag.log ohne WLAN-Namen", not any("AndroidWifi" in z for z in g.diag(200)))


@ablauf("K27", "Sitzung starten, laufende Benachrichtigung, Nachfrage (K28 am Handy)", nur_emulator=False)
def k27(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Sitzung", **SITZUNG)
    if g.emulator:
        g.sperren()
        g.klingelt(um)
    else:  # nicht sperren, sonst müsste Kevin entsperren
        g.klingelt(um, vollbild=False)
        g.oeffne()
        g.tippe("Test Sitzung")
    g.tippe("Ich starte jetzt")
    g.pruefe("Sitzung läuft", g.bis(lambda: g.termin(nr).get("state") == "RUNNING", 5))
    b = g.baum()
    g.pruefe("Bildschirm zeigt den Timer", g.finde(b, "Läuft seit", teil=True), g.texte(b)[:6])
    g.pruefe("laufende Benachrichtigung mit Abbruch", g.bis(lambda: "läuft seit" in (m := g.meldungen()) and "Abbruch" in m, 8))
    frage = datetime.fromisoformat(g.termin(nr)["nextCheckAt"])
    g.vor_termin(frage)
    g.pruefe("Nachfrage nach 2 min", g.bis(lambda: "Noch dran?" in g.meldungen(), 15, 1))


@ablauf("K29", "maximale Dauer: letzter Reminder, dann verpasst")
def k29(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Maximum", **SITZUNG)
    g.sperren()
    g.klingelt(um)
    g.tippe("Ich starte jetzt")
    g.bis(lambda: g.termin(nr).get("state") == "RUNNING", 5)
    for _ in range(4):
        t = g.termin(nr)
        if t.get("finalCallAt") or not t.get("nextCheckAt"):
            break
        g.vor_termin(datetime.fromisoformat(t["nextCheckAt"]))
        g.bis(lambda: g.termin(nr).get("nextCheckAt") != t["nextCheckAt"], 12, 0.5)
    g.pruefe("am Maximum kommt der letzte Reminder", g.termin(nr).get("finalCallAt"), g.termin(nr))
    g.pruefe("sagt „Maximale Dauer erreicht“", g.bis(lambda: "Maximale Dauer erreicht" in g.meldungen(), 6, 0.5))
    ende = datetime.fromisoformat(g.termin(nr)["finalCallAt"]) + timedelta(minutes=5)
    g.vor_termin(ende)
    g.pruefe("5 min später im Verlauf verpasst", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "MISSED", 15, 1),
             (g.reminder(nr)["recent"] or [{}])[0])


@ablauf("K30", "vorab starten: zur Uhrzeit kein Alarm")
def k30(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Frueh", um=BEGINN + timedelta(minutes=20), **SITZUNG)
    g.oeffne()
    g.tippe("Vorab")
    g.tippe("Ich starte jetzt")
    g.pruefe("Sitzung läuft", g.bis(lambda: g.termin(nr).get("state") == "RUNNING", 5))
    g.tippe("Fertig")
    g.pruefe("als Ziel erledigt", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "GOAL", 5))
    vorher = sum(" ring occ=" in z for z in g.diag(80))
    g.uhr_auf(um + timedelta(seconds=-3))
    time.sleep(8)
    g.pruefe("zur Uhrzeit kein Alarm", sum(" ring occ=" in z for z in g.diag(80)) == vorher)


@ablauf("K34", "Formular-Entwurf übersteht den Dunkelmodus")
def k34(g: Geraet):
    g.leer()
    nr, _ = g.neu("Test Entwurf", um=BEGINN + timedelta(hours=2))
    g.tippe("Reminder")
    g.tippe("Test Entwurf")
    g.schreibe("Neu ")
    neu = [a["text"] for a in g.baum() if a.get("class", "").endswith("EditText")][0]
    g.sh("cmd uimode night yes")
    time.sleep(1.5)
    danach = [a["text"] for a in g.baum() if a.get("class", "").endswith("EditText")][0]
    g.sh("cmd uimode night no")
    g.pruefe("der geänderte Titel bleibt stehen", neu == danach != "Test Entwurf", (neu, danach))
    g.pruefe("ungespeichert bleibt der Reminder, wie er war", g.reminder(nr)["reminder"]["title"] == "Test Entwurf")


@ablauf("K37", "ohne „Wecker und Erinnerungen“: Warnung; danach wieder exakt")
def k37(g: Geraet):
    g.leer()
    g.neu("Test Exakt", um=BEGINN + timedelta(hours=1))
    g.pruefe("mit Erlaubnis als Wecker gestellt", any("kind=ALARM_CLOCK" in z for z in g.diag(15)))
    g.sh(f"appops set {PAKET} SCHEDULE_EXACT_ALARM deny")
    time.sleep(1)
    g.oeffne()
    g.pruefe("Heute warnt", g.warte("funktioniert die App nicht richtig", 12, teil=True))
    g.pruefe("Benachrichtigung „Erlaubnis fehlt“", g.bis(lambda: "Wecker und Erinnerungen" in g.meldungen(), 6))
    g.sh(f"appops set {PAKET} SCHEDULE_EXACT_ALARM allow")
    g.oeffne()
    g.pruefe("danach wieder als Wecker", g.bis(lambda: "kind=ALARM_CLOCK" in ([z for z in g.diag(15) if "alarm set" in z] or [""])[-1], 12))


@ablauf("K41", "Einstieg mit Probealarm und Überspringen")
def k41(g: Geraet):
    g.leer(einstieg=True)
    g.warte("Willkommen")
    g.tippe("Weiter")
    g.pruefe("Berechtigungen sind erteilt", g.warte("Alles Nötige ist erlaubt.", 6))
    g.tippe("Weiter")
    g.tippe("Probealarm stellen", pause=1)
    b = g.warte("Klingelt um", 6, teil=True)
    zeit = re.search(r"(\d\d):(\d\d)", g.texte(g.finde(b, "Klingelt um", teil=True))[0])
    ziel = g.jetzt().replace(hour=int(zeit[1]), minute=int(zeit[2]), second=0)
    g.sperren()
    g.pruefe("der Probealarm klingelt zur genannten Zeit", g.klingelt(ziel) == "FULLSCREEN")
    g.tippe("Erledigt")
    g.oeffne()
    g.tippe("Überspringen")
    g.pruefe("Überspringen führt auf Heute", g.warte("Neuer Reminder", 6))


@ablauf("K42", "Foto-Nachweis mit Lautstärketaste")
def k42(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Foto", proof={"kind": "EVIDENCE", "photo": True})
    g.sperren()
    g.klingelt(um)
    prozess = g.sh(f"pidof {PAKET}").strip()
    g.tippe("Erledigt", pause=0)
    # Schon während die Kamera startet: Das brachte die App zum Absturz (behoben in 873843a).
    g.sh("for i in 1 2 3 4 5 6 7 8; do input keyevent 25; sleep 0.2; done")
    g.pruefe("die App läuft noch", prozess and g.sh(f"pidof {PAKET}").strip() == prozess)
    if not g.finde(g.baum(), "✓ Foto aufgenommen"):
        g.warte("Foto aufnehmen", 10)
        g.sh("input keyevent 25")
    g.pruefe("die Taste löst aus", g.warte("✓ Foto aufgenommen", 10))
    foto = g.bis(lambda: g.sh(f"run-as {PAKET} ls files/proofs 2>/dev/null").split(), 5)
    g.pruefe("genau ein Foto", len(foto or []) == 1, foto)
    g.pruefe("Termin wartet auf den Abschluss", g.termin(nr))


@ablauf("K57", "Vorrat: Auswahl, Wechsel, Fertig ab der Ziel-Dauer, Notiz")
def k57(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Doku", **VORRAT)
    g.sperren()
    g.klingelt(um)
    g.tippe("Test Punkt 2")
    g.tippe("Ich starte jetzt")
    b = g.warte("Jetzt dran")
    g.pruefe("startet mit Punkt 2", g.texte(b)[g.texte(b).index("Jetzt dran") + 1] == "Test Punkt 2")
    g.pruefe("Fertig fehlt vor der Ziel-Dauer", not g.finde(b, "Fertig"))
    g.tippe("Test Punkt 3")
    b = g.baum()
    g.pruefe("wechselt zu Punkt 3", g.texte(b)[g.texte(b).index("Jetzt dran") + 1] == "Test Punkt 3")
    g.tippe("Punkt fertig")
    g.pruefe("Punkt 3 ist abgehakt", g.bis(lambda: [i["title"] for i in g.reminder(nr)["stock"]["items"] if i["done"]] == ["Test Punkt 3"], 5))
    start = datetime.fromisoformat(g.termin(nr)["startedAt"])
    for minuten in (2, 4):  # vor jede Nachfrage, nicht darüber hinweg
        g.vor_termin(start + timedelta(minutes=minuten))
        time.sleep(5)
    g.uhr_auf(start + timedelta(minutes=5, seconds=20))
    g.oeffne()
    g.tippe("Test Doku")
    g.tippe("Fertig", sekunden=20)
    b = g.warte("Wo stehst du, was kommt als Nächstes?", 10, teil=True)
    g.schreibe("Test Notiz")
    g.sh("input keyevent 4")
    g.tippe("Speichern")
    g.pruefe("die Notiz steht am Punkt", g.bis(lambda: "Test Notiz" in [i["note"] for i in g.reminder(nr)["stock"]["items"]], 5),
             [i["note"] for i in g.reminder(nr)["stock"]["items"]])


@ablauf("K58", "„In 30 min“ aus der Benachrichtigung (Handy)")
def k58(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Doku", **VORRAT)
    g.sh("input keyevent 3")
    g.klingelt(um, vollbild=False)
    g.pruefe("Knöpfe Ich starte jetzt, In 30 min", g.bis(lambda: '"Ich starte jetzt"' in (m := g.meldungen()) and '"In 30 min"' in m, 8))
    for mal, zaehler in ((1, 0), (2, 1)):
        g.sh("cmd statusbar expand-notifications")
        g.tippe("In 30 min")
        g.sh("cmd statusbar collapse")
        t = g.termin(nr)
        g.pruefe(f"{mal}. Mal: verstummt, zählt {zaehler}× als Verschieben", t["state"] == "PLANNED" and t["postponeCount"] == zaehler, t)
        g.klingelt(datetime.fromisoformat(t["currentAt"]).replace(microsecond=0), vollbild=False)
    g.pruefe("klingelt mit „Jetzt: …“", g.bis(lambda: "Jetzt: Test Punkt 1" in g.meldungen(), 5))


@ablauf("K59", "leere Liste: Karte auf Heute, neuer Punkt bringt den Termin zurück")
def k59(g: Geraet):
    g.leer()
    nr, um = g.neu("Test Doku", **VORRAT)
    g.sperren()
    g.klingelt(um)
    for i in (1, 2, 3):
        g.tippe("✓ fertig", neben=f"Test Punkt {i}")
    g.pruefe("kein Termin mehr", g.bis(lambda: g.reminder(nr)["next"] is None, 6))
    g.oeffne()
    g.warte("Liste leer – neue Punkte?")
    g.schreibe("Test Punkt 4")
    g.tippe("Dazu")
    g.pruefe("nach dem neuen Punkt steht wieder ein Termin", g.bis(lambda: g.reminder(nr)["next"], 6))


@ablauf("K61", "Update von V1.4a3 (--alt): Sicherung, Reminder und Verlauf unverändert, Alarme neu")
def k61(g: Geraet):
    g.nur_emulator("Ältere Version installieren")
    g.adb("uninstall", PAKET)
    print("  " + g.adb("install", str(g.alt), t=240).strip())
    try:
        g.leer()
        um = BEGINN + timedelta(hours=3)
        g.neu("Test Täglich", um=um, minimum="ein Glas", why="Test Warum")
        g.neu("Test Streng", um=um + timedelta(hours=1), strictness="STRICT", proof={"kind": "EVIDENCE", "photo": True})
        g.neu("Test Doku", um=um + timedelta(hours=2), **VORRAT)
        nr, jetzt = g.neu("Test Erledigt")
        g.sperren()
        g.klingelt(jetzt)
        g.tippe("Erledigt")
        g.bis(lambda: g.reminder(nr)["recent"], 5)

        def alles():
            return [g.reminder(n) for n in range(1, 5)]
        vorher, version = alles(), g.sh(f"dumpsys package {PAKET} | grep versionName").strip()
        print("  " + g.adb("install", "-r", str(APK), t=240).strip())
        g.oeffne()
        g.bis(lambda: g.api("status").get("enabled"), 15)
        neu = g.sh(f"dumpsys package {PAKET} | grep versionName").strip()
        g.pruefe("die Version ist neu", neu != version, (version, neu))
        g.pruefe("Sicherung avlreminder-v16-… liegt da", "avlreminder-v16-" in g.sh(f"run-as {PAKET} ls files/backup"))
        nachher = alles()
        g.pruefe("vier Reminder mit Verlauf vorher", all(r.get("ok") for r in vorher) and vorher[3]["recent"])
        g.pruefe("Reminder, Termine und Verlauf unverändert", nachher == vorher,
                 [(k, a.get(k), b.get(k)) for a, b in zip(vorher, nachher) for k in a if a.get(k) != b.get(k)][:3])
        g.sperren()
        g.pruefe("ein alter Reminder klingelt weiter", g.klingelt(um) == "FULLSCREEN")
    finally:
        g.adb("install", "-r", str(APK), t=240)


@ablauf("K62", "Tagesziel: still, dann Alarm, dann wieder still; Wechsel pünktlich, auch im Doze")
def k62(g: Geraet):
    g.leer()
    # 3 Mal mit 1 h Abstand bis 14:00: das erste spätestens 12:00, Alarm ab 11:30.
    nr = g.neu_ziel("Test Creme", count=3, minimum=2, gapMinutes=60, windows=["09:00-14:00"], warnMinutes=30)
    g.pruefe("gleich ein stiller Hinweis mit Stand", g.bis(lambda: "0 von 3 · spätestens 12:00" in g.meldungen(), 90, 2), g.stand())
    stufen = [z for z in g.diag() if " ring occ=" in z]
    g.pruefe("ohne zu klingeln", stufen and all("level=SILENT" in z for z in stufen), stufen)
    g.pruefe("nächster Alarm ist der um 11:30", "11:30" in g.sh("dumpsys alarm | grep -A3 'Next alarm clock'") or
             any("alarm set" in z and "kind=ALARM_CLOCK" in z for z in g.diag(4)), g.diag(3))
    g.doze(True)
    try:
        ab = BEGINN.replace(hour=11, minute=30)
        # Hier schläft es nicht tief: Vor einem Wecker (ALARM_CLOCK) lässt Android das nicht zu.
        g.pruefe("30 min vorher klingelt es", g.klingelt(ab) == "FULLSCREEN")
        g.pruefe("auf die Minute", puenktlich(g, ab), g.diag(3))
        for minute in (40, 50):
            g.sh("input keyevent 223")
            g.klingelt(ab.replace(minute=minute), vollbild=False)
        um = BEGINN.replace(hour=12)
        g.sh("input keyevent 223")
        g.vor_termin(um, 8)
        g.sh("dumpsys deviceidle force-idle")  # das Stellen der Uhr kann es wecken
        g.pruefe("vor dem stillen Wechsel schläft das Handy", g.im_doze())
        g.pruefe("ab „spätestens“ wieder still", g.klingelt(um, vollbild=False) == "SILENT")
        g.pruefe("auch das auf die Minute", puenktlich(g, um), g.diag(3))
    finally:
        g.doze(False)
    g.pruefe("der Hinweis sagt, was noch geht", g.bis(lambda: "0 von 3 · spätestens 13:00 · heute höchstens 2" in g.meldungen(), 6), g.stand())
    g.oeffne()
    g.sh("cmd statusbar expand-notifications")
    g.tippe("Erledigt")
    g.sh("cmd statusbar collapse")
    g.pruefe("Erledigt aus der Benachrichtigung zählt", g.bis(lambda: g.stand().startswith("1 von 3 · nächstes ab 13:0"), 6), g.stand())


def puenktlich(g: Geraet, um: datetime) -> bool:
    zeilen = [z for z in g.diag(12) if " ring occ=" in z]
    return bool(zeilen) and 0 <= (datetime.fromisoformat(zeilen[-1][:19]) - um).total_seconds() < 5


@ablauf("K63", "Tagesziel: Hinweis verschwindet in der Ruhephase und kommt wieder, auch im Doze")
def k63(g: Geraet):
    g.leer()
    # 2 Mal mit 1 h Abstand: das erste spätestens 13:00, die Ruhephase liegt davor.
    nr = g.neu_ziel("Test Creme", count=2, minimum=1, gapMinutes=60, windows=["09:00-11:00", "12:00-14:00"], warnMinutes=30)
    g.pruefe("stiller Hinweis steht da", g.bis(lambda: "Test Creme" in g.meldungen(), 90, 2))
    g.doze(True)
    try:
        g.vor_termin(BEGINN.replace(hour=11), 8)
        g.sh("dumpsys deviceidle force-idle")  # das Stellen der Uhr kann es wecken
        g.pruefe("das Handy schläft", g.im_doze())
        weg = g.bis(lambda: "Test Creme" not in g.meldungen(), 20, 0.5)
        g.pruefe("verschwindet zu Beginn der Ruhephase", weg and g.jetzt() < BEGINN.replace(hour=11, minute=0, second=20), g.jetzt())
        g.pruefe("der Termin steht am Ende der Ruhephase", g.termin(nr)["currentAt"].startswith("2026-12-28T12:00"), g.termin(nr))
        um = BEGINN.replace(hour=12)
        g.pruefe("danach wieder da, still", g.klingelt(um, vollbild=False) == "SILENT" and g.bis(lambda: "Test Creme" in g.meldungen(), 5))
        g.pruefe("auf die Minute", puenktlich(g, um), g.diag(3))
    finally:
        g.doze(False)


@ablauf("K64", "Tagesziel: Jetzt gemacht, Nachfrage, auslassen, Heute nicht mehr, Zurücknehmen")
def k64(g: Geraet):
    g.leer()
    nr = g.neu_ziel("Test Creme", count=3, minimum=2, gapMinutes=60, windows=["09:00-13:00"], warnMinutes=30)
    g.oeffne()
    g.tippe("Jetzt gemacht")
    g.pruefe("zählt sofort", g.bis(lambda: g.stand().startswith("1 von 3 · nächstes ab 11:0"), 6), g.stand())
    g.tippe("Jetzt gemacht")
    g.pruefe("vor dem Abstand fragt es nach", g.warte("her, trotzdem zählen?", 6, teil=True))
    g.tippe("Abbrechen")
    g.pruefe("Abbrechen zählt nicht", g.stand().startswith("1 von 3"), g.stand())
    g.tippe("Mehr")
    g.tippe("Schieben oder auslassen")
    b = g.warte("Dieses Mal auslassen")
    g.pruefe("der Knopf nennt vorher, was es kostet", g.finde(b, "dann höchstens 2 von 3", teil=True), g.texte(b))
    g.tippe("Dieses Mal auslassen")
    g.pruefe("das nächste Mal ist einen Abstand später", g.bis(lambda: g.stand().startswith("1 von 3 · nächstes ab 12:0"), 6), g.stand())
    g.oeffne()
    g.tippe("Mehr")
    g.tippe("Heute nicht mehr")
    g.schreibe("Test Grund")
    g.sh("input keyevent 4")
    b = g.baum()
    x, y = g.mitte([a for a in g.finde(b, "Heute nicht mehr")][-1])
    g.sh(f"input tap {x} {y}")
    g.pruefe("der nächste Termin ist morgen früh", g.bis(lambda: g.termin(nr)["currentAt"].startswith("2026-12-29T09:00"), 6), g.termin(nr))
    g.oeffne()
    g.rolle_zu("ERLEDIGT")
    # Oben steht das zuletzt Beendete.
    g.tippe("Zurücknehmen")
    b = g.baum()
    x, y = g.mitte(g.finde(b, "Zurücknehmen")[-1])
    g.sh(f"input tap {x} {y}")
    g.pruefe("nach dem Zurücknehmen geht es heute weiter", g.bis(lambda: g.termin(nr)["currentAt"].startswith("2026-12-28T"), 6), g.termin(nr))


@ablauf("K65", "Tagesziel im Formular anlegen, bis zum Ziel erledigen, am nächsten Morgen wieder")
def k65(g: Geraet):
    g.leer()
    g.tippe("Neuer Reminder")
    g.schreibe("Test Formular")
    g.sh("input keyevent 4")
    g.rolle_zu("Tagesziel")
    g.tippe("Tagesziel")
    g.rolle_zu("So oft am Tag")
    g.tippe("3×")
    g.rolle_zu("Mindestabstand")
    g.tippe("1 h")
    g.pruefe("die Vorschau rechnet", g.rolle_zu("Erstes Mal 08:00 bis 20:00, letztes spätestens 22:00.", oben=False))
    g.tippe("Speichern")
    ziel = g.bis(lambda: g.reminder(1).get("reminder"), 6) or {}
    takt = ziel.get("schedule", {})
    g.pruefe("gespeichert wie eingegeben", (takt.get("type"), takt.get("count"), takt.get("gapMinutes"), takt.get("windows")) == ("daygoal", 3, 60, ["08:00-22:00"]), takt)
    g.oeffne()
    for mal in (1, 2, 3):
        g.tippe("Jetzt gemacht")
        g.pruefe(f"{mal} von 3", g.bis(lambda: g.stand().startswith(f"{mal} von 3"), 6), g.stand())
        if mal < 3:
            # Display aus, Zeit vergeht, gleich nach dem Einschalten tippen: Heute muss die Zeit kennen.
            g.sh("input keyevent 223")
            time.sleep(1)
            g.uhr_auf(g.jetzt() + timedelta(minutes=61))
            g.oeffne()
    g.pruefe("geschafft", "geschafft" in g.stand() and g.termin(1)["currentAt"].startswith("2026-12-29T08:00"), g.stand())
    vorher = sum(" ring occ=" in z for z in g.diag(200))
    g.vor_termin(BEGINN.replace(day=29, hour=7, minute=59))
    g.pruefe("bis zum Morgen ist Ruhe", sum(" ring occ=" in z for z in g.diag(200)) == vorher)
    g.pruefe("am Morgen kommt der stille Hinweis", g.klingelt(BEGINN.replace(day=29, hour=8), vollbild=False) == "SILENT")
    g.pruefe("und zählt wieder ab 0", "0 von 3" in g.meldungen(), g.stand())


@ablauf("K66", "Kurze Wege: einmalig, Rückfrage bei Zurück, Mikrofon, Gruppen, Verwerfen")
def k66(g: Geraet):
    g.leer()
    g.tippe("Neuer Reminder")
    g.schreibe("Test Kurz")
    g.sh("input keyevent 4")  # schließt die Tastatur
    time.sleep(0.5)
    g.sh("input keyevent 4")
    g.warte("Ohne Speichern verlassen?")
    g.tippe("Weiter bearbeiten")
    g.pruefe("der Text steht noch da", g.finde(g.baum(), "Test Kurz"))
    g.tippe("Speichern")
    neu = g.bis(lambda: g.reminder(1).get("reminder"), 6) or {}
    g.pruefe("einmalig ohne Zutun", neu.get("schedule", {}).get("type") == "once", neu.get("schedule"))
    g.tippe("Reminder sprechen", pause=2)
    g.pruefe("das Mikrofon öffnet die Spracheingabe", "VoiceActivity" in g.vorn(), g.vorn())
    g.oeffne()
    g.tippe("Einstellungen")
    b = g.baum()
    g.pruefe("die Gruppen sind zu", g.finde(b, "Alarme und Zeiten") and not g.finde(b, "Laut (mit Alarmton) ab"), g.texte(b)[:14])
    g.sh(f"pm revoke {PAKET} android.permission.POST_NOTIFICATIONS")
    g.oeffne()
    g.tippe("Einstellungen")
    g.pruefe("eine fehlende Berechtigung öffnet ihre Gruppe", g.rolle_zu("BERECHTIGUNGEN", oben=False))
    g.sh(f"pm grant {PAKET} android.permission.POST_NOTIFICATIONS")
    g.oeffne()
    nr, um = g.neu("Test Paket", einmalig=True)
    g.sperren()
    g.klingelt(um)
    g.tippe("Verwerfen", teil=True)
    g.schreibe("schon geliefert")
    g.sh("input keyevent 4")
    # Die Überschrift heißt genauso, der Knopf kommt danach.
    x, y = g.mitte(g.finde(g.warte("Verwerfen"), "Verwerfen")[-1])
    g.sh(f"input tap {x} {y}")
    g.pruefe("der Termin ist zu Ende", g.bis(lambda: not g.termin(nr), 6), g.termin(nr))


@ablauf("K67", "Karten auf Heute: Punkte abhaken und zurücknehmen, +10, Erledigt, Nachweis")
def k67(g: Geraet):
    g.leer()
    nr, _ = g.neu("Test Liste", um=BEGINN + timedelta(hours=2), checklist=[{"title": f"Test Punkt {i}"} for i in range(1, 7)])
    b = g.warte("+3 weitere")
    g.pruefe("drei Punkte auf der Karte, nicht vier", g.finde(b, "Test Punkt 3") and not g.finde(b, "Test Punkt 4"), g.texte(b)[:14])
    hoehe = g.mitte(g.finde(b, "Test Punkt 1")[0])[1]
    g.tippe("Test Punkt 1")
    b = g.warte("1 von 6 erledigt")
    da = g.finde(b, "Test Punkt 1")
    g.pruefe("der Punkt bleibt an seinem Platz", da and abs(g.mitte(da[0])[1] - hoehe) < 10, g.texte(b)[:14])
    g.pruefe("der Termin bleibt offen", g.termin(nr))
    g.tippe("Test Punkt 1")
    g.pruefe("zurückgenommen", g.warte("0 von 6 erledigt", 6))
    g.api("archive", {"id": nr})
    nr, um = g.neu("Test Karte", einmalig=True)
    g.klingelt(um, vollbild=False)
    g.oeffne()
    g.tippe("+10 min")
    neu = datetime.fromisoformat(g.bis(lambda: (t := g.termin(nr)) and t["currentAt"] != t["dueAt"] and t["currentAt"], 6) or um.isoformat())
    g.pruefe("+10 auf der Karte verschiebt um 10 min", 590 <= (neu - um).total_seconds() <= 660, neu)
    g.pruefe("die Benachrichtigung ist weg", g.bis(lambda: "Test Karte" not in g.meldungen(), 6))
    g.klingelt(neu, vollbild=False)
    g.oeffne()
    g.tippe("Erledigt")
    g.pruefe("Erledigt auf der Karte zählt als Ziel", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "GOAL", 6))
    g.pruefe("und lässt sich dort zurücknehmen", g.warte("Zurücknehmen", 6))
    nr, um = g.neu("Test Foto", proof={"kind": "EVIDENCE", "photo": True})
    g.klingelt(um, vollbild=False)
    g.oeffne()
    g.tippe("Erledigt", pause=2)
    g.pruefe("mit Nachweis öffnet sich gleich die Kamera", "AlarmActivity" in g.vorn() and g.warte("Foto aufnehmen", 10), g.vorn())
    g.pruefe("der Termin wartet auf den Nachweis", g.termin(nr))


@ablauf("K68", "deutlich: volles Signal ohne Vollbild, dazwischen kurz, nach einer Stunde wieder")
def k68(g: Geraet):
    g.leer()
    vorher = g.alarm_vibrationen()
    nr, um = g.neu("Test Deutlich", strictness="CLEAR")
    g.sperren()
    g.pruefe("zur Uhrzeit das volle Signal", g.klingelt(um, vollbild=False) == "CLEAR")
    time.sleep(1)
    g.pruefe("kein Vollbild", "AlarmActivity" not in g.vorn(), g.vorn())
    g.pruefe("Banner ist da", "Test Deutlich" in g.meldungen())
    dauer = g.bis(lambda: g.neue_vibration(vorher), 9, 1)
    g.pruefe("vibriert 5 s als Alarm", dauer and 4_800 <= dauer <= 5_600, dauer)
    stufen = []
    for _ in range(6):  # die nächste Runde zählt ab dem wirklichen Klingeln, nicht ab dem Plan
        zuletzt = [z for z in g.diag(12) if " ring occ=" in z][-1][:19]
        stufen.append(g.klingelt(datetime.fromisoformat(zuletzt) + timedelta(minutes=10), vollbild=False))
    g.pruefe("fünf kurze Runden, nach einer Stunde wieder voll", stufen == ["BANNER"] * 5 + ["CLEAR"], stufen)
    g.oeffne()
    g.tippe("+10 min")
    neu = datetime.fromisoformat(g.bis(lambda: (t := g.termin(nr)) and t["currentAt"] != t["dueAt"] and t["currentAt"], 6) or um.isoformat())
    g.pruefe("nach +10 min wieder voll", g.klingelt(neu, vollbild=False) == "CLEAR")


# Mit der Uhr: nur auf den echten Geräten, in echter Zeit.

def an_der_uhr(g: Geraet, titel: str, **felder) -> tuple[Geraet, int]:
    """Leere Test-App auf beiden Geräten, ein klingelnder Reminder, die Watch-App offen."""
    if g.uhr is None:
        raise Abbruch("braucht --uhr")
    if g.gesperrt():
        raise Abbruch("Handy bitte entsperren")
    u = g.uhr
    u.start = g.start
    g.leer()
    u.sh(f"pm clear {PAKET}; pm grant {PAKET} android.permission.POST_NOTIFICATIONS; input keyevent 224")
    for _ in range(4):  # gleich nach dem Leeren kennen die Play-Dienste das Handy oft noch nicht
        u.sh(f"am force-stop {PAKET}; am start -W -n {PAKET}/{KLASSEN}.wear.WatchActivity >/dev/null")
        if da := g.bis(lambda: g.finde(u.baum(), "Heute nichts mehr"), 9, 1):
            break
    g.pruefe("die Uhr hat das Handy", da)
    nr, um = g.neu(titel, **felder)
    g.klingelt(um, vollbild=False)
    u.sh(f"input keyevent 224; am start -n {PAKET}/{KLASSEN}.wear.WatchActivity >/dev/null")
    u.tippe("Ich starte jetzt", sekunden=20)
    g.pruefe("Start auf der Uhr startet die Sitzung am Handy", g.bis(lambda: g.termin(nr).get("state") == "RUNNING", 12))
    return u, nr


@ablauf("K45", "Uhr: starten, Abbruch, Rückgängig, Fertig", nur_emulator=False)
def k45(g: Geraet):
    u, nr = an_der_uhr(g, "Test Uhr", **SITZUNG)
    u.rolle_zu("Abbruch", 5, oben=False)  # der Timer ändert die Texte ständig
    u.tippe("Abbruch")
    u.tippe("Rückgängig", sekunden=15)
    g.pruefe("Rückgängig lässt die Sitzung weiterlaufen", g.bis(lambda: g.termin(nr).get("state") == "RUNNING", 12))
    u.rolle_zu("Fertig", 5, oben=False)
    u.tippe("Fertig", sekunden=15)
    g.pruefe("Fertig auf der Uhr erledigt am Handy", g.bis(lambda: (g.reminder(nr)["recent"] or [{}])[0].get("resolution") == "GOAL", 12))
    g.pruefe("diag.log nennt die Knöpfe der Uhr", any("watch action" in z and "DONE → Ok" in z for z in g.diag()))


@ablauf("K46", "Uhr: Nachfrage kommt, „Noch dran“ beendet sie auf beiden", nur_emulator=False)
def k46(g: Geraet):
    u, nr = an_der_uhr(g, "Test Nachfrage", **SITZUNG)
    frage = g.termin(nr)["nextCheckAt"]
    g.vor_termin(datetime.fromisoformat(frage))
    g.pruefe("Nachfrage steht auf der Uhr", g.bis(lambda: "Noch dran?" in u.meldungen(), 15, 1))
    u.sh(f"input keyevent 224; am start -n {PAKET}/{KLASSEN}.wear.WatchActivity >/dev/null")
    u.tippe("Noch dran", sekunden=15)
    g.pruefe("nächste Nachfrage ist gestellt", g.bis(lambda: g.termin(nr).get("nextCheckAt") not in (None, frage), 12))
    g.pruefe("die Nachfrage ist auf beiden weg", g.bis(lambda: "Noch dran?" not in u.meldungen() + g.meldungen(), 10, 1))


@ablauf("K60", "Uhr: Vorrat startet mit dem Vorschlag, der Wechsel am Handy kommt an", nur_emulator=False)
def k60(g: Geraet):
    u, nr = an_der_uhr(g, "Test Doku", **VORRAT)
    g.pruefe("die Uhr zeigt Punkt 1", u.warte("Test Punkt 1", 12, teil=True))
    g.oeffne()
    g.tippe("Test Doku")
    g.tippe("Test Punkt 3")
    g.pruefe("die Uhr zeigt den Wechsel zu Punkt 3", u.warte("Test Punkt 3", 12, teil=True))


@ablauf("K69", "Uhr: vibriert je Stufe über die Watch-App, Erledigt am Handy beendet es", nur_emulator=False)
def k69(g: Geraet):
    if g.uhr is None:
        raise Abbruch("braucht --uhr")
    g.leer()
    for stufe, soll in (("RELAXED", 1_500), ("CLEAR", 5_000), ("NORMAL", 10_000)):
        vorher = g.uhr.alarm_vibrationen()
        nr, um = g.neu(f"Test {stufe}", strictness=stufe)
        g.klingelt(um, vollbild=False)
        g.pruefe(f"{stufe}: das Signal ging an die Uhr", g.bis(lambda: any("/avl/signal" in z and "sent=true" in z for z in g.diag()), 10, 1))
        time.sleep(soll / 1000 + 1)
        dauer = g.bis(lambda: g.uhr.neue_vibration(vorher), 8, 1)
        g.pruefe(f"{stufe}: die Uhr vibriert {soll / 1000} s", dauer and soll - 300 <= dauer <= soll + 800, dauer)
        g.api("archive", {"id": nr})
    vorher = g.uhr.alarm_vibrationen()
    nr, um = g.neu("Test Ende", strictness="NORMAL")
    g.klingelt(um, vollbild=False)
    time.sleep(3)
    g.api("archive", {"id": nr})
    time.sleep(2)
    dauer = g.uhr.neue_vibration(vorher)
    g.pruefe("das Ende am Handy beendet die Vibration der Uhr", dauer and dauer < 9_000, dauer)


# -- Aufruf -------------------------------------------------------------------------------------

def emulator_starten():
    # Nach Prozessen suchen, nicht mit "adb devices": Zwei Emulatoren auf einem Port zeigt adb als einen.
    if "qemu-system" in subprocess.run(["tasklist"], capture_output=True, text=True, errors="replace").stdout:
        sys.exit("Es läuft schon ein Emulator, vielleicht der einer anderen Session. Zwei sind für den Rechner zu viel.")
    log = open(Path(tempfile.gettempdir()) / "geraet-emulator.log", "wb")
    subprocess.Popen(["emulator", "-avd", AVD, "-read-only", "-no-snapshot-save", "-no-window", "-no-audio", "-no-boot-anim",
                      "-gpu", "swiftshader_indirect", "-port", str(PORT)], stdout=log, stderr=log, stdin=subprocess.DEVNULL)
    ende = time.time() + 150
    adb = ["adb", "-s", f"emulator-{PORT}", "shell"]
    while subprocess.run([*adb, "getprop sys.boot_completed"], capture_output=True, text=True).stdout.strip() != "1":
        if time.time() > ende:
            sys.exit(f"Emulator startet nicht, siehe {log.name}")
        time.sleep(1)
    g = Geraet(f"emulator-{PORT}")
    g.sh("settings put global hide_error_dialogs 1; settings put global auto_time 0; cmd alarm set-timezone Europe/Berlin; "
         + "; ".join(f"settings put global {x}_animation_scale 0" for x in ("window", "transition")) + "; settings put global animator_duration_scale 0")
    # Direkt nach dem Start ist er überlastet, dann hängt die Oberfläche („System UI isn't responding“).
    while time.time() < ende:
        if float(g.sh("cat /proc/loadavg").split()[0]) < 6:
            try:
                b = g.baum()
            except Abbruch:  # noch keine Oberfläche
                time.sleep(2)
                continue
            if not g.finde(b, "isn't responding", teil=True):
                print("Emulator bereit")
                return
            g.tippe("Wait")
        time.sleep(2)
    print("Emulator läuft, ist aber noch ausgelastet")


def main() -> int:
    p = argparse.ArgumentParser(description="Gerätetests mit der Test-App", epilog="Einzelheiten im Kopf des Skripts")
    p.add_argument("was", nargs="*", help="start, installieren, stop oder K-Nummern")
    p.add_argument("--serial", default=f"emulator-{PORT}")
    p.add_argument("--uhr", help="Seriennummer der Uhr, für K45, K46, K60 und K69")
    p.add_argument("--alt", help="Test-App von V1.4a3 (Schema 16), für K61")
    p.add_argument("--list", action="store_true")
    p.add_argument("--gegenprobe", action="store_true", help="K4 mit pausierten Alarmen; muss rot werden")
    a = p.parse_args()
    if a.list:
        for nr, (titel, nur, _) in ABLAEUFE.items():
            print(f"{nr:4} {titel}{' (nur Emulator)' if nur else ''}")
        return 0
    if a.was == ["start"]:
        emulator_starten()
        return 0
    g = Geraet(a.serial, pausiert=a.gegenprobe)
    g.alt = a.alt
    if a.uhr:
        g.uhr = Geraet(a.uhr)
    if a.was == ["stop"]:
        g.nur_emulator("Beenden")
        g.adb("emu", "kill")
        return 0
    if a.was == ["installieren"]:
        for ziel in (g, g.uhr) if g.uhr else (g,):
            apk = UHR_APK if "watch" in ziel.sh("getprop ro.build.characteristics") else APK
            # Nur für den Hauptbenutzer, nicht in den Sicheren Ordner des S24.
            if apk == APK:
                print(apk.name, ziel.adb("install", "-r", "--user", "0", str(apk), t=240).strip())
            else:  # erst als Datei, einmal: Beim direkten Installieren über WLAN brach die Verbindung ab
                fern = "/data/local/tmp/auvilo-test.apk"
                ziel.adb("push", str(apk), fern, t=240)
                print(apk.name, ziel.sh(f"pm install -r --user 0 {fern}; rm {fern}", t=120).strip())
        return 0
    nummern = ["K4"] if a.gegenprobe else a.was or list(ABLAEUFE)
    unbekannt = [n for n in nummern if n not in ABLAEUFE]
    if unbekannt:
        sys.exit(f"unbekannt: {', '.join(unbekannt)}; siehe --list")
    fertig = threading.Event()
    if not g.emulator:
        # Sonst sperrt sich das Handy. Shift (59) bewirkt nichts, zählt aber als Bedienung; die
        # Wecktaste (224) verlängert die Displayzeit nicht.
        def wach():
            while not fertig.wait(8):
                g.sh("input keyevent 59")
        threading.Thread(target=wach, daemon=True).start()
    ergebnis = {}
    for nr in nummern:
        titel, nur, f = ABLAEUFE[nr]
        if nur and not g.emulator:
            ergebnis[nr] = "übersprungen (nur Emulator)"
            continue
        if f in (k45, k46, k60, k69) and g.uhr is None:
            ergebnis[nr] = "übersprungen (braucht --uhr)"
            continue
        if f is k61 and g.alt is None:
            ergebnis[nr] = "übersprungen (braucht --alt)"
            continue
        g.fehler, g.geprueft, g.start = [], 0, time.time()
        print(f"{nr} {titel}", flush=True)
        try:
            f(g)
        except (Abbruch, subprocess.TimeoutExpired, KeyError, IndexError, ValueError, TypeError) as e:
            g.sag(f"ABBRUCH {type(e).__name__}: {e}")
            g.fehler.append("abgebrochen")
        stand = "ROT" if g.fehler else "grün" if g.geprueft else "ROT (nichts geprüft)"
        ergebnis[nr] = f"{stand}, {g.geprueft} Prüfungen, {time.time() - g.start:.0f} s" + (f": {'; '.join(g.fehler)}" if g.fehler else "")
    fertig.set()
    if not g.emulator:
        for ziel in (g, g.uhr) if g.uhr else (g,):
            ziel.sh(f"pm clear {PAKET}")  # sonst klingelt ein Test-Reminder alle 10 min weiter
    print("\n" + "\n".join(f"{nr:4} {e}" for nr, e in ergebnis.items()))
    rot = any("ROT" in e for e in ergebnis.values())
    if a.gegenprobe and any("übersprungen" in e for e in ergebnis.values()):
        print("Gegenprobe NICHT GELAUFEN: kein Emulator")
        return 1
    if a.gegenprobe:
        print("Gegenprobe " + ("bestanden: ohne Klingeln wird K4 rot" if rot else "GESCHEITERT: K4 blieb grün"))
        return 0 if rot else 1
    return 1 if rot else 0


if __name__ == "__main__":
    sys.exit(main())
