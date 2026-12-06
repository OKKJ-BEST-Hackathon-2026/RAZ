"""Mierzy, ile bajtów zajmuje prawdziwa synchronizacja w JSON i w paczce RAZ1.

Źródła (prawdziwe rekordy, nic nie jest generowane):
  python3 lora/measure.py server/raz.db              baza serwera po synchronizacji (np. po server/demo.sh)
  python3 lora/measure.py records-P-A.jsonl          plik profilu zgrany z telefonu (adb ... run-as)
  python3 lora/measure.py sync.json                  ciało POST /api/v1/sync albo lista rekordów
Opcje:
  --text     wypisuje tylko paczki tekstowe RAZ1 (do wklejenia w SMS / czat Meshtastic)
  --created  czas utworzenia paczki (domyślnie: czas ostatniego rekordu punktu)
"""

from __future__ import annotations

import argparse
import json
import math
import sqlite3
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from compact import (  # noqa: E402
    HEADER, MAC_LEN, MESHTASTIC_OVERHEAD, MESHTASTIC_PAYLOAD, MESHTASTIC_TEXT, PREFIX, SMS_GSM7_SINGLE,
    Codec, lora_airtime_s,
)

FIELDS = ("id", "point_id", "kind", "ref", "fp", "resource", "source", "device_ts")


def load_records(path: Path) -> list[dict]:
    if path.suffix == ".db":
        db = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        db.row_factory = sqlite3.Row
        rows = db.execute("SELECT " + ", ".join(FIELDS) + " FROM records ORDER BY server_seq").fetchall()
        db.close()
        return [dict(r) for r in rows]
    text = path.read_text(encoding="utf-8")
    if path.suffix == ".jsonl":
        return [json.loads(line) for line in text.splitlines() if line.strip()]
    data = json.loads(text)
    return data["records"] if isinstance(data, dict) else data


def contract(r: dict) -> dict:
    """Rekord w kolejności pól jak w KONTRAKTY §3 i AidModels.kt (ref: null zawsze obecne)."""
    return {k: r.get(k) for k in FIELDS}


def sync_body(point_id: str, records: list[dict]) -> bytes:
    """Ciało POST /api/v1/sync tak, jak wysyła je telefon (JSON bez spacji)."""
    body = {"point_id": point_id, "cursor": 0, "records": [contract(r) for r in records]}
    return json.dumps(body, separators=(",", ":"), ensure_ascii=False).encode()


def pl(x: float, digits: int = 1) -> str:
    return f"{x:.{digits}f}".replace(".", ",")


def frames_word(n: int) -> str:
    if n == 1:
        return "ramka"
    return "ramki" if n % 10 in (2, 3, 4) and n % 100 not in (12, 13, 14) else "ramek"


def airtime(frames_bytes: list[int]) -> float:
    return sum(lora_airtime_s(n + MESHTASTIC_OVERHEAD) for n in frames_bytes)


def json_lora_frames(n_bytes: int) -> list[int]:
    full, rest = divmod(n_bytes, MESHTASTIC_PAYLOAD)
    return [MESHTASTIC_PAYLOAD] * full + ([rest] if rest else [])


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("sources", nargs="+", type=Path)
    ap.add_argument("--text", action="store_true")
    ap.add_argument("--created")
    args = ap.parse_args()

    codec = Codec()
    names = {p["id"]: f'{p["name"]} ({p["org"]})' for p in codec.action["points"]}
    by_point: dict[str, list[dict]] = defaultdict(list)
    seen = set()
    for src in args.sources:
        for r in load_records(src):
            if r["id"] not in seen:  # ten sam rekord z kilku plików liczymy raz
                seen.add(r["id"])
                by_point[r["point_id"]].append(contract(r))
    if not by_point:
        print("Brak rekordów w podanych plikach.", file=sys.stderr)
        return 1

    if args.text:
        for point_id, records in sorted(by_point.items()):
            for frame in codec.frames(point_id, records, max_chars=SMS_GSM7_SINGLE, created=args.created):
                print(codec.to_text(frame))
        return 0

    total_json = total_raz = total_records = 0
    for point_id, records in sorted(by_point.items()):
        json_b = len(sync_body(point_id, records))
        packet = codec.encode(point_id, records, created=args.created)
        decoded = codec.decode(packet).records
        ok = decoded == records
        text = codec.to_text(packet)
        sms = codec.frames(point_id, records, max_chars=SMS_GSM7_SINGLE, created=args.created)
        lora = codec.frames(point_id, records, max_bytes=MESHTASTIC_PAYLOAD, created=args.created)
        n = len(records)
        total_json += json_b
        total_raz += len(packet)
        total_records += n

        print(f"\n━━ Punkt {point_id} · {names.get(point_id, '?')} · rekordów: {n}")
        print(f"  JSON (body POST /api/v1/sync)   {json_b:6d} B")
        print(f"  RAZ1 binarnie                   {len(packet):6d} B   {pl(json_b / len(packet))}× mniej")
        print(f"  RAZ1 tekst                      {len(text):6d} znaków")
        print(f"  SMS (GSM-7, 160 znaków)         {len(sms):6d} SMS   "
              f"(paczka w jednym kawałku = {pl(len(text) / SMS_GSM7_SINGLE * 100, 0)}% SMS-a)")
        jf = json_lora_frames(json_b)
        print(f"  LoRa (Meshtastic, ≤{MESHTASTIC_PAYLOAD} B)       {len(lora):6d} {frames_word(len(lora)):6s} "
              f"≈ {pl(airtime([len(f) for f in lora]), 2)} s w eterze (LongFast)")
        chat = codec.frames(point_id, records, max_chars=MESHTASTIC_TEXT, created=args.created)
        print(f"  LoRa czat (tekst, ≤{MESHTASTIC_TEXT} znaków)   {len(chat):6d} wiad.  "
              f"≈ {pl(airtime([len(codec.to_text(f)) for f in chat]), 2)} s w eterze (z aplikacji przez „Udostępnij”)")
        print(f"    ta sama synchronizacja w JSON {len(jf):6d} {frames_word(len(jf)):6s} "
              f"≈ {pl(airtime(jf), 2)} s")
        print(f"  {'✓' if ok else '✗'} odwracalne: decode(encode(rekordy)) == rekordy")
        print(f"  {text if len(text) <= 120 else text[:117] + '...'}")
        if not ok:
            return 2

    # Skala: z ŚREDNIEGO rozmiaru rekordu powyżej (rekordy nie są dorabiane).
    overhead_json = len(sync_body("P-A", []))
    per_json = (total_json - overhead_json * len(by_point)) / total_records
    per_raz = (total_raz - (HEADER.size + MAC_LEN) * len(by_point)) / total_records
    fixed = HEADER.size + MAC_LEN
    per_sms = int(((SMS_GSM7_SINGLE - len(PREFIX)) * 3 // 4 - fixed) // math.ceil(per_raz))
    per_frame = int((MESHTASTIC_PAYLOAD - fixed) // math.ceil(per_raz))
    per_chat = int(((MESHTASTIC_TEXT - len(PREFIX)) * 3 // 4 - fixed) // math.ceil(per_raz))
    print(f"\n━━ Skala (z rozmiaru rekordów powyżej: JSON ≈ {pl(per_json)} B, RAZ1 ≈ {pl(per_raz)} B na rekord)")
    print(f"  {'wydań':>6} │ {'JSON':>8} │ {'RAZ1':>7} │ {'SMS':>4} │ {'ramki LoRa':>10} │ {'czas w eterze':>13}")
    for k in (1, 10, 100):
        frames = math.ceil(k / per_frame)
        full, last = divmod(k, per_frame)
        sizes = [fixed + per_frame * math.ceil(per_raz)] * full + ([fixed + last * math.ceil(per_raz)] if last else [])
        print(f"  {k:>6} │ {overhead_json + per_json * k + (k - 1):>6.0f} B │ {fixed + per_raz * k:>5.0f} B │ "
              f"{math.ceil(k / per_sms):>4} │ {frames:>10} │ {pl(airtime(sizes), 1):>11} s")
    print(f"  (1 SMS ≈ {per_sms} wydania, 1 wiadomość w czacie LoRa ≈ {per_chat}, 1 ramka LoRa binarnie ≈ {per_frame}; "
          f"nagłówki HTTP nie są wliczone, zmierz je: curl -w '%{{size_request}}')")
    return 0


if __name__ == "__main__":
    sys.exit(main())
