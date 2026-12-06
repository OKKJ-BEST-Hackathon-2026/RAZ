"""Testy kontraktu hubu, bez telefonu i bez modyfikacji bazy demo."""

import sqlite3
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from app import ACTION, HERE, create_app

AUTH = {"Authorization": f"Bearer {ACTION['token']}"}
RESET_AUTH = dict(AUTH, **{"X-RAZ-Confirm-Reset": "reset"})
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


def test_full_history_excludes_own_records(client):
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
    assert sync(client, "P-A", received["cursor"])["records"] == [b]
    # Kursor rośnie także przy samych własnych nowych rekordach.
    new = record("P-A", fp=OTHER_FP)
    assert sync(client, "P-A", 2, [new])["cursor"] == 3
    assert sync(client, "P-B", 2)["records"] == [a, new]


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
    assert sync(client, "P-A", 2)["records"] == [b, void]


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
    with TestClient(create_app(path, allow_reset=True)) as client:
        assert state(client)["flags"][0]["decision"] == "KOLIZJA"
        assert sync(client, "P-A", 1)["records"] == [b]
        assert client.post("/api/v1/reset", headers=AUTH).status_code == 400
        assert client.post("/api/v1/reset", headers=RESET_AUTH).status_code == 200
        assert state(client) == EMPTY
        assert sync(client, "P-A")["cursor"] == 2
        sync(client, "P-A", records=[a])
        sync(client, "P-B", records=[b])
        assert state(client)["flags"][0]["decision"] is None
    with sqlite3.connect(path) as db:
        assert db.execute("SELECT COUNT(*) FROM records").fetchone()[0] == 2
        assert db.execute("SELECT server_seq FROM records ORDER BY server_seq").fetchall() == [(3,), (4,)]

    backups = list(tmp_path.glob("persist.before-reset-*.db"))
    assert len(backups) == 1
    with sqlite3.connect(backups[0]) as db:
        assert db.execute("SELECT COUNT(*) FROM records").fetchone()[0] == 2
        assert db.execute("SELECT status FROM decisions").fetchone()[0] == "KOLIZJA"


def test_stale_cursor_recovers_all_remote_records(client):
    records = [record("P-B") for _ in range(120)]
    sync(client, "P-B", records=records)
    for cursor in (0, 40, 120, 999999, 2**63 - 1):
        reply = sync(client, "P-A", cursor)
        assert reply["records"] == records
        assert reply["cursor"] == len(records)
    assert state(client)["issued"] == [{"resource": "OSUSZACZ", "org": "CARITAS", "count": 120}]


def test_uuid_collision_rolls_back_whole_batch(client):
    a = record()
    sync(client, "P-A", records=[a])
    for changed in (dict(a, fp=OTHER_FP), dict(a, id=a["id"].upper(), fp=OTHER_FP)):
        response = client.post("/api/v1/sync", headers=AUTH, json={
            "point_id": "P-A", "cursor": 1, "records": [record(), changed]})
        assert response.status_code == 409
        assert "accepted" not in response.json()
        assert a["id"] not in response.text
        assert sync(client, "P-B")["records"] == [a]
    assert sync(client, "P-A", records=[a])["cursor"] == 1


def test_collision_inside_batch(client):
    a = record()
    reply = client.post("/api/v1/sync", headers=AUTH, json={
        "point_id": "P-A", "cursor": 0, "records": [a, dict(a, resource="AGREGAT")]})
    assert reply.status_code == 409
    assert state(client) == EMPTY
    assert sync(client, "P-A", records=[a])["cursor"] == 1


def test_reset_disabled_by_default(tmp_path):
    with TestClient(create_app(tmp_path / "safe.db", allow_reset=False)) as client:
        a = record()
        sync(client, "P-A", records=[a])
        assert client.post("/api/v1/reset", headers=RESET_AUTH).status_code == 403
        assert sync(client, "P-B")["records"] == [a]
    assert not list(tmp_path.glob("*.before-reset-*.db"))


def test_reset_preserves_cursor_and_allows_new_sync(tmp_path):
    path = tmp_path / "reset.db"
    with TestClient(create_app(path, allow_reset=True)) as client:
        old = [record("P-B") for _ in range(5)]
        sync(client, "P-B", records=old)
        cursor = sync(client, "P-A")["cursor"]
        assert client.post("/api/v1/reset", headers=RESET_AUTH).status_code == 200
    with TestClient(create_app(path)) as client:
        new = record("P-B")
        assert sync(client, "P-B", cursor, [new])["cursor"] == cursor + 1
        assert sync(client, "P-A", cursor)["records"] == [new]


def test_concurrent_sync_and_lost_response_retry(client):
    batches = [(point, [record(point) for _ in range(10)])
               for point in ("P-A", "P-B") for _ in range(3)]
    with ThreadPoolExecutor(max_workers=6) as pool:
        replies = list(pool.map(lambda item: sync(client, item[0], records=item[1]), batches))
    assert all(len(r["accepted"]) == 10 for r in replies)
    for point in ("P-A", "P-B"):
        expected = {r["id"] for p, batch in batches if p != point for r in batch}
        reply = sync(client, point, 999)
        assert {r["id"] for r in reply["records"]} == expected
        assert reply["cursor"] == 60
    # Symulacja utraconej odpowiedzi: telefon ponawia całą paczkę.
    point, batch = batches[0]
    reply = sync(client, point, records=batch)
    assert reply["accepted"] == [r["id"] for r in batch]
    assert reply["cursor"] == 60


def test_legacy_database_migration(tmp_path):
    path = tmp_path / "legacy.db"
    a = record("P-B")
    with TestClient(create_app(path)) as client:
        sync(client, "P-B", records=[a])
    with sqlite3.connect(path) as db:
        db.execute("DROP TABLE sequence_state")
        db.execute("UPDATE records SET server_seq=42")
    with TestClient(create_app(path, allow_reset=True)) as client:
        assert sync(client, "P-A", 100)["records"] == [a]
        assert client.post("/api/v1/reset", headers=RESET_AUTH).status_code == 200
        assert sync(client, "P-A", records=[record()])["cursor"] == 43


def test_sync_logging_does_not_expose_record_data(client, caplog):
    import logging
    a = record()
    with caplog.at_level(logging.INFO, logger="uvicorn.error"):
        sync(client, "P-A", records=[a])
        sync(client, "P-A", records=[a])
    assert "inserted=1" in caplog.text and "retries=1" in caplog.text
    assert a["fp"] not in caplog.text and a["id"] not in caplog.text
