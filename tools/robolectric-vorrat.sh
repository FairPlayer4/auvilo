#!/usr/bin/env bash
# Vorrat der Android-Jars für Robolectric (android-all-instrumented) in der CI.
#
# Maven Central drosselt die geteilten GitHub-Runner (HTTP 429). Am 2026-12-13 lehnte es
# ein Jar über fünf Minuten lang ab, trotz Gradles Wiederholung (gradle.properties). Die
# Workflows legen die Jars deshalb einmal als kleines Maven-Repository an, heben es mit
# actions/cache auf und geben es Gradle mit -ProbolectricVorrat=<ordner>
# (settings.gradle.kts). Neu geladen wird nur, wenn sich die Versionen ändern.
#
#   tools/robolectric-vorrat.sh versionen       Versionen aus app/ und wear/, für den Cache-Schlüssel
#   tools/robolectric-vorrat.sh laden <ordner>  fehlende Jars und POMs laden, per SHA-1 geprüft
#
# Lokal braucht man das nicht: Ohne die Property lädt Gradle wie bisher von Maven Central.
set -euo pipefail
cd "$(dirname "$0")/.."

# Die Versionen stehen in app/ und wear/build.gradle.kts (Liste robolectricSdk).
versionen() {
    grep -ho '"[0-9]*-robolectric-[0-9]*-i[0-9]*"' app/build.gradle.kts wear/build.gradle.kts |
        tr -d '"' | sort -u
}

# Lange Wiederholung: curl wartet ab 1 s doppelt so lange (höchstens 10 min) und
# beachtet Retry-After; zusammen höchstens 20 min je Datei.
hole() {
    curl -fsSL --retry 12 --retry-all-errors --retry-max-time 1200 -o "$2" "$1"
}

laden() {
    local ziel="$1" basis="https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented"
    local v d datei
    for v in $(versionen); do
        d="$ziel/org/robolectric/android-all-instrumented/$v"
        mkdir -p "$d"
        for datei in "android-all-instrumented-$v.pom" "android-all-instrumented-$v.jar"; do
            [ -f "$d/$datei" ] && continue
            echo "lade $datei"
            hole "$basis/$v/$datei" "$d/$datei.teil"
            hole "$basis/$v/$datei.sha1" "$d/$datei.sha1"
            # KRITISCH: Nur eine Datei mit passender Prüfsumme kommt in den Vorrat (und damit in den Cache).
            echo "$(cut -c1-40 "$d/$datei.sha1")  $d/$datei.teil" | sha1sum -c --quiet
            mv "$d/$datei.teil" "$d/$datei"
        done
    done
}

case "${1:-}" in
    versionen) versionen | paste -sd _ ;;
    laden) laden "${2:?Zielordner fehlt}" ;;
    *) echo "Aufruf: $0 versionen | laden <ordner>" >&2; exit 2 ;;
esac
