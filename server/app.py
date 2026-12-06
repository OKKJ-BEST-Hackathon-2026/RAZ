"""Hub synchronizacji RAZ (demo). Kontrakt: docs/KONTRAKTY.md §3, §5–7.

Uruchomienie za proxy HTTPS: uvicorn app:app --host 127.0.0.1 --port 8000
RAZ_DB_PATH pozwala wskazać inny plik SQLite (domyślnie server/raz.db).
Kody punktów chronią sync; RAZ_ADMIN_TOKEN chroni reset. Panel chroni proxy.
Synchronizacja odsyła pełną historię innych punktów (scalanie po UUID).
Reset domyślnie wyłączony: RAZ_ALLOW_RESET=1 + X-RAZ-Confirm-Reset: reset.
Przed resetem tworzona jest kopia SQLite obok bazy.
"""

import json
import logging
import os
import re
import secrets
import sqlite3
import tempfile
from collections import Counter, defaultdict
from contextlib import asynccontextmanager, closing, contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Literal
from uuid import UUID

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, ConfigDict, Field, StrictInt, StrictStr

import ops
import make_codes

HERE = Path(__file__).resolve().parent
with (HERE.parent / "shared" / "action.json").open(encoding="utf-8") as file:
    ACTION = json.load(file)
POINTS = {p["id"]: p for p in ACTION["points"]}
RESOURCES = {r["code"]: r for r in ACTION["resources"]}
RECORD_FIELDS = "id, point_id, kind, ref, fp, resource, source, device_ts"
FIELDS = RECORD_FIELDS.split(", ")
LOG = logging.getLogger("uvicorn.error")
SCHEMA = """
CREATE TABLE IF NOT EXISTS records (
    id TEXT NOT NULL PRIMARY KEY,
    point_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    ref TEXT,
    fp TEXT NOT NULL,
    resource TEXT NOT NULL,
    source TEXT NOT NULL,
    device_ts TEXT NOT NULL,
    server_seq INTEGER NOT NULL UNIQUE
);
CREATE INDEX IF NOT EXISTS records_ref ON records(kind, ref);
CREATE INDEX IF NOT EXISTS records_id_nocase ON records(id COLLATE NOCASE);
CREATE TABLE IF NOT EXISTS sequence_state (
    singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
    last_seq INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS sync_state (
    point_id TEXT NOT NULL PRIMARY KEY,
    last_sync TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS decisions (
    fp TEXT NOT NULL,
    resource TEXT NOT NULL,
    status TEXT NOT NULL,
    PRIMARY KEY (fp, resource)
);
"""


class Payload(BaseModel):
    # Nie przyjmujemy dodatkowych pól, np. danych osobowych z portfela.
    model_config = ConfigDict(extra="forbid")


class Record(Payload):
    id: StrictStr
    point_id: StrictStr
    kind: Literal["ISSUE", "RESERVE", "VOID"]
    ref: StrictStr | None = None
    fp: StrictStr
    resource: StrictStr
    source: Literal["EUDI", "EID_NFC", "MANUAL"]
    device_ts: StrictStr
    # Szyfrogram OPS jest przechowywany osobno; RECORD_FIELDS pozostaje bez zmian.
    id_enc: StrictStr | None = None


class SyncRequest(Payload):
    point_id: StrictStr
    cursor: StrictInt = Field(ge=0, le=2**63 - 1)
    records: list[Record]


class DecisionRequest(Payload):
    fp: StrictStr
    resource: StrictStr
    status: Literal["WYJASNIONE", "KOLIZJA", "NADUZYCIE"]


def load_codes() -> dict[str, str]:
    path = make_codes.codes_path()
    try:
        codes = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(codes, dict) or any(
            not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{64}", value)
            for value in codes.values()
        ):
            raise ValueError("Nieprawidłowy format skrótów")
        return codes
    except (OSError, ValueError):
        LOG.warning("[AUTH] Brak lub nieprawidłowy plik kodów punktów; kody wyłączone (tylko opcjonalny legacy).")
        return {}


def bearer(authorization: str | None) -> str | None:
    if authorization is None:
        return None
    scheme, sep, value = authorization.partition(" ")
    return value.strip() if sep and scheme.lower() == "bearer" and value.strip() else None


def require_point(authorization: str | None, point_id: str, codes: dict[str, str]) -> None:
    code = bearer(authorization)
    if code is not None:
        legacy = os.environ.get("RAZ_LEGACY_TOKEN")
        if legacy and secrets.compare_digest(code.encode(), legacy.encode()):
            return
        normalized = make_codes.norm(code)
        expected = codes.get(point_id)
        if expected and make_codes.valid_code(normalized) and secrets.compare_digest(
            make_codes.code_hash(point_id, normalized), expected
        ):
            return
    raise HTTPException(401, "Kod nie pasuje do punktu", headers={"WWW-Authenticate": "Bearer"})


def require_admin(authorization: str | None) -> None:
    token = bearer(authorization)
    expected = os.environ.get("RAZ_ADMIN_TOKEN")
    if not expected or token is None or not secrets.compare_digest(token.encode(), expected.encode()):
        raise HTTPException(401, "Nieprawidłowy token administratora", headers={"WWW-Authenticate": "Bearer"})


def validate_key(fp: str, resource: str) -> None:
    if not re.fullmatch(r"[A-Za-z0-9_-]{22}", fp) or resource not in RESOURCES:
        raise HTTPException(422, "Nieprawidłowy odcisk lub zasób")


def valid_uuid(value: str) -> bool:
    try:
        return str(UUID(value)) == value.lower()
    except (ValueError, AttributeError):
        return False


def validate_record(record: Record, point_id: str) -> None:
    if record.point_id != point_id:
        raise HTTPException(422, "Rekord należy do innego punktu")
    validate_key(record.fp, record.resource)
    if not valid_uuid(record.id):
        raise HTTPException(422, "Nieprawidłowy identyfikator rekordu")
    if record.id_enc is not None:
        # RSA-2048: dokładnie 256 bajtów, 342 znaki base64url bez paddingu.
        if (record.kind == "VOID" or len(record.id_enc) != 342
                or not ops.valid_id_enc(record.id_enc)
                or record.id_enc[-1] not in "AQgw"):
            raise HTTPException(422, "Nieprawidłowe pole id_enc")
    if record.kind == "VOID":
        if not record.ref or not valid_uuid(record.ref) or record.ref.lower() == record.id.lower():
            raise HTTPException(422, "VOID wymaga identyfikatora anulowanego rekordu")
    elif record.ref is not None:
        raise HTTPException(422, "Pole ref jest dozwolone tylko dla VOID")
    try:
        # Kotlin Instant może podać nanosekundy; Python 3.10 akceptuje 6 cyfr.
        stamp = re.fullmatch(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:\d{2})", record.device_ts)
        if not stamp:
            raise ValueError
        whole, fraction, zone = stamp.groups()
        fraction = (fraction or "").ljust(6, "0")[:6]
        datetime.fromisoformat(f"{whole}.{fraction}{zone.replace('Z', '+00:00')}")
    except (ValueError, OverflowError):
        raise HTTPException(422, "Nieprawidłowy czas urządzenia") from None


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def read_last_sync(db: sqlite3.Connection) -> dict:
    return {row["point_id"]: row["last_sync"] for row in db.execute(
        "SELECT point_id, last_sync FROM sync_state ORDER BY point_id"
    )}


def create_app(db_path: str | Path | None = None, *, allow_reset: bool | None = None) -> FastAPI:
    """Oddzielna baza dla testów; domyślna baza jest trwała między restartami."""
    path = Path(db_path or os.environ.get("RAZ_DB_PATH", HERE / "raz.db")).resolve()
    codes = load_codes()
    reset_enabled = os.environ.get("RAZ_ALLOW_RESET") == "1" if allow_reset is None else allow_reset

    def sequence(db: sqlite3.Connection) -> int:
        # Migracja istniejącej bazy bez utraty rekordów i bez cofania licznika.
        db.execute("INSERT OR IGNORE INTO sequence_state VALUES (1, 0)")
        db.execute("UPDATE sequence_state SET last_seq = MAX(last_seq, "
                   "(SELECT COALESCE(MAX(server_seq), 0) FROM records)) WHERE singleton = 1")
        return db.execute("SELECT last_seq FROM sequence_state WHERE singleton = 1").fetchone()[0]

    def backup_before_reset() -> None:
        # Osobne połączenie odczytu: transakcja resetu trzyma blokadę zapisu,
        # więc kopia przedstawia ostatni zatwierdzony stan przed usunięciem.
        fd, name = tempfile.mkstemp(prefix=f"{path.stem}.before-reset-", suffix=".db", dir=path.parent)
        os.close(fd)
        try:
            with closing(sqlite3.connect(path, timeout=15)) as source, closing(sqlite3.connect(name)) as target:
                source.backup(target)
        except BaseException:
            Path(name).unlink(missing_ok=True)
            raise


    @contextmanager
    def database(write: bool = False):
        # Osobne połączenie na żądanie, wspólna migawka dla całej odpowiedzi.
        db = sqlite3.connect(path, timeout=15, isolation_level=None)
        db.row_factory = sqlite3.Row
        try:
            db.executescript(SCHEMA)
            db.execute("BEGIN IMMEDIATE" if write else "BEGIN")
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    @asynccontextmanager
    async def lifespan(_api: FastAPI):
        # Błąd dostępu do SQLite wykrywamy już przy uruchomieniu serwera.
        with database():
            pass
        yield

    api = FastAPI(title="RAZ — synchronizacja", version="1.0", lifespan=lifespan)

    @api.exception_handler(RequestValidationError)
    async def invalid_payload(_request: Request, _exc: RequestValidationError):
        # Domyślna odpowiedź Pydantic potrafi zwrócić odrzucone dane wejściowe.
        return JSONResponse(status_code=422, content={"detail": "Nieprawidłowy format żądania"})

    @api.post("/api/v1/sync")
    def sync(payload: SyncRequest, authorization: str | None = Header(default=None)):
        if payload.point_id not in POINTS:
            raise HTTPException(422, "Nieznany punkt")
        require_point(authorization, payload.point_id, codes)
        # Najpierw walidacja całej paczki; nie zapisujemy części błędnego żądania.
        try:
            for record in payload.records:
                validate_record(record, payload.point_id)
        except HTTPException:
            LOG.warning("[SYNC] point=%s rejected=validation received=%d cursor_in=%d",
                        payload.point_id, len(payload.records), payload.cursor)
            raise

        with database(write=True) as db:
            seq = sequence(db)
            accepted = {}  # unikatowe potwierdzenia, kolejność żądania
            inserted_count = 0
            for record in payload.records:
                values = tuple(getattr(record, field) for field in FIELDS)
                existing = db.execute(
                    "SELECT " + RECORD_FIELDS + " FROM records WHERE id = ? COLLATE NOCASE",
                    (record.id,),
                ).fetchall()
                if existing:
                    # Identyczny retry jest bezpieczny. Inna treść lub wariant
                    # zapisu tego samego UUID nie może dostać fałszywego ACK.
                    if len(existing) != 1 or tuple(existing[0]) != values:
                        LOG.warning("[SYNC] point=%s rejected=uuid_conflict received=%d cursor_in=%d",
                                    payload.point_id, len(payload.records), payload.cursor)
                        raise HTTPException(409, "Kolizja identyfikatora rekordu; paczka nie została zapisana")
                else:
                    seq += 1
                    db.execute(
                        "INSERT INTO records (" + RECORD_FIELDS + ", server_seq) "
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", (*values, seq),
                    )
                    inserted_count += 1
                # Także retry może uzupełnić brakujący szyfrogram. Pierwszy zapis wygrywa.
                if record.id_enc is not None:
                    ops.save_identity(db, record.id, record.id_enc)
                accepted[record.id] = None
            db.execute("UPDATE sequence_state SET last_seq = ? WHERE singleton = 1", (seq,))

            db.execute(
                "INSERT INTO sync_state(point_id, last_sync) VALUES (?, ?) "
                "ON CONFLICT(point_id) DO UPDATE SET last_sync=excluded.last_sync",
                (payload.point_id, utc_now()),
            )
            # Pełna historia innych punktów: stary kursor nie blokuje pobierania.
            # AidStore scala po UUID; nie zmieniamy formatu odpowiedzi ani filtra punktu.
            records = [dict(row) for row in db.execute(
                "SELECT " + RECORD_FIELDS + " FROM records "
                "WHERE point_id != ? ORDER BY server_seq", (payload.point_id,),
            )]
            total = db.execute("SELECT COUNT(*) FROM records").fetchone()[0]
            result = {"accepted": list(accepted), "records": records, "cursor": seq,
                      "last_sync": read_last_sync(db)}
        LOG.info("[SYNC] point=%s received=%d inserted=%d retries=%d returned=%d "
                 "cursor_in=%d cursor_out=%d total=%d", payload.point_id,
                 len(payload.records), inserted_count, len(payload.records) - inserted_count,
                 len(records), payload.cursor, seq, total)
        return result

    @api.get("/api/v1/config")
    def config():
        # Jawna część konfiguracji akcji dla panelu: bez klucza HMAC, tokenu i klucza OPS.
        return {
            "action_id": ACTION["action_id"],
            "action_name": ACTION.get("action_name", ACTION["action_id"]),
            "points": [{k: p[k] for k in ("id", "name", "org", "stock") if k in p}
                       for p in ACTION["points"]],
            "resources": [{k: r[k] for k in ("code", "name", "limit", "expensive", "max_age_h") if k in r}
                          for r in ACTION["resources"]],
        }

    @api.get("/api/v1/state")
    def state():
        with database() as db:
            # VOID może przyjść przed rekordem, który anuluje (kolejność z §5).
            active = db.execute(
                "SELECT r.fp, r.resource, r.point_id, r.kind, r.device_ts "
                "FROM records r WHERE r.kind IN ('ISSUE', 'RESERVE') "
                "AND NOT EXISTS (SELECT 1 FROM records v WHERE v.kind='VOID' AND v.ref=r.id) "
                "ORDER BY r.server_seq"
            ).fetchall()
            decisions = {(r["fp"], r["resource"]): r["status"] for r in db.execute(
                "SELECT fp, resource, status FROM decisions"
            )}
            last_sync = read_last_sync(db)

        counts = Counter()
        groups = defaultdict(list)
        for record in active:
            org = POINTS[record["point_id"]]["org"]
            if record["kind"] == "ISSUE":
                counts[(record["resource"], org)] += 1
            groups[(record["fp"], record["resource"])].append({
                "point_id": record["point_id"], "org": org,
                "kind": record["kind"], "device_ts": record["device_ts"],
            })
        issued = [{"resource": resource, "org": org, "count": count}
                  for (resource, org), count in sorted(counts.items())]
        flags = [{"fp": fp, "resource": resource, "records": records,
                  "decision": decisions.get((fp, resource))}
                 for (fp, resource), records in sorted(groups.items())
                 if len(records) > RESOURCES[resource]["limit"]]
        return {"issued": issued, "last_sync": last_sync, "flags": flags}

    @api.post("/api/v1/decision")
    def decision(payload: DecisionRequest):
        validate_key(payload.fp, payload.resource)
        with database(write=True) as db:
            db.execute(
                "INSERT INTO decisions(fp, resource, status) VALUES (?, ?, ?) "
                "ON CONFLICT(fp, resource) DO UPDATE SET status=excluded.status",
                (payload.fp, payload.resource, payload.status),
            )
        return {"ok": True}

    @api.post("/api/v1/reset")
    def reset(authorization: str | None = Header(default=None),
              x_raz_confirm_reset: str | None = Header(default=None)):
        # Tylko demo: usuwa dane hubu; profile telefonu trzeba wyczyścić osobno.
        require_admin(authorization)
        if not reset_enabled:
            raise HTTPException(403, "Reset jest wyłączony (RAZ_ALLOW_RESET=1 tylko w trybie demo)")
        if x_raz_confirm_reset != "reset":
            raise HTTPException(400, "Reset wymaga nagłówka X-RAZ-Confirm-Reset: reset")
        with database(write=True) as db:
            sequence(db)
            backup_before_reset()
            # Usuń szyfrogramy razem z rekordami; zachowaj dziennik audytu OPS.
            for table in ("ops_identity", "records", "sync_state", "decisions"):
                db.execute("DELETE FROM " + table)
        LOG.warning("[RESET] hub cleared; backup created; sequence preserved")
        return {"ok": True}

    @api.get("/", include_in_schema=False)
    def index():
        return FileResponse(HERE / "static" / "index.html")

    api.include_router(ops.create_router(path, POINTS, RESOURCES))
    api.mount("/static", StaticFiles(directory=HERE / "static"), name="static")
    return api


app = create_app()
