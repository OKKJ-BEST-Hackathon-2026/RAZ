#!/usr/bin/env sh
# B5: symulacja dwóch punktów offline. UWAGA: resetuje bazę pod wskazanym URL.
# Uruchom serwer: cd server && uvicorn app:app --host 0.0.0.0 --port 8000
# Z dowolnego katalogu: sh server/demo.sh [http://IP:8000] (ścieżka względem cwd).
# Po demo panel pokazuje flagę; reset hubu nie czyści lokalnych profili telefonu.
set -eu
BASE=${1:-http://127.0.0.1:8000}
BASE=${BASE%/}
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
TOKEN=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["token"])' "$HERE/../shared/action.json")

post() {
    curl --fail --silent --show-error -X POST "$BASE/api/v1/$1" \
        -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
        --data "$2"
    printf '\n'
}

printf '\n--- Reset bazy DEMO ---\n'
post reset '{}'
printf '\n--- A: wydanie offline, synchronizacja ---\n'
post sync '{"point_id":"P-A","cursor":0,"records":[{"id":"00000000-0000-4000-8000-000000000001","point_id":"P-A","kind":"ISSUE","ref":null,"fp":"1n4qMAH1oJXtyq6ErZRRbQ","resource":"OSUSZACZ","source":"EUDI","device_ts":"2026-12-06T09:14:03Z"}]}'
printf '\n--- B: niezależne wydanie tej samej osobie, synchronizacja ---\n'
post sync '{"point_id":"P-B","cursor":0,"records":[{"id":"00000000-0000-4000-8000-000000000002","point_id":"P-B","kind":"ISSUE","ref":null,"fp":"1n4qMAH1oJXtyq6ErZRRbQ","resource":"OSUSZACZ","source":"MANUAL","device_ts":"2026-12-06T09:15:00Z"}]}'
printf '\n--- A: pobranie wydania z B ---\n'
post sync '{"point_id":"P-A","cursor":1,"records":[]}'
printf '\n--- Stan panelu (oczekiwana jedna flaga) ---\n'
curl --fail --silent --show-error "$BASE/api/v1/state" | python3 -m json.tool
