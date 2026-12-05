"""Hub synchronizacji RAZ (demo). Kontrakt: docs/KONTRAKTY.md §3, §5–7.

Uruchomienie z server/: uvicorn app:app --host 0.0.0.0 --port 8000
RAZ_DB_PATH pozwala wskazać inny plik SQLite (domyślnie server/raz.db).
Token chroni synchronizację i reset demo; panel działa w zaufanej sieci demo.
"""

import json
import os
import re
import secrets
import sqlite3
from collections import Counter, defaultdict
from contextlib import asynccontextmanager, contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Literal
from uuid import UUID

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, ConfigDict, Field, StrictInt, StrictStr

HERE = Path(__file__).resolve().parent
with (HERE.parent / "shared" / "action.json").open(encoding="utf-8") as file:
    ACTION = json.load(file)
POINTS = {p["id"]: p for p in ACTION["points"]}
RESOURCES = {r["code"]: r for r in ACTION["resources"]}
RECORD_FIELDS = "id, point_id, kind, ref, fp, resource, source, device_ts"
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


class SyncRequest(Payload):
    point_id: StrictStr
    cursor: StrictInt = Field(ge=0, le=2**63 - 1)
    records: list[Record]


class DecisionRequest(Payload):
    fp: StrictStr
    resource: StrictStr
    status: Literal["WYJASNIONE", "KOLIZJA", "NADUZYCIE"]


def require_token(authorization: str | None) -> None:
    expected = f"Bearer {ACTION['token']}"
    if not secrets.compare_digest((authorization or "").encode(), expected.encode()):
        raise HTTPException(401, "Nieprawidłowy token", headers={"WWW-Authenticate": "Bearer"})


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


def create_app(db_path: str | Path | None = None) -> FastAPI:
    """Oddzielna baza dla testów; domyślna baza jest trwała między restartami."""
    path = Path(db_path or os.environ.get("RAZ_DB_PATH", HERE / "raz.db")).resolve()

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
        require_token(authorization)
        if payload.point_id not in POINTS:
            raise HTTPException(422, "Nieznany punkt")
        # Najpierw walidacja całej paczki; nie zapisujemy części błędnego żądania.
        for record in payload.records:
            validate_record(record, payload.point_id)

        with database(write=True) as db:
            seq = db.execute("SELECT COALESCE(MAX(server_seq), 0) FROM records").fetchone()[0]
            accepted = []
            for record in payload.records:
                inserted = db.execute(
                    "INSERT OR IGNORE INTO records (" + RECORD_FIELDS + ", server_seq) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (record.id, record.point_id, record.kind, record.ref, record.fp,
                     record.resource, record.source, record.device_ts, seq + 1),
                )
                if inserted.rowcount:
                    seq += 1
                # Powtórnie wysłany identyfikator również jest potwierdzany.
                if record.id not in accepted:
                    accepted.append(record.id)

            db.execute(
                "INSERT INTO sync_state(point_id, last_sync) VALUES (?, ?) "
                "ON CONFLICT(point_id) DO UPDATE SET last_sync=excluded.last_sync",
                (payload.point_id, utc_now()),
            )
            # server_seq jest wewnętrzny; rekordy na łączu mają format z §3.
            records = [dict(row) for row in db.execute(
                "SELECT " + RECORD_FIELDS + " FROM records "
                "WHERE point_id != ? AND server_seq > ? ORDER BY server_seq",
                (payload.point_id, payload.cursor),
            )]
            return {"accepted": accepted, "records": records, "cursor": seq,
                    "last_sync": read_last_sync(db)}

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
    def reset(authorization: str | None = Header(default=None)):
        # Tylko demo: usuwa dane hubu; profile telefonu trzeba wyczyścić osobno.
        require_token(authorization)
        with database(write=True) as db:
            for table in ("records", "sync_state", "decisions"):
                db.execute("DELETE FROM " + table)
        return {"ok": True}

    @api.get("/", include_in_schema=False)
    def index():
        return FileResponse(HERE / "static" / "index.html")

    api.mount("/static", StaticFiles(directory=HERE / "static"), name="static")
    return api


app = create_app()
