"""Jednorazowa konfiguracja OPS na laptopie serwera (python setup_ops.py).

Klucz prywatny pozostaje poza repo. Aktualizuje tylko shared/action.json;
identyczny plik musi następnie skopiować osoba A do zasobów Androida.
Nie zastępuje istniejącej pary kluczy ani skonfigurowanego klucza publicznego.
"""

import json
import os
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from ops import KEY_PATH
from ops_demo import public_b64u

ROOT = Path(__file__).resolve().parent.parent
ACTION_PATH = ROOT / "shared" / "action.json"


def configure(key_path: Path, action_path: Path) -> str:
    key_path = key_path.expanduser().resolve()
    if key_path.is_relative_to(ROOT):
        raise ValueError("Klucz prywatny musi znajdować się poza repozytorium")
    action = json.loads(action_path.read_text(encoding="utf-8"))
    configured = action.get("ops_public_key_b64u")
    if key_path.exists():
        key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
    else:
        if configured:
            raise ValueError("Brak prywatnego klucza odpowiadającego konfiguracji; odzyskaj klucz zamiast generować nowy")
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        key_path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                serialization.NoEncryption())
        # O_EXCL zapobiega nadpisaniu klucza, 0600 chroni go już od chwili utworzenia.
        fd = os.open(key_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "wb") as stream:
            stream.write(pem)
    if not isinstance(key, rsa.RSAPrivateKey) or key.key_size != 2048:
        raise ValueError("Wymagany klucz prywatny RSA-2048")
    public = public_b64u(key)
    if configured and configured != public:
        raise ValueError("Klucz prywatny nie pasuje do action.json; nie zmieniono konfiguracji")
    if configured != public:
        action["ops_public_key_b64u"] = public
        action_path.write_text(json.dumps(action, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return public


if __name__ == "__main__":
    try:
        public = configure(KEY_PATH, ACTION_PATH)
    except (OSError, ValueError, TypeError) as exc:
        raise SystemExit(f"Konfiguracja OPS nieudana: {exc}") from None
    print(f"Klucz prywatny OPS: {KEY_PATH.expanduser().resolve()} (nie commitować)")
    print(f"Zaktualizowano: {ACTION_PATH}")
    print(f'"ops_public_key_b64u": "{public}"')
    print("A: skopiuj shared/action.json do android/verifierApp/src/commonMain/composeResources/files/aid/action.json przed buildem APK.")
