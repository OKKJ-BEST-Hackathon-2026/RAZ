"""Integracja B z routerem OPS. Klucze i baza są wyłącznie tymczasowe."""

import json
import sqlite3

import pytest
from fastapi.testclient import TestClient
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

import ops
from app import create_app
from ops_demo import encrypt, public_b64u
from setup_ops import configure
from test_app import AUTH, RESET_AUTH, FP, OTHER_FP, record, sync, state

PERSON = ("Żółć", "Łukasz", "1975-03-14")
IDENTITY = dict(zip(("family_name", "given_name", "birth_date"), PERSON))
REVEAL = {"fp": FP, "resource": "AGREGAT", "operator": "OPS demo", "reason": "Weryfikacja duplikatu"}


@pytest.fixture
def key(tmp_path, monkeypatch):
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    path = tmp_path / "private.pem"
    path.write_bytes(private.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption()))
    monkeypatch.setattr(ops, "KEY_PATH", path)
    return private


def encrypted(key, point="P-A", **kwargs):
    return dict(record(point, resource="AGREGAT", **kwargs), id_enc=encrypt(key.public_key(), *PERSON))


def reveal(client, **kwargs):
    return client.post("/api/v1/ops/reveal", json=dict(REVEAL, **kwargs))


def audit(client):
    return client.get("/api/v1/ops/audit").json()["entries"]


def test_ops_reveal_only_active_duplicate_and_no_identity_leak(tmp_path, key):
    path = tmp_path / "hub.db"
    with TestClient(create_app(path)) as client:
        assert client.get("/api/v1/ops/status").json()["enabled"] is True
        a, b = encrypted(key), encrypted(key, "P-B", kind="RESERVE")
        sync(client, "P-A", records=[a])
        assert reveal(client).status_code == 403
        response = sync(client, "P-B", records=[b])
        assert response["records"] == [{k: v for k, v in a.items() if k != "id_enc"}]
        assert "id_enc" not in json.dumps(sync(client, "P-A"))
        assert "id_enc" not in json.dumps(state(client))
        assert len(state(client)["flags"]) == 1
        result = reveal(client)
        assert result.status_code == 200
        assert [r["identity"] for r in result.json()["records"]] == [IDENTITY, IDENTITY]
        assert reveal(client, fp=OTHER_FP).status_code == 403
        sync(client, "P-B", records=[record("P-B", kind="VOID", ref=b["id"], resource="AGREGAT")])
        assert state(client)["flags"] == []
        assert reveal(client).status_code == 403
        entries = audit(client)
        assert [e["result"] for e in entries] == ["ODMOWA: brak aktywnej flagi", "ODMOWA: brak aktywnej flagi", "ODKRYTO", "ODMOWA: brak aktywnej flagi"]
        assert entries[2]["records"] == 2
        for value in (*PERSON, a["id_enc"], b["id_enc"]):
            assert value not in json.dumps(entries, ensure_ascii=False)
    with sqlite3.connect(path) as db:
        assert "id_enc" not in {r[1] for r in db.execute("PRAGMA table_info(records)")}
        assert dict(db.execute("SELECT record_id, id_enc FROM ops_identity")) == {a["id"]: a["id_enc"], b["id"]: b["id_enc"]}


def test_ops_retry_backfills_and_keeps_first_ciphertext(tmp_path, key):
    path = tmp_path / "hub.db"
    a = record(resource="AGREGAT")
    enc = encrypt(key.public_key(), *PERSON)
    with TestClient(create_app(path)) as client:
        assert sync(client, "P-A", records=[dict(a, id_enc=None)])["cursor"] == 1
        assert sync(client, "P-A", records=[dict(a, id_enc=enc)])["cursor"] == 1
        assert sync(client, "P-A", records=[dict(a, id_enc=encrypt(key.public_key(), *PERSON))])["cursor"] == 1
        assert sync(client, "P-B")["records"] == [a]
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT id_enc FROM ops_identity").fetchall() == [(enc,)]


@pytest.mark.parametrize("invalid", ["", "abc", "A" * 341, "A" * 341 + "B", "A" * 342 + "=", "!" * 342, 123])
def test_bad_ciphertext_rejects_whole_batch(tmp_path, key, invalid):
    path = tmp_path / "hub.db"
    with TestClient(create_app(path)) as client:
        good = encrypted(key)
        bad = dict(record(resource="AGREGAT"), id_enc=invalid)
        response = client.post("/api/v1/sync", headers=AUTH, json={"point_id": "P-A", "cursor": 0, "records": [good, bad]})
        assert response.status_code == 422
        assert good["id_enc"] not in response.text
        assert state(client)["issued"] == []
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT COUNT(*) FROM ops_identity").fetchone()[0] == 0


def test_void_ciphertext_rejected_and_null_accepted(tmp_path, key):
    with TestClient(create_app(tmp_path / "hub.db")) as client:
        a = encrypted(key)
        sync(client, "P-A", records=[a])
        void = record(kind="VOID", ref=a["id"], resource="AGREGAT")
        bad = dict(void, id_enc=a["id_enc"])
        assert client.post("/api/v1/sync", headers=AUTH, json={"point_id": "P-A", "cursor": 0, "records": [bad]}).status_code == 422
        assert sync(client, "P-A", records=[dict(void, id_enc=None)])["accepted"] == [void["id"]]
        assert state(client)["issued"] == []


def test_collision_rolls_back_ciphertexts(tmp_path, key):
    path = tmp_path / "hub.db"
    with TestClient(create_app(path)) as client:
        a = record(resource="AGREGAT")
        sync(client, "P-A", records=[a])
        resp = client.post("/api/v1/sync", headers=AUTH, json={"point_id": "P-A", "cursor": 0, "records": [encrypted(key), dict(a, fp=OTHER_FP, id_enc=encrypt(key.public_key(), *PERSON))]})
        assert resp.status_code == 409
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT COUNT(*) FROM records").fetchone()[0] == 1
        assert db.execute("SELECT COUNT(*) FROM ops_identity").fetchone()[0] == 0


def test_reset_removes_ciphertexts_preserves_audit_and_backup(tmp_path, key):
    path = tmp_path / "hub.db"
    with TestClient(create_app(path, allow_reset=True)) as client:
        a, b = encrypted(key), encrypted(key, "P-B")
        sync(client, "P-A", records=[a])
        sync(client, "P-B", records=[b])
        assert reveal(client).status_code == 200
        assert client.post("/api/v1/reset", headers=RESET_AUTH).status_code == 200
        assert len(audit(client)) == 1
        assert reveal(client).status_code == 403
        assert sync(client, "P-A", records=[record()])["cursor"] == 3
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT COUNT(*) FROM ops_identity").fetchone()[0] == 0
    with sqlite3.connect(next(tmp_path.glob("*.before-reset-*.db"))) as db:
        assert db.execute("SELECT COUNT(*) FROM ops_identity").fetchone()[0] == 2


def test_ops_no_key_does_not_block_sync(tmp_path, monkeypatch):
    monkeypatch.setattr(ops, "KEY_PATH", tmp_path / "missing.pem")
    with TestClient(create_app(tmp_path / "hub.db")) as client:
        assert client.get("/api/v1/ops/status").json()["enabled"] is False
        assert reveal(client).status_code == 503
        assert sync(client, "P-A", records=[record()])["cursor"] == 1


def test_key_setup_idempotent_and_refuses_mismatch(tmp_path):
    path, cfg = tmp_path / "private.pem", tmp_path / "action.json"
    cfg.write_text('{"token":"demo"}', encoding="utf-8")
    public = configure(path, cfg)
    before = path.read_bytes()
    assert json.loads(cfg.read_text()) == {"token": "demo", "ops_public_key_b64u": public}
    assert public_b64u(serialization.load_pem_private_key(before, password=None)) == public
    assert configure(path, cfg) == public
    assert path.read_bytes() == before
    with pytest.raises(ValueError):
        configure(tmp_path / "missing.pem", cfg)
    other = tmp_path / "other.json"
    other.write_text('{"ops_public_key_b64u":"different"}', encoding="utf-8")
    with pytest.raises(ValueError):
        configure(path, other)
    assert path.read_bytes() == before
    assert json.loads(other.read_text())["ops_public_key_b64u"] == "different"
