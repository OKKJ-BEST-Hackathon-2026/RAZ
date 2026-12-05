"""Testy kontraktu hubu, bez telefonu i bez modyfikacji bazy demo."""

import sqlite3
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from app import ACTION, HERE, create_app

AUTH = {"Authorization": f"Bearer {ACTION['token']}"}
FP = "1n4qMAH1oJXtyq6ErZRRbQ"
OTHER_FP = "xWZ_nr7YnCSQXch4YXHIQQ"
EMPTY = {"issued": [], "last_sync": {}, "flags": []}


@pytest.fixture
def client(tmp_path):
    with TestClient(create_app(tmp_path / "test.db")) as api:
        yield api


def record(point="P-A", *, kind="ISSUE", ref=None, fp=FP, resource="OSUSZACZ"):
    return {"id": str(uuid4()), "point_id": point, "kind": kind, "ref": ref,
            "fp": fp, "resource": resource,
            "source": "EUDI" if point == "P-A" else "MANUAL",
            "device_ts": "2026-12-06T09:14:03Z"}


def sync(client, point, cursor=0, records=()):
    response = client.post("/api/v1/sync", headers=AUTH,
                           json={"point_id": point, "cursor": cursor, "records": list(records)})
    assert response.status_code == 200, response.text
    return response.json()


def state(client):
    response = client.get("/api/v1/state")
    assert response.status_code == 200
    return response.json()


def test_empty_state_and_panel(client):
    assert state(client) == EMPTY
    assert client.get("/").content == (HERE / "static/index.html").read_bytes()
    assert client.get("/static/mock_state.json").status_code == 200


def test_retry_is_idempotent(client):
    a = record()
    first = sync(client, "P-A", records=[a])
    retry = sync(client, "P-A", records=[a, a])
    assert first["accepted"] == retry["accepted"] == [a["id"]]
    assert first["cursor"] == retry["cursor"] == 1
    assert retry["records"] == []
    assert sync(client, "P-B")["records"] == [a]
    assert state(client)["issued"] == [{"resource": "OSUSZACZ", "org": "OPS", "count": 1}]


def test_cursor_excludes_own_records_and_returns_only_new(client):
    a, b = record(), record("P-B")
    first = sync(client, "P-A", records=[a])
    second = sync(client, "P-B", records=[b])
    assert second["records"] == [a]
    assert second["cursor"] == 2
    assert set(second["last_sync"]) == {"P-A", "P-B"}
    assert all(t.endswith("Z") for t in second["last_sync"].values())
    received = sync(client, "P-A", first["cursor"])
    assert received["records"] == [b]
    assert received["cursor"] == 2
    assert sync(client, "P-A", received["cursor"])["records"] == []
    # Kursor rośnie także przy samych własnych nowych rekordach.
    new = record("P-A", fp=OTHER_FP)
    assert sync(client, "P-A", 2, [new])["cursor"] == 3
    assert sync(client, "P-B", 2)["records"] == [new]


def test_duplicate_decision_and_void(client):
    a, b = record(), record("P-B")
    sync(client, "P-A", records=[a])
    assert state(client)["flags"] == []
    sync(client, "P-B", records=[b])
    result = state(client)
    assert result["flags"] == [{"fp": FP, "resource": "OSUSZACZ", "decision": None,
                               "records": [
                                   {"point_id": "P-A", "org": "OPS", "kind": "ISSUE", "device_ts": a["device_ts"]},
                                   {"point_id": "P-B", "org": "CARITAS", "kind": "ISSUE", "device_ts": b["device_ts"]},
                               ]}]
    assert {row["org"]: row["count"] for row in result["issued"]} == {"OPS": 1, "CARITAS": 1}
    for status in ("WYJASNIONE", "KOLIZJA", "NADUZYCIE"):
        response = client.post("/api/v1/decision", json={"fp": FP, "resource": "OSUSZACZ", "status": status})
        assert response.status_code == 200
        assert state(client)["flags"][0]["decision"] == status
    void = record("P-B", kind="VOID", ref=b["id"])
    sync(client, "P-B", 2, [void])
    assert state(client)["flags"] == []
    assert state(client)["issued"] == [{"resource": "OSUSZACZ", "org": "OPS", "count": 1}]
    assert sync(client, "P-A", 2)["records"] == [void]


def test_void_before_issue_and_reservations(client):
    a = record(kind="RESERVE", resource="AGREGAT")
    b = record("P-B", resource="AGREGAT")
    void = record("P-B", kind="VOID", ref=b["id"], resource="AGREGAT")
    sync(client, "P-A", records=[a])
    sync(client, "P-B", records=[void, b])
    assert state(client)["issued"] == []
    assert state(client)["flags"] == []
    c = record("P-B", resource="AGREGAT")
    sync(client, "P-B", records=[c])
    assert state(client)["issued"] == [{"resource": "AGREGAT", "org": "CARITAS", "count": 1}]
    assert [r["kind"] for r in state(client)["flags"][0]["records"]] == ["RESERVE", "ISSUE"]


def test_other_people_and_resources_do_not_conflict(client):
    sync(client, "P-A", records=[record(), record(resource="AGREGAT")])
    sync(client, "P-B", records=[record("P-B", fp=OTHER_FP)])
    assert state(client)["flags"] == []


def test_token_and_invalid_payloads(client):
    data = {"point_id": "P-A", "cursor": 0, "records": [record()]}
    for headers in ({}, {"Authorization": "Bearer wrong"}):
        assert client.post("/api/v1/sync", json=data, headers=headers).status_code == 401
    assert client.post("/api/v1/reset").status_code == 401
    bad = [record("P-B"), dict(record(), fp="incorrect"), dict(record(), resource="UNKNOWN"),
           dict(record(), id="not-uuid"), dict(record(), device_ts="invalid"),
           dict(record(), kind="VOID"), dict(record(), family_name="NOT_FOR_STORAGE")]
    for invalid in bad:
        response = client.post("/api/v1/sync", headers=AUTH,
                               json=dict(data, records=[record(), invalid]))
        assert response.status_code == 422
        assert "NOT_FOR_STORAGE" not in response.text
    for changes in ({"point_id": "UNKNOWN"}, {"cursor": -1}, {"cursor": "0"}):
        assert client.post("/api/v1/sync", headers=AUTH, json=dict(data, **changes)).status_code == 422
    assert client.post("/api/v1/decision", json={"fp": FP, "resource": "OSUSZACZ", "status": "UNKNOWN"}).status_code == 422
    assert state(client) == EMPTY


def test_reset_and_persistence(tmp_path):
    path = tmp_path / "persist.db"
    a, b = record(), record("P-B")
    with TestClient(create_app(path)) as client:
        sync(client, "P-A", records=[a])
        sync(client, "P-B", records=[b])
        client.post("/api/v1/decision", json={"fp": FP, "resource": "OSUSZACZ", "status": "KOLIZJA"})
    with TestClient(create_app(path)) as client:
        assert state(client)["flags"][0]["decision"] == "KOLIZJA"
        assert sync(client, "P-A", 1)["records"] == [b]
        assert client.post("/api/v1/reset", headers=AUTH).status_code == 200
        assert state(client) == EMPTY
        assert sync(client, "P-A")["cursor"] == 0
        sync(client, "P-A", records=[a])
        sync(client, "P-B", records=[b])
        assert state(client)["flags"][0]["decision"] is None
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT COUNT(*) FROM records").fetchone()[0] == 2
        assert db.execute("SELECT server_seq FROM records ORDER BY server_seq").fetchall() == [(1,), (2,)]
