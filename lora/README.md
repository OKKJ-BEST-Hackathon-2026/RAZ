# lora/ — kompaktowy format RAZ1 (SMS, LoRa)

Rozszerzenie poza KONTRAKTAMI: te same rekordy (§3), zapisane w ~34 B zamiast ~192 B JSON, bez strat.
Tylko biblioteka standardowa. Format opisany na początku `compact.py`.

```bash
python3 -m unittest lora/test_compact.py -v          # testy (z fastapi także walidacja serwera)
python3 lora/make_vectors.py                         # wektory wspólne z Kotlinem (AidPacketTest.kt)
```

Pomiar na prawdziwej synchronizacji (serwer z osobną bazą; `demo.sh` z URL resetuje tylko tę bazę):
```bash
cd server && RAZ_DB_PATH=/tmp/raz-pomiar.db RAZ_ALLOW_RESET=1 python3 -m uvicorn app:app --port 8765
RAZ_DEMO_RESET=1 sh server/demo.sh http://127.0.0.1:8765      # w drugim terminalu, z katalogu repo
python3 lora/measure.py /tmp/raz-pomiar.db                       # JSON vs RAZ1, SMS, LoRa, czas w eterze
python3 lora/measure.py --text /tmp/raz-pomiar.db                # same paczki tekstowe
```
Na scenie: `python3 lora/measure.py server/raz.db` (baza serwera z demo z telefonem).

Aplikacja: przycisk „Bez internetu: SMS / LoRa” na ekranie startowym; szczegóły i lista plików w `WPIECIE.md`.

Rekordy z telefonu (build dev debug):
```bash
adb exec-out run-as eu.europa.ec.euidi.verifier.dev cat files/aid/records-P-A.jsonl > records-P-A.jsonl
python3 lora/measure.py records-P-A.jsonl
```

Pomiar z `demo.sh` (1 wydanie na punkt):

| | Bajty |
|---|---|
| HTTP: nagłówki + body żądania (curl --trace) | 176 + 233 = 409 B |
| HTTP: odpowiedź (nagłówki + body) | 126 + 342 = 468 B |
| JSON samego żądania | 233 B |
| RAZ1 (paczka z 1 rekordem) | 47 B |
| RAZ1 na każdy kolejny rekord | 34 B |

1 SMS ≈ 3 wydania, 1 wiadomość w czacie Meshtastic (tekst, z aplikacji) ≈ 3 wydania,
1 ramka LoRa binarnie ≈ 6 wydań, 100 wydań ≈ 17 ramek binarnych ≈ 34 s w eterze (LongFast).
Czas w eterze to wzór Semtech; narzut Meshtastic (21 B) jest szacunkiem.

Ograniczenia: `id` (UUID) zajmuje 16 z 34 B; bez niego ten sam rekord przysłany później przez HTTP
dałby fałszywy duplikat. Czas z dokładnością do sekundy (tak zapisuje telefon). MAC 4 B wykrywa
uszkodzenie i podróbkę bez znajomości klucza akcji; we wdrożeniu klucze per punkt.
