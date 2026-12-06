"""Testy nie korzystają z kodów, tokenów ani bazy wdrożeniowej."""
import json
import os
import tempfile
from pathlib import Path

import pytest

from make_codes import code_hash

TEST_CODES = {"P-A": "ABCD-EFGH-JKLM", "P-B": "NPQR-STUV-WXYZ"}
ADMIN_TOKEN = "test-only-admin-not-a-point-code"


def pytest_configure(config):
    # Sam import app tworzy schemat OPS. Odizoluj go przed kolekcją testów.
    config._raz_test_tmp = tempfile.TemporaryDirectory(prefix="raz-pytest-")
    config._raz_original_env = {key: os.environ.get(key) for key in ("RAZ_DB_PATH", "RAZ_CODES_PATH")}
    directory = Path(config._raz_test_tmp.name)
    os.environ["RAZ_DB_PATH"] = str(directory / "import.db")
    os.environ["RAZ_CODES_PATH"] = str(directory / "point_codes.json")


def pytest_unconfigure(config):
    for key, value in config._raz_original_env.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value
    config._raz_test_tmp.cleanup()


@pytest.fixture(autouse=True)
def point_auth(tmp_path, monkeypatch):
    path = tmp_path / "point_codes.json"
    path.write_text(json.dumps({point: code_hash(point, code) for point, code in TEST_CODES.items()}), encoding="utf-8")
    monkeypatch.setenv("RAZ_CODES_PATH", str(path))
    monkeypatch.setenv("RAZ_ADMIN_TOKEN", ADMIN_TOKEN)
    monkeypatch.delenv("RAZ_LEGACY_TOKEN", raising=False)
    monkeypatch.delenv("RAZ_ALLOW_RESET", raising=False)
    return path
