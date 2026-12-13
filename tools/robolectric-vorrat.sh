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
#                                               (Maven Central, sonst Googles Spiegel davon)
#
# Lokal braucht man das nicht: Ohne die Property lädt Gradle wie bisher von Maven Central.
set -euo pipefail
cd "$(dirname "$0")/.."

# Die Versionen stehen in app/ und wear/build.gradle.kts (Liste robolectricSdk).
versionen() {
    grep -ho '"[0-9]*-robolectric-[0-9]*-i[0-9]*"' app/build.gradle.kts wear/build.gradle.kts |
        tr -d '"' | sort -u
}

# Zuerst Maven Central, dann Googles Spiegel davon. Am 2026-12-13 gab curl beim 429 von
# Maven Central sofort auf, ohne Wiederholung (vermutlich ein Retry-After über
# --retry-max-time); längeres Warten dort hilft also nicht verlässlich.
quellen=(
    https://repo.maven.apache.org/maven2
    https://maven-central.storage-download.googleapis.com/maven2
)

# curl wartet ab 1 s doppelt so lange und beachtet Retry-After; höchstens 5 min je Datei.
hole() {
    curl -fsSL --retry 5 --retry-all-errors --retry-max-time 300 -o "$2" "$1"
}

# Lädt <pfad> aus der ersten Quelle, die Datei und passende SHA-1 liefert.
hole_geprueft() {
    local pfad="$1" ziel="$2" q
    for q in "${quellen[@]}"; do
        # KRITISCH: Nur eine Datei mit passender Prüfsumme kommt in den Vorrat (und damit in den Cache).
        if hole "$q/$pfad" "$ziel.teil" && hole "$q/$pfad.sha1" "$ziel.sha1" &&
            echo "$(cut -c1-40 "$ziel.sha1")  $ziel.teil" | sha1sum -c --quiet; then
            mv "$ziel.teil" "$ziel"
            echo "  aus $q"
            return 0
        fi
        echo "  nicht aus $q"
    done
    rm -f "$ziel.teil" "$ziel.sha1"
    return 1
}

laden() {
    local ziel="$1" v d datei
    for v in $(versionen); do
        d="$ziel/org/robolectric/android-all-instrumented/$v"
        mkdir -p "$d"
        for datei in "android-all-instrumented-$v.pom" "android-all-instrumented-$v.jar"; do
            [ -f "$d/$datei" ] && continue
            echo "lade $datei"
            hole_geprueft "org/robolectric/android-all-instrumented/$v/$datei" "$d/$datei"
        done
    done
}

case "${1:-}" in
    versionen) versionen | paste -sd _ ;;
    laden) laden "${2:?Zielordner fehlt}" ;;
    *) echo "Aufruf: $0 versionen | laden <ordner>" >&2; exit 2 ;;
esac
