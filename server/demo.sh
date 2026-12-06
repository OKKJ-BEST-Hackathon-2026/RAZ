#!/usr/bin/env sh
# B5: symulacja dwóch punktów offline.
# sh server/demo.sh — osobny lokalny serwer i tymczasowa baza, bez resetu danych telefonu.
# RAZ_DEMO_RESET=1 sh server/demo.sh http://IP:8000 — świadomy reset wskazanego
# hubu demo (serwer musi mieć RAZ_ALLOW_RESET=1; przed resetem tworzy kopię bazy).
# Zwykła baza raz.db nie jest używana przez domyślne demo.
# Wymaga RAZ_CODE_A i RAZ_CODE_B lub RAZ_LEGACY_TOKEN.
# Reset zewnętrzny wymaga odrębnego RAZ_ADMIN_TOKEN; za Caddy użyj lokalnego URL na VPS.
set -eu
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PYTHON=${PYTHON:-python3}
CODE_A=${RAZ_CODE_A:-${RAZ_LEGACY_TOKEN:-}}
CODE_B=${RAZ_CODE_B:-${RAZ_LEGACY_TOKEN:-}}
if [ -z "$CODE_A" ] || [ -z "$CODE_B" ]; then
    printf '%s\n' 'Ustaw RAZ_CODE_A i RAZ_CODE_B lub RAZ_LEGACY_TOKEN.' >&2
    exit 2
fi

if [ "$#" -gt 1 ]; then
    printf '%s\n' 'Użycie: demo.sh [URL serwera demo]' >&2
    exit 2
fi

if [ "$#" -eq 1 ]; then
    if [ "${RAZ_DEMO_RESET:-0}" != 1 ]; then
        printf '%s\n' 'Odmowa resetu zewnętrznej bazy. Użyj demo bez URL lub jawnie ustaw RAZ_DEMO_RESET=1.' >&2
        exit 2
    fi
    BASE=${1%/}
    case "$BASE" in
        http://*|https://*) ;;
        *) printf '%s\n' 'Nieprawidłowy URL serwera.' >&2; exit 2 ;;
    esac
    if [ -z "${RAZ_ADMIN_TOKEN:-}" ]; then
        printf '%s\n' 'Reset wymaga RAZ_ADMIN_TOKEN.' >&2
        exit 2
    fi
    printf '\n--- Świadomy reset wskazanej bazy DEMO (z kopią) ---\n'
    curl --fail --silent --show-error --max-time 30 -X POST "$BASE/api/v1/reset" \
        -H "Authorization: Bearer $RAZ_ADMIN_TOKEN" -H 'X-RAZ-Confirm-Reset: reset' \
        -H 'Content-Type: application/json' --data '{}'
    printf '\n'
else
    TMP=$(mktemp -d)
    PID=''
    cleanup() {
        if [ -n "$PID" ]; then
            kill "$PID" 2>/dev/null || true
            wait "$PID" 2>/dev/null || true
        fi
        rm -rf -- "$TMP"
    }
    trap cleanup EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    # Lokalny serwer ma własne skróty z podanych kodów; plik wdrożeniowy pozostaje nietknięty.
    (
        cd "$HERE"
        RAZ_CODES_PATH="$TMP/point_codes.json" "$PYTHON" - <<'PYCODE'
import os
import make_codes

hashes = {}
for point, var in (("P-A", "RAZ_CODE_A"), ("P-B", "RAZ_CODE_B")):
    code = os.environ.get(var)
    if code:
        if not make_codes.valid_code(make_codes.norm(code)):
            raise SystemExit(f"Nieprawidłowy format {var}")
        hashes[point] = make_codes.code_hash(point, code)
make_codes.write_hashes(make_codes.codes_path(), hashes)
PYCODE
    )
    # Port 0 wybiera wolny port w systemie. Uvicorn raportuje faktyczny port.
    (
        cd "$HERE"
        RAZ_DB_PATH="$TMP/demo.db" RAZ_CODES_PATH="$TMP/point_codes.json" RAZ_ALLOW_RESET=0 \
            exec "$PYTHON" -m uvicorn app:app --host 127.0.0.1 --port 0 --log-level info
    ) > "$TMP/server.log" 2>&1 &
    PID=$!
    PORT=''
    i=0
    while [ "$i" -lt 100 ]; do
        if ! kill -0 "$PID" 2>/dev/null; then
            cat "$TMP/server.log" >&2
            exit 1
        fi
        PORT=$(sed -n 's/.*Uvicorn running on http:\/\/127\.0\.0\.1:\([0-9][0-9]*\).*/\1/p' "$TMP/server.log" | tail -n 1)
        if [ -n "$PORT" ]; then break; fi
        i=$((i + 1))
        sleep 0.1
    done
    if [ -z "$PORT" ]; then
        cat "$TMP/server.log" >&2
        printf '%s\n' 'Nie udało się uruchomić serwera demo.' >&2
        exit 1
    fi
    BASE="http://127.0.0.1:$PORT"
    printf '\n--- Izolowane demo: %s (baza tymczasowa, bez resetu) ---\n' "$BASE"
fi

post() {
    curl --fail --silent --show-error --max-time 30 -X POST "$BASE/api/v1/sync" \
        -H "Authorization: Bearer $1" -H 'Content-Type: application/json' \
        --data "$2"
    printf '\n'
}

printf '\n--- A: wydanie offline, synchronizacja ---\n'
post "$CODE_A" '{"point_id":"P-A","cursor":0,"records":[{"id":"00000000-0000-4000-8000-000000000001","point_id":"P-A","kind":"ISSUE","ref":null,"fp":"1n4qMAH1oJXtyq6ErZRRbQ","resource":"OSUSZACZ","source":"EUDI","device_ts":"2026-12-06T09:14:03Z"}]}'
printf '\n--- B: niezależne wydanie tej samej osobie, synchronizacja ---\n'
post "$CODE_B" '{"point_id":"P-B","cursor":0,"records":[{"id":"00000000-0000-4000-8000-000000000002","point_id":"P-B","kind":"ISSUE","ref":null,"fp":"1n4qMAH1oJXtyq6ErZRRbQ","resource":"OSUSZACZ","source":"MANUAL","device_ts":"2026-12-06T09:15:00Z"}]}'
printf '\n--- A: pobranie wydania z B ---\n'
post "$CODE_A" '{"point_id":"P-A","cursor":1,"records":[]}'
printf '\n--- Stan panelu (oczekiwana jedna flaga) ---\n'
STATE=$(curl --fail --silent --show-error --max-time 30 "$BASE/api/v1/state")
printf '%s\n' "$STATE" | "$PYTHON" -m json.tool
