"""Referencja odcisku v1 (docs/KONTRAKTY.md §4). Kotlin w aplikacji MUSI dawać te same wyniki.
Użycie: python3 shared/fp.py            -> sprawdza shared/fp_vectors.json
"""
import base64, datetime, hashlib, hmac, json, os, re, sys, unicodedata

_SPECIAL = str.maketrans({"Ł": "L", "ł": "l"})

def norm(s: str) -> str:
    s = unicodedata.normalize("NFKD", s.translate(_SPECIAL))
    s = "".join(c for c in s if not unicodedata.combining(c)).upper()
    return re.sub(r"[^A-Z0-9]+", " ", s).strip()

def first_word(s: str) -> str:
    n = norm(s)
    return n.split(" ")[0] if n else ""

def canonical(family: str, given: str, birth_date: str) -> str:
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", birth_date):
        raise ValueError("birth_date: RRRR-MM-DD")
    return f"v1|{norm(family)}|{first_word(given)}|{birth_date}"

def fingerprint(key: bytes, family: str, given: str, birth_date: str) -> str:
    d = hmac.new(key, canonical(family, given, birth_date).encode(), hashlib.sha256).digest()[:16]
    return base64.urlsafe_b64encode(d).rstrip(b"=").decode()

def mrz_names(field: str):
    """'NOWAK<<ANNA<MARIA' -> ('NOWAK', 'ANNA MARIA')"""
    fam, _, giv = field.partition("<<")
    return fam.replace("<", " ").strip(), giv.replace("<", " ").strip()

def mrz_date(yymmdd: str, today: datetime.date | None = None) -> str:
    today = today or datetime.date.today()
    yy = int(yymmdd[:2]); cur = today.year % 100
    year = 1900 + yy if yy > cur else 2000 + yy
    return f"{year}-{yymmdd[2:4]}-{yymmdd[4:6]}"

def b64u(s: str) -> bytes:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))

if __name__ == "__main__":
    data = json.load(open(os.path.join(os.path.dirname(__file__), "fp_vectors.json"), encoding="utf-8"))
    key = b64u(data["key_b64u"]); bad = 0
    for v in data["vectors"]:
        if "mrz_names" in v:
            fam, giv = mrz_names(v["mrz_names"]); bd = mrz_date(v["mrz_birth"], datetime.date(2026, 12, 6))
        else:
            fam, giv, bd = v["family_name"], v["given_name"], v["birth_date"]
        c, f = canonical(fam, giv, bd), fingerprint(key, fam, giv, bd)
        if c != v["canonical"] or f != v["fp"]:
            bad += 1; print("FAIL", v["id"], c, f)
    print("OK" if not bad else f"{bad} FAIL"); sys.exit(1 if bad else 0)
