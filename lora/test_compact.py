"""Testy formatu RAZ1. Uruchom z katalogu repo: python3 -m unittest lora/test_compact.py -v
Dane: rekordy z server/demo.sh i odciski z shared/fp_vectors.json (nic nie jest zmyślone)."""

import copy
import importlib.util
import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from compact import (  # noqa: E402
    MESHTASTIC_PAYLOAD, SMS_GSM7_SINGLE, Codec, lora_airtime_s, sms_count,
)

ROOT = HERE.parent
VECTORS = [v["fp"] for v in json.loads((ROOT / "shared" / "fp_vectors.json").read_text())["vectors"]]

# Rekordy z server/demo.sh
DEMO_A = {"id": "00000000-0000-4000-8000-000000000001", "point_id": "P-A", "kind": "ISSUE", "ref": None,
          "fp": "1n4qMAH1oJXtyq6ErZRRbQ", "resource": "OSUSZACZ", "source": "EUDI",
          "device_ts": "2026-12-06T09:14:03Z"}
DEMO_B = {"id": "00000000-0000-4000-8000-000000000002", "point_id": "P-B", "kind": "ISSUE", "ref": None,
          "fp": "1n4qMAH1oJXtyq6ErZRRbQ", "resource": "OSUSZACZ", "source": "MANUAL",
          "device_ts": "2026-12-06T09:15:00Z"}


def point_a_records() -> list[dict]:
    """Rekordy punktu A dla każdego odcisku z wektorów: wydania, rezerwacja agregatu i anulowanie."""
    out = []
    for i, fp in enumerate(VECTORS):
        out.append({**DEMO_A, "id": f"00000000-0000-4000-8000-{i + 1:012x}", "fp": fp,
                    "resource": "AGREGAT" if i % 3 == 0 else "OSUSZACZ",
                    "kind": "RESERVE" if i % 3 == 0 else "ISSUE",
                    "source": ("EUDI", "EID_NFC", "MANUAL")[i % 3],
                    "device_ts": f"2026-12-06T09:{14 + i:02d}:03Z"})
    out.append({**out[1], "id": "00000000-0000-4000-8000-0000000000ff", "kind": "VOID", "ref": out[1]["id"],
                "device_ts": "2026-12-06T10:00:00Z"})
    return out


class RoundTrip(unittest.TestCase):
    codec = Codec()

    def test_demo_record(self):
        packet = self.codec.encode("P-A", [DEMO_A])
        decoded = self.codec.decode(packet)
        self.assertEqual(decoded.records, [DEMO_A])
        self.assertEqual(decoded.point_id, "P-A")
        self.assertLessEqual(len(packet), 50)

    def test_record_size(self):
        one = len(self.codec.encode("P-A", [DEMO_A]))
        two = len(self.codec.encode("P-A", [DEMO_A, {**DEMO_A, "id": DEMO_B["id"]}]))
        self.assertLessEqual(two - one, 36)  # 1 + 16 id + 16 fp + wiek

    def test_all_kinds_and_vectors(self):
        recs = point_a_records()
        decoded = self.codec.decode(self.codec.encode("P-A", recs, complete=True))
        self.assertEqual(decoded.records, recs)
        self.assertTrue(decoded.complete)

    def test_text_is_gsm7_safe(self):
        text = self.codec.to_text(self.codec.encode("P-B", [DEMO_B]))
        gsm7 = set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.")
        self.assertTrue(set(text) <= gsm7)
        self.assertEqual(self.codec.from_text(text).records, [DEMO_B])

    def test_record_newer_than_packet(self):
        packet = self.codec.encode("P-A", [DEMO_A], created="2026-12-06T09:00:00Z")
        self.assertEqual(self.codec.decode(packet).records, [DEMO_A])


class Rejects(unittest.TestCase):
    codec = Codec()

    def test_tampered(self):
        packet = bytearray(self.codec.encode("P-A", [DEMO_A]))
        packet[20] ^= 1
        with self.assertRaisesRegex(ValueError, "MAC"):
            self.codec.decode(bytes(packet))

    def test_other_action(self):
        other = copy.deepcopy(self.codec.action)
        other["action_id"] = "inna-akcja"
        with self.assertRaisesRegex(ValueError, "innej akcji"):
            self.codec.decode(Codec(other).encode("P-A", [DEMO_A]))

    def test_mixed_points(self):
        with self.assertRaises(ValueError):
            self.codec.encode("P-A", [DEMO_A, DEMO_B])

    def test_fractional_seconds(self):
        with self.assertRaises(ValueError):
            self.codec.encode("P-A", [{**DEMO_A, "device_ts": "2026-12-06T09:14:03.5Z"}])

    def test_uppercase_uuid(self):
        with self.assertRaises(ValueError):
            self.codec.encode("P-A", [{**DEMO_A, "id": "00000000-0000-4000-8000-00000000000A"}])

    def test_ref_outside_void(self):
        with self.assertRaises(ValueError):
            self.codec.encode("P-A", [{**DEMO_A, "ref": DEMO_B["id"]}])


class Frames(unittest.TestCase):
    codec = Codec()

    def check(self, frames, recs):
        got = [r for f in frames for r in self.codec.decode(f).records]
        self.assertEqual(sorted(got, key=lambda r: r["id"]), sorted(recs, key=lambda r: r["id"]))

    def test_lora_frames(self):
        recs = point_a_records()
        frames = self.codec.frames("P-A", recs, max_bytes=MESHTASTIC_PAYLOAD)
        self.assertTrue(all(len(f) <= MESHTASTIC_PAYLOAD for f in frames))
        self.check(frames, recs)
        self.assertEqual(self.codec.decode(frames[0]).records[0]["kind"], "VOID")  # VOID pierwszy

    def test_sms_frames(self):
        recs = point_a_records()
        frames = self.codec.frames("P-A", recs, max_chars=SMS_GSM7_SINGLE)
        self.assertTrue(all(len(self.codec.to_text(f)) <= SMS_GSM7_SINGLE for f in frames))
        self.check(frames, recs)


class Carriers(unittest.TestCase):
    def test_sms_count(self):
        self.assertEqual([sms_count(n) for n in (0, 1, 160, 161, 306, 307)], [0, 1, 1, 2, 2, 3])

    def test_airtime_longfast(self):
        # SF11 / 250 kHz: symbol 8,192 ms; 255 B → 243 symbole + 20,25 preambuły
        self.assertAlmostEqual(lora_airtime_s(255), (243 + 20.25) * 0.008192, places=6)


@unittest.skipUnless(importlib.util.find_spec("fastapi"), "brak fastapi (pip install -r server/requirements.txt)")
class ServerAccepts(unittest.TestCase):
    """Rozpakowane rekordy przechodzą walidację serwera (server/app.py: validate_record)."""

    def test_validate(self):
        sys.path.insert(0, str(ROOT / "server"))
        import app  # noqa: PLC0415

        codec = Codec()
        for rec in codec.decode(codec.encode("P-A", point_a_records())).records:
            app.validate_record(app.Record(**rec), "P-A")


if __name__ == "__main__":
    unittest.main()
