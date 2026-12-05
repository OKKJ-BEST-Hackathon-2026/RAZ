# Kontekst dla agenta (czytaj w całości przed zmianami)

Projekt na hackathon BEST BHL „Cyfrowa Tarcza”. Termin: 6.12, 11:00 zamrożenie kodu.

**Źródła prawdy (w tej kolejności):** `docs/START.md` (co i kto), `docs/KONTRAKTY.md` (stack, ekrany, synchronizacja, odcisk, decyzja), `docs/PODZIAL_PRACY.md` (zadania A/B/C). Nie wymyślaj innych wariantów; jeśli kontrakt jest niejasny, zapytaj człowieka.

## Skrót
Wspólna ewidencja deficytowych zasobów dla kilku organizacji w gminie. Telefon punktu weryfikuje tożsamość offline (portfel EUDI przez QR+BLE, e-dowód przez NFC albo wpis ręczny), liczy odcisk HMAC i zapisuje tylko rekord z odciskiem. Serwer FastAPI scala rekordy punktów, panel pokazuje duplikaty.

## Struktura
```
docs/                  START, KONTRAKTY, PODZIAL_PRACY, DEMO (C), PITCH (C)
shared/action.json     konfiguracja akcji (punkty, zasoby, klucz demo)
shared/fp.py           referencja odcisku; `python3 shared/fp.py` sprawdza wektory
shared/fp_vectors.json wektory testowe odcisku (Kotlin musi je przejść)
android/               fork eudi-app-multiplatform-verifier-ui @09eecec (EUPL 1.2) — osoba A
  verifierApp/src/commonMain/kotlin/eu/europa/ec/euidi/verifier/aid/   nasz kod
  verifierApp/src/androidMain/kotlin/eu/europa/ec/euidi/verifier/aid/  NFC, HMAC, normalizacja
server/app.py          FastAPI + SQLite — osoba B
server/test_app.py     testy serwera — osoba B
server/static/         panel (index.html, czysty JS) — osoba C
```

## Zasady
- Pracuj tylko w katalogach swojej roli (patrz PODZIAL_PRACY). Zmiany w kodzie UE poza pakietem `aid` minimalne i oznaczone `// AID:`.
- Bez nowych zależności poza wymienionymi w KONTRAKTY §1 (Android: tylko JMRTD + scuba-sc-android do NFC; serwer: fastapi, uvicorn, pytest, httpx).
- Nigdy nie loguj ani nie zapisuj imion, nazwisk, dat urodzenia, CAN. Dane osobowe istnieją tylko w pamięci do policzenia odcisku i pokazania na ekranie wyniku.
- Najpierw działająca najprostsza ścieżka, potem dodatki. Nie refaktoryzuj kodu UE.
- Uczciwość w tekstach i UI: „pseudonim”, nie „anonimowe”.
