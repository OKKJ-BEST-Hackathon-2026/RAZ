"""Generowanie kodów punktów RAZ. Na dysku zapisujemy tylko skróty."""

import argparse
import hashlib
import json
import os
import re
import secrets
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ACTION = json.loads((HERE.parent / "shared" / "action.json").read_text(encoding="utf-8"))
ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def norm(code: str) -> str:
    return re.sub(r"[\s-]", "", code).upper()


def valid_code(code: str) -> bool:
    return len(code) == 12 and all(c in ALPHABET for c in code)


def code_hash(point_id: str, code: str) -> str:
    return hashlib.sha256(f"{ACTION['action_id']}|{point_id}|{norm(code)}".encode("utf-8")).hexdigest()


def codes_path() -> Path:
    return Path(os.environ.get("RAZ_CODES_PATH", HERE / "point_codes.json"))


def write_hashes(path: Path, hashes: dict[str, str], *, force: bool = False) -> None:
    # Plik tymczasowy w tym samym katalogu, uprawnienia 0600; publikacja atomowa.
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, name = tempfile.mkstemp(prefix=".point_codes-", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as file:
            json.dump(hashes, file, indent=2)
            file.write("\n")
        if force:
            os.replace(name, path)
        else:
            # Bez nadpisania nawet przy dwóch równoczesnych uruchomieniach.
            os.link(name, path)
    finally:
        Path(name).unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--force", action="store_true", help="Jawnie zastąp wszystkie istniejące kody")
    args = parser.parse_args()
    hashes, cards, used = {}, [], set()
    for point in ACTION["points"]:
        while True:
            raw = "".join(secrets.choice(ALPHABET) for _ in range(12))
            if raw not in used:
                used.add(raw)
                break
        hashes[point["id"]] = code_hash(point["id"], raw)
        code = "-".join(raw[i:i + 4] for i in range(0, 12, 4))
        cards.append(f"{point['id']}  {point['name']:<20} {code}")
    try:
        write_hashes(codes_path(), hashes, force=args.force)
    except FileExistsError:
        parser.exit(1, "Plik kodów już istnieje. Użyj --force tylko przy świadomej rotacji kodów.\n")
    print("\n".join(cards))
    print("Zapisano skróty. Przekaż kody bezpiecznie punktom i zrestartuj serwer.")


if __name__ == "__main__":
    main()
