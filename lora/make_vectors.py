"""Generuje lora/raz1_vectors.json: wspólne wektory RAZ1 dla Pythona i Kotlina (AidPacketTest.kt).
Rekordy: z server/demo.sh i odciski z shared/fp_vectors.json. Po zmianie formatu: uruchomić i wkleić do testu Kotlina.
Użycie: python3 lora/make_vectors.py
"""

import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from compact import Codec  # noqa: E402
from test_compact import DEMO_A, DEMO_B, point_a_records  # noqa: E402

CASES = [
    ("demo-a", "P-A", [DEMO_A], None, False),
    ("demo-b", "P-B", [DEMO_B], None, False),
    ("wszystkie-rodzaje", "P-A", point_a_records(), None, True),
    ("rekord-nowszy-niz-paczka", "P-A", [DEMO_A], "2026-12-06T09:00:00Z", False),
]


def main() -> None:
    codec = Codec()
    out = []
    for name, point, records, created, complete in CASES:
        packet = codec.encode(point, records, created=created, complete=complete)
        out.append({"name": name, "point_id": point, "created": created, "complete": complete,
                    "records": records, "text": codec.to_text(packet)})
    path = HERE / "raz1_vectors.json"
    path.write_text(json.dumps(out, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"zapisano {path} ({len(out)} wektorów)")

    # Ten sam JSON jako stała w teście Kotlina (wygenerowany plik, nie edytować ręcznie).
    kt = KOTLIN_TEMPLATE.replace("@JSON@", json.dumps(out, ensure_ascii=False, indent=1))
    KOTLIN_OUT.write_text(kt, encoding="utf-8")
    print(f"zapisano {KOTLIN_OUT.relative_to(HERE.parent)}")


KOTLIN_OUT = (HERE.parent / "android/verifierApp/src/commonTest/kotlin/eu/europa/ec/euidi/verifier/aid"
              / "AidPacketVectors.kt")
KOTLIN_TEMPLATE = '''// WYGENEROWANE przez lora/make_vectors.py z lora/raz1_vectors.json. Nie edytować ręcznie.
package eu.europa.ec.euidi.verifier.aid

internal val RAZ1_VECTORS_JSON = """
@JSON@
"""
'''


if __name__ == "__main__":
    main()
