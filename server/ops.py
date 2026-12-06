"""Odkrywanie tożsamości przez OPS, tylko dla oznaczonych duplikatów (docs/OPS_INTEGRACJA.md).

Telefon dokleja do rekordu `id_enc` = RSA-OAEP-SHA256(klucz publiczny OPS, "NAZWISKO|IMIĘ|RRRR-MM-DD"),
base64url bez '='. Serwer trzyma `id_enc` w osobnej tabeli i NIE odsyła go innym punktom.
Odszyfrować można tylko rekordy aktywnej flagi (ta sama osoba, ten sam zasób, ponad limit).
Każda próba trafia do dziennika (kto, kiedy, powód) — bez danych osobowych w dzienniku.

Klucz prywatny: plik PEM poza repo, domyślnie ~/.config/raz/ops_private.pem (zmienna RAZ_OPS_KEY).
Generowanie: python3 ops_demo.py klucz
Biblioteka `cryptography` jest potrzebna tylko do odszyfrowania; bez niej serwer działa, a reveal zwraca 503.
"""

import base64
import binascii
import os
import re
import sqlite3
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, ConfigDict, Field, StrictStr

KEY_PATH = Path(os.environ.get("RAZ_OPS_KEY", Path.home() / ".config" / "raz" / "ops_private.pem"))
MAX_ID_ENC = 1024  # RSA-4096 daje 683 znaki base64url; więcej to błąd albo śmieci

SCHEMA = """
CREATE TABLE IF NOT EXISTS ops_identity (
    record_id TEXT NOT NULL PRIMARY KEY,
    id_enc TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS ops_audit (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    ts TEXT NOT NULL,
    operator TEXT NOT NULL,
    reason TEXT NOT NULL,
    fp TEXT NOT NULL,
    resource TEXT NOT NULL,
    records INTEGER NOT NULL,
    result TEXT NOT NULL
);
"""


class RevealRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    fp: StrictStr
    resource: StrictStr
    operator: StrictStr = Field(min_length=2, max_length=80)
    reason: StrictStr = Field(min_length=5, max_length=300)


def _utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def _b64u_decode(value: str) -> bytes:
    return base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))


def valid_id_enc(value: str) -> bool:
    if not value or len(value) > MAX_ID_ENC or not re.fullmatch(r"[A-Za-z0-9_-]+", value):
        return False
    try:
        _b64u_decode(value)
    except (binascii.Error, ValueError):
        return False
    return True


def save_identity(db: sqlite3.Connection, record_id: str, id_enc: str) -> None:
    """Wywoływane z /api/v1/sync w tej samej transakcji, co zapis rekordu."""
    if not valid_id_enc(id_enc):
        raise HTTPException(422, "Nieprawidłowe pole id_enc")
    db.execute("INSERT OR IGNORE INTO ops_identity(record_id, id_enc) VALUES (?, ?)", (record_id, id_enc))


def init_schema(db_path) -> None:
    db = sqlite3.connect(Path(db_path), timeout=15)
    try:
        db.executescript(SCHEMA)
    finally:
        db.close()


def _load_private_key():
    try:
        from cryptography.hazmat.primitives import serialization
    except ImportError:
        raise HTTPException(503, "Brak biblioteki cryptography na serwerze (sudo apt install python3-cryptography)") from None
    if not KEY_PATH.exists():
        raise HTTPException(503, f"Brak klucza OPS ({KEY_PATH}); wygeneruj: python3 ops_demo.py klucz")
    return serialization.load_pem_private_key(KEY_PATH.read_bytes(), password=None)


def _decrypt(private_key, id_enc: str) -> dict | None:
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding
    try:
        plain = private_key.decrypt(
            _b64u_decode(id_enc),
            padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None),
        ).decode("utf-8")
    except Exception:  # zły klucz, uszkodzony szyfrogram, zły padding po stronie telefonu
        return None
    parts = plain.split("|")
    if len(parts) != 3:
        return None
    return {"family_name": parts[0], "given_name": parts[1], "birth_date": parts[2]}


def status() -> dict:
    try:
        import cryptography  # noqa: F401
    except ImportError:
        return {"enabled": False, "reason": "brak biblioteki cryptography"}
    if not KEY_PATH.exists():
        return {"enabled": False, "reason": "brak klucza OPS na serwerze"}
    return {"enabled": True, "reason": None}


def create_router(db_path, points: dict, resources: dict) -> APIRouter:
    path = Path(db_path).resolve()
    init_schema(path)
    router = APIRouter(prefix="/api/v1/ops")

    @contextmanager
    def database():
        db = sqlite3.connect(path, timeout=15, isolation_level=None)
        db.row_factory = sqlite3.Row
        try:
            db.execute("BEGIN IMMEDIATE")
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    @router.get("/status")
    def get_status():
        return status()

    @router.post("/reveal")
    def reveal(payload: RevealRequest):
        if not re.fullmatch(r"[A-Za-z0-9_-]{22}", payload.fp) or payload.resource not in resources:
            raise HTTPException(422, "Nieprawidłowy odcisk lub zasób")
        private_key = _load_private_key()
        with database() as db:
            # Ta sama definicja flagi co w GET /api/v1/state: aktywne ISSUE/RESERVE ponad limit.
            rows = db.execute(
                "SELECT r.id, r.point_id, r.kind, r.source, r.device_ts, i.id_enc "
                "FROM records r LEFT JOIN ops_identity i ON i.record_id = r.id "
                "WHERE r.fp = ? AND r.resource = ? AND r.kind IN ('ISSUE', 'RESERVE') "
                "AND NOT EXISTS (SELECT 1 FROM records v WHERE v.kind='VOID' AND v.ref=r.id) "
                "ORDER BY r.server_seq",
                (payload.fp, payload.resource),
            ).fetchall()
            flagged = len(rows) > resources[payload.resource]["limit"]
            result = "ODKRYTO" if flagged else "ODMOWA: brak aktywnej flagi"
            db.execute(
                "INSERT INTO ops_audit(ts, operator, reason, fp, resource, records, result) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                (_utc_now(), payload.operator.strip(), payload.reason.strip(), payload.fp,
                 payload.resource, len(rows) if flagged else 0, result),
            )
        if not flagged:
            raise HTTPException(403, "Tożsamość można odkryć tylko dla aktywnej flagi duplikatu")

        out = []
        for row in rows:
            identity = _decrypt(private_key, row["id_enc"]) if row["id_enc"] else None
            out.append({
                "point_id": row["point_id"],
                "org": points.get(row["point_id"], {}).get("org", row["point_id"]),
                "kind": row["kind"], "source": row["source"], "device_ts": row["device_ts"],
                "identity": identity,
                "note": None if identity else ("brak zaszyfrowanych danych" if not row["id_enc"] else "nie da się odszyfrować"),
            })
        return {"records": out}

    @router.get("/audit")
    def audit(limit: int = 50):
        limit = max(1, min(limit, 500))
        db = sqlite3.connect(path, timeout=15)
        db.row_factory = sqlite3.Row
        try:
            entries = [dict(r) for r in db.execute(
                "SELECT ts, operator, reason, fp, resource, records, result FROM ops_audit "
                "ORDER BY id DESC LIMIT ?", (limit,))]
        finally:
            db.close()
        return {"entries": entries}

    return router
