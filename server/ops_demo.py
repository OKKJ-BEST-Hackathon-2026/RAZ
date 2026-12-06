"""Narzędzie demo dla odkrywania tożsamości przez OPS (docs/OPS_INTEGRACJA.md).

Uruchamiaj z katalogu server/:
  python3 ops_demo.py klucz            # tworzy klucz OPS (poza repo) i wypisuje klucz publiczny do action.json
  python3 ops_demo.py publiczny        # ponownie wypisuje klucz publiczny z istniejącego klucza
  python3 ops_demo.py wyslij [URL]     # punkty A i B wydają agregat tej samej osobie, z polem id_enc
                                       # (działa dopiero po integracji w app.py, patrz OPS_INTEGRACJA.md)
Nie resetuje bazy i nie rusza danych z demo.sh.
Wysyłka wymaga RAZ_CODE_A i RAZ_CODE_B albo RAZ_LEGACY_TOKEN.
"""

import base64
import json
import os
import sys
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "shared"))
import fp as fpmod  # noqa: E402  shared/fp.py — referencja odcisku

from ops import KEY_PATH  # noqa: E402

ACTION = json.loads((HERE.parent / "shared" / "action.json").read_text(encoding="utf-8"))
# Osoba testowa (fikcyjna). Inna niż w demo.sh, żeby nie mieszać danych.
PERSON = ("Kowalska", "Anna", "1975-03-14")


def b64u(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def public_b64u(private_key) -> str:
    der = private_key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return b64u(der)


def load_key():
    if not KEY_PATH.exists():
        sys.exit(f"Brak klucza {KEY_PATH}. Najpierw: python3 ops_demo.py klucz")
    return serialization.load_pem_private_key(KEY_PATH.read_bytes(), password=None)


def cmd_klucz():
    if KEY_PATH.exists():
        print(f"Klucz już istnieje: {KEY_PATH} (nie nadpisuję).")
        key = load_key()
    else:
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        KEY_PATH.parent.mkdir(parents=True, exist_ok=True)
        KEY_PATH.write_bytes(key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        KEY_PATH.chmod(0o600)
        print(f"Zapisano klucz prywatny OPS: {KEY_PATH} (poza repo, nie commitować).")
    print("\nKlucz publiczny do shared/action.json:")
    print(f'  "ops_public_key_b64u": "{public_b64u(key)}"')


def cmd_publiczny():
    print(public_b64u(load_key()))


def encrypt(public_key, family, given, birth) -> str:
    plain = f"{family}|{given}|{birth}".encode("utf-8")
    return b64u(public_key.encrypt(
        plain, padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)))


def point_code(point):
    env = {"P-A": "RAZ_CODE_A", "P-B": "RAZ_CODE_B"}[point]
    code = os.environ.get(env) or os.environ.get("RAZ_LEGACY_TOKEN")
    if not code:
        sys.exit(f"Ustaw {env} albo RAZ_LEGACY_TOKEN.")
    return code


def post(base, point, records):
    body = json.dumps({"point_id": point, "cursor": 0, "records": records}).encode()
    req = urllib.request.Request(f"{base}/api/v1/sync", data=body, method="POST", headers={
        "Content-Type": "application/json", "Authorization": f"Bearer {point_code(point)}"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        detail = e.read().decode(errors="replace")
        hint = " (sprawdź kod tego punktu)" if e.code == 401 else ""
        sys.exit(f"Błąd {e.code}: {detail}{hint}")


def cmd_wyslij(base):
    base = base.rstrip("/")
    # Sprawdź oba kody przed wysłaniem pierwszego wydania.
    for point in ("P-A", "P-B"):
        point_code(point)
    pub = load_key().public_key()
    family, given, birth = PERSON
    fp = fpmod.fingerprint(fpmod.b64u(ACTION["hmac_key_b64u"]), family, given, birth)
    now = datetime.now(timezone.utc).replace(microsecond=0)
    for point, source, minutes in (("P-A", "EUDI", 12), ("P-B", "MANUAL", 3)):
        ts = (now.timestamp() - minutes * 60)
        record = {
            "id": str(uuid.uuid4()), "point_id": point, "kind": "ISSUE", "ref": None, "fp": fp,
            "resource": "AGREGAT", "source": source,
            "device_ts": datetime.fromtimestamp(ts, timezone.utc).isoformat().replace("+00:00", "Z"),
            "id_enc": encrypt(pub, family, given, birth),
        }
        res = post(base, point, [record])
        print(f"{point}: przyjęto {len(res['accepted'])} rekord(y)")
    print(f"\nGotowe. Panel powinien pokazać flagę: Agregat, pseudonim {fp[:8]}…")


if __name__ == "__main__":
    args = sys.argv[1:]
    if args[:1] == ["klucz"]:
        cmd_klucz()
    elif args[:1] == ["publiczny"]:
        cmd_publiczny()
    elif args[:1] == ["wyslij"]:
        cmd_wyslij(args[1] if len(args) > 1 else "http://127.0.0.1:8000")
    else:
        print(__doc__)
