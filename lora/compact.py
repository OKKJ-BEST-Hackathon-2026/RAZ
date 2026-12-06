"""RAZ1: kompaktowy format paczki rekordów dla SMS i LoRa (rozszerzenie, nie część KONTRAKTÓW).

Te same rekordy co w docs/KONTRAKTY.md §3, bez strat i w obie strony:
decode(encode(rekordy)) == rekordy. Tylko biblioteka standardowa.

Paczka binarna:
  nagłówek  wersja(1) | tag akcji(2, HMAC("raz-tag-v1", action_id)) | nr punktu(1) | czas utworzenia(4, s od 1970) | flagi(1)
  rekord    rodzaj<<6 | źródło<<4 | nr zasobu (1) | id(16) | fp(16) | wiek(varint, s) | [ref(16) tylko VOID]
  MAC       HMAC-SHA256(K_pkt, nagłówek + rekordy)[0:4],  K_pkt = HMAC(klucz akcji, "raz-pkt-v1")

Wszystkie rekordy paczki pochodzą z jednego punktu, więc punkt jest raz, w nagłówku.
Numery punktów i zasobów to pozycje z shared/action.json, który mają obie strony.
Wiek rekordu = czas utworzenia paczki − device_ts (zigzag, więc zegar „z przyszłości” też przejdzie).
Postać tekstowa (SMS, czat LoRa): "RAZ1." + base64url bez "=". Znaki base64url są w alfabecie GSM-7,
więc tekst nie wymusza kodowania UCS-2 (70 znaków na SMS).
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import math
import struct
import sys
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "shared"))
from fp import b64u  # noqa: E402  (shared/fp.py: wspólna referencja odcisku)

VERSION = 1
PREFIX = "RAZ1."
KINDS = ("ISSUE", "RESERVE", "VOID")
SOURCES = ("EUDI", "EID_NFC", "MANUAL")
FLAG_COMPLETE = 0x01  # paczka zawiera wszystkie własne rekordy nadawcy (można podbić świeżość)
MAC_LEN = 4
HEADER = struct.Struct(">B2sBIB")  # 9 B
TS_FORMAT = "%Y-%m-%dT%H:%M:%SZ"   # tak zapisuje telefon (AidPlatform.android.kt: nowIso)

# Limity nośników
SMS_GSM7_SINGLE = 160      # znaków w jednym SMS-ie GSM-7
SMS_GSM7_PART = 153        # znaków w części SMS-a łączonego
SMS_BINARY = 140           # bajtów w SMS-ie binarnym
MESHTASTIC_PAYLOAD = 233   # bajtów danych w jednym pakiecie Meshtastic (Data.payload), wysyłka binarna
MESHTASTIC_TEXT = 200      # znaków wiadomości w czacie Meshtastic (wysyłka z naszej aplikacji przez „Udostępnij”)
MESHTASTIC_OVERHEAD = 21   # nagłówek radiowy 16 B + opakowanie protobuf ok. 5 B (szacunek)
LORA_MAX_PHY = 255         # maksymalna ramka LoRa


def load_action(path: str | Path | None = None) -> dict:
    with open(path or ROOT / "shared" / "action.json", encoding="utf-8") as f:
        return json.load(f)


@dataclass
class Packet:
    point_id: str
    created: str
    complete: bool
    records: list[dict] = field(default_factory=list)


# --- pomocnicze ---

def _ts_to_int(ts: str) -> int:
    try:
        return int(datetime.strptime(ts, TS_FORMAT).replace(tzinfo=timezone.utc).timestamp())
    except ValueError:
        raise ValueError(f"czas musi mieć postać RRRR-MM-DDTGG:MM:SSZ: {ts!r}") from None


def _int_to_ts(t: int) -> str:
    return datetime.fromtimestamp(t, timezone.utc).strftime(TS_FORMAT)


def _uuid_bytes(value: str) -> bytes:
    u = uuid.UUID(value)
    if str(u) != value:
        raise ValueError(f"id/ref musi być UUID małymi literami z myślnikami: {value!r}")
    return u.bytes


def _varint(n: int) -> bytes:
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def _read_varint(data: bytes, i: int) -> tuple[int, int]:
    n = shift = 0
    while True:
        if i >= len(data) or shift > 63:
            raise ValueError("uszkodzona paczka (varint)")
        b = data[i]
        i += 1
        n |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            return n, i


def _zigzag(n: int) -> int:
    return (n << 1) ^ (n >> 63)


def _unzigzag(n: int) -> int:
    return (n >> 1) ^ -(n & 1)


def b64u_encode(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


# --- kodek ---

class Codec:
    def __init__(self, action: dict | None = None):
        self.action = action or load_action()
        self.points = [p["id"] for p in self.action["points"]]
        self.resources = [r["code"] for r in self.action["resources"]]
        if len(self.points) > 255 or len(self.resources) > 16:
            raise ValueError("format v1: najwyżej 255 punktów i 16 zasobów")
        # HMAC zamiast SHA-256: aplikacja ma tylko hmacSha256 (AidPlatform.kt).
        self.tag = hmac.new(b"raz-tag-v1", self.action["action_id"].encode(), hashlib.sha256).digest()[:2]
        self.mac_key = hmac.new(b64u(self.action["hmac_key_b64u"]), b"raz-pkt-v1", hashlib.sha256).digest()

    def _mac(self, body: bytes) -> bytes:
        return hmac.new(self.mac_key, body, hashlib.sha256).digest()[:MAC_LEN]

    def _record(self, r: dict, point_id: str, created: int) -> bytes:
        if r["point_id"] != point_id:
            raise ValueError("wszystkie rekordy paczki muszą pochodzić z jednego punktu")
        kind = KINDS.index(r["kind"])
        head = (kind << 6) | (SOURCES.index(r["source"]) << 4) | self.resources.index(r["resource"])
        fp = b64u(r["fp"])
        if len(fp) != 16 or b64u_encode(fp) != r["fp"]:
            raise ValueError(f"fp musi mieć 22 znaki base64url (16 B): {r['fp']!r}")
        out = bytes([head]) + _uuid_bytes(r["id"]) + fp + _varint(_zigzag(created - _ts_to_int(r["device_ts"])))
        if r["kind"] == "VOID":
            if not r.get("ref"):
                raise ValueError("VOID wymaga ref")
            out += _uuid_bytes(r["ref"])
        elif r.get("ref") is not None:
            raise ValueError("ref dozwolone tylko dla VOID")
        return out

    def _header(self, point_id: str, created: int, complete: bool) -> bytes:
        return HEADER.pack(VERSION, self.tag, self.points.index(point_id), created,
                           FLAG_COMPLETE if complete else 0)

    @staticmethod
    def _created(records: list[dict], created: str | None) -> int:
        if created:
            return _ts_to_int(created)
        if records:  # paczka tworzona zaraz po ostatnim rekordzie
            return max(_ts_to_int(r["device_ts"]) for r in records)
        return int(datetime.now(timezone.utc).timestamp())

    def encode(self, point_id: str, records: list[dict], created: str | None = None,
               complete: bool = False) -> bytes:
        t = self._created(records, created)
        body = self._header(point_id, t, complete) + b"".join(self._record(r, point_id, t) for r in records)
        return body + self._mac(body)

    def decode(self, data: bytes) -> Packet:
        if len(data) < HEADER.size + MAC_LEN:
            raise ValueError("paczka za krótka")
        body, mac = data[:-MAC_LEN], data[-MAC_LEN:]
        version, tag, point, created, flags = HEADER.unpack_from(body)
        if version != VERSION:
            raise ValueError(f"nieznana wersja paczki: {version}")
        if tag != self.tag:
            raise ValueError("paczka z innej akcji")
        if not hmac.compare_digest(mac, self._mac(body)):
            raise ValueError("zły MAC: paczka uszkodzona albo podrobiona")
        if point >= len(self.points):
            raise ValueError("nieznany punkt")
        point_id = self.points[point]
        records, i = [], HEADER.size
        while i < len(body):
            head = body[i]
            kind, source, res = head >> 6, (head >> 4) & 3, head & 15
            if kind >= len(KINDS) or source >= len(SOURCES) or res >= len(self.resources):
                raise ValueError("uszkodzony rekord")
            if i + 33 > len(body):
                raise ValueError("urwany rekord")
            rid = str(uuid.UUID(bytes=body[i + 1:i + 17]))
            fp = b64u_encode(body[i + 17:i + 33])
            age, i = _read_varint(body, i + 33)
            ref = None
            if KINDS[kind] == "VOID":
                if i + 16 > len(body):
                    raise ValueError("urwany rekord VOID")
                ref = str(uuid.UUID(bytes=body[i:i + 16]))
                i += 16
            records.append({
                "id": rid, "point_id": point_id, "kind": KINDS[kind], "ref": ref, "fp": fp,
                "resource": self.resources[res], "source": SOURCES[source],
                "device_ts": _int_to_ts(created - _unzigzag(age)),
            })
        return Packet(point_id, _int_to_ts(created), bool(flags & FLAG_COMPLETE), records)

    # --- tekst ---

    @staticmethod
    def to_text(data: bytes) -> str:
        return PREFIX + b64u_encode(data)

    def from_text(self, text: str) -> Packet:
        text = text.strip()
        if not text.startswith(PREFIX):
            raise ValueError(f"tekst paczki zaczyna się od {PREFIX}")
        return self.decode(b64u(text[len(PREFIX):]))

    # --- dzielenie na ramki ---

    def frames(self, point_id: str, records: list[dict], max_bytes: int | None = None,
               max_chars: int | None = None, created: str | None = None) -> list[bytes]:
        """Dzieli rekordy na paczki mieszczące się w ramce (bajty) albo w wiadomości tekstowej (znaki).
        Rekordy VOID idą pierwsze (KONTRAKTY §5), potem zasoby drogie, potem reszta."""
        if (max_bytes is None) == (max_chars is None):
            raise ValueError("podaj max_bytes albo max_chars")
        t = self._created(records, created)
        expensive = {r["code"] for r in self.action["resources"] if r.get("expensive")}
        ordered = sorted(records, key=lambda r: (r["kind"] != "VOID", r["resource"] not in expensive))

        def fits(n_bytes: int) -> bool:
            if max_bytes is not None:
                return n_bytes <= max_bytes
            return len(PREFIX) + math.ceil(n_bytes * 4 / 3) <= max_chars

        fixed = HEADER.size + MAC_LEN
        out, current, size = [], [], fixed
        for r in ordered:
            n = len(self._record(r, point_id, t))
            if not fits(fixed + n):
                raise ValueError("pojedynczy rekord nie mieści się w ramce")
            if not fits(size + n):
                out.append(self.encode(point_id, current, _int_to_ts(t)))
                current, size = [], fixed
            current.append(r)
            size += n
        if current:
            out.append(self.encode(point_id, current, _int_to_ts(t)))
        return out


# --- rachunki dla nośników ---

def sms_count(chars: int) -> int:
    """Liczba SMS-ów GSM-7 dla tekstu o długości [chars]."""
    if chars <= SMS_GSM7_SINGLE:
        return 1 if chars else 0
    return math.ceil(chars / SMS_GSM7_PART)


def lora_airtime_s(phy_bytes: int, sf: int = 11, bw_hz: float = 250e3, cr: int = 1,
                   preamble: int = 16, explicit_header: bool = True, crc: bool = True) -> float:
    """Czas w eterze jednej ramki LoRa (wzór z noty Semtech AN1200.13).
    Domyślnie preset Meshtastic LongFast: SF11, 250 kHz, CR 4/5, preambuła 16."""
    t_sym = (2 ** sf) / bw_hz
    de = 1 if t_sym > 0.016 else 0
    h = 0 if explicit_header else 1
    n = 8 + max(math.ceil((8 * phy_bytes - 4 * sf + 28 + 16 * crc - 20 * h) / (4 * (sf - 2 * de))) * (cr + 4), 0)
    return (preamble + 4.25) * t_sym + n * t_sym
