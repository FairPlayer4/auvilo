#!/usr/bin/env bash
# Erzeugt app/src/androidTest/assets/xwing-vektoren.json mit Go in Docker (main.go).
# Die Go-Version kommt aus dem Backend (../avlreminder-backend/server/go.mod), wie dort
# in der CI.
set -euo pipefail
repo="$(cd "$(dirname "$0")/../.." && pwd)"
go_v="$(sed -n 's/^go \([0-9.]*\)$/\1/p' "$repo/../avlreminder-backend/server/go.mod")"
[ -n "$go_v" ] || { echo "Go-Version nicht in ../avlreminder-backend/server/go.mod gefunden" >&2; exit 1; }
MSYS_NO_PATHCONV=1 docker run --rm -v "$repo:/repo" -w /repo/tools/xwing-vektoren \
  -e GOFLAGS=-mod=mod -e GOTOOLCHAIN=local "golang:$go_v" \
  go run . /repo/app/src/androidTest/assets/xwing-vektoren.json
echo "geschrieben: app/src/androidTest/assets/xwing-vektoren.json (Go $go_v)"
