# Podział pracy (stan: 5.12, 23:00)

Czytaj razem z `docs/START.md` (co i kto) i `docs/KONTRAKTY.md` (jak). Godziny warszawskie.

## Zasady
- **Każdy pracuje tylko w swoich katalogach.** A: `android/`. B: `server/app.py`, `server/test_app.py`. C: `server/static/`, `docs/DEMO.md`, `docs/PITCH.md`.
- `shared/` i `docs/KONTRAKTY.md` zmieniamy tylko po uzgodnieniu we trójkę.
- Gałęzie: `a-android`, `b-server`, `c-panel`. Merge do `main` na punktach kontrolnych (1:30, 3:00, 6:00, 10:30). Przed merge: `git pull origin main`.
- Start agenta: terminal w katalogu repo → `claude` → pierwsze polecenie: *„Przeczytaj CLAUDE.md i docs/PODZIAL_PRACY.md, sekcja <A/B/C>. Zacznij od zadania <A1/B1/C1>.”*
- Problem blokujący dłużej niż 30 min → mówimy na głos, nie kombinujemy w ciszy.

## Punkty kontrolne
| Godzina | Co musi działać |
| --- | --- |
| 23:30 | A: build z `android/` na telefonie 2 działa z portfelem offline. B: telefon 2 otwiera stronę z laptopa B. C: e-dowód odczytany gotową aplikacją. |
| 1:30 | Telefon 2: portfel → ZIELONY → „Wydaj” → zapisany rekord; wpis ręczny tej samej osoby → CZERWONY. Serwer przechodzi testy. Panel działa na danych testowych. |
| 3:00 | **Pełne demo:** profil A (portfel) + profil B (wpis ręczny) → synchronizacja → B pokazuje CZERWONY, panel pokazuje flagę. |
| 6:00 | E-dowód przez NFC zamiast wpisu ręcznego (jeśli nie działa, zostaje wpis ręczny). ŻÓŁTY dla agregatu. |
| 9:00 | Wideo 60 s nagrane, świeży PID w portfelu. |
| 11:00 | Zamrożenie kodu. 11:45 prezentacja. |

## A — Android (laptop z Android Studio)
| # | Zadanie | Gotowe, gdy |
| --- | --- | --- |
| A0 | Otworzyć `android/` w Android Studio (Gradle JDK 17), `./gradlew :androidVerifierApp:assembleDevDebug`, uruchomić na telefonie 2 kablem, test z portfelem offline | Telefon 2 pokazuje dane z portfela w trybie samolotowym |
| A1 | `aid/AidPlatform.kt` (expect) + `androidMain/aid/AidPlatform.android.kt`: HMAC-SHA256, normalizacja N(x), UUID, czas. `commonTest/aid/FingerprintTest.kt` z wektorami z `shared/fp_vectors.json` (wkleić do testu) | Wszystkie 10 wektorów przechodzi |
| A2 | `aid/AidModels.kt` + skopiować `shared/action.json` do `verifierApp/src/commonMain/composeResources/files/aid/action.json` | Konfiguracja wczytana w aplikacji |
| A3 | `aid/AidStore.kt`: plik `records-<punkt>.jsonl` na profil (okio, ścieżka jak w `PlatformModule`), wybrany profil, `cursor`, `last_sync` | Rekord przetrwa restart aplikacji |
| A4 | `aid/AidEngine.kt`: odcisk, decyzja wg KONTRAKTY §6, zapis ISSUE. `commonTest/aid/AidEngineTest.kt` | Testy ZIELONY/CZERWONY przechodzą |
| A5 | Wpięcie (oznaczyć `// AID:`): `ConfigProvider` PID tylko `family_name`, `given_name`, `birth_date`; `TransferStatusViewModel.showDocumentResults()` → osoba do `aid/PersonHolder` (obiekt w Koin) → nawigacja do wyniku, tylko gdy `isTrusted` | Po skanie portfela otwiera się nasz ekran |
| A6 | `aid/ui/`: `AidHomeScreen` (profil A/B, 3 przyciski, Synchronizuj, Rekordy), `AidResultScreen` (kafle), `ManualEntryScreen`, `RecordsScreen`; trasy w `NavItem`/`NavHost`; start aplikacji na `AidHomeScreen` | **Punkt 1:30** |
| A7 | `aid/AidSync.kt`: `POST /api/v1/sync` przez Ktor, adres serwera wpisywany na ekranie startowym | **Punkt 3:00** z serwerem B |
| A8 | `aid/ui/EidScreen.kt` + `androidMain/aid/EidNfcReader.kt`: JMRTD + scuba-sc-android, PACE z CAN, DG1 → MRZ → `mrz_names`/`mrz_date` jak w `shared/fp.py` | **Punkt 6:00**; jeśli do 6:00 nie działa, porzucamy |
| A9 | (dodatki) ŻÓŁTY + Rezerwuj, przycisk Anuluj (VOID) | — |

## B — Serwer (laptop z Pythonem)
| # | Zadanie | Gotowe, gdy |
| --- | --- | --- |
| B0 | `pip install -r server/requirements.txt`; laptop na hotspocie telefonu 1; `python3 -m http.server 8000`; telefon 2 otwiera `http://<IP>:8000` (zapora!) | Strona otwiera się na telefonie |
| B1 | `server/app.py`: wczytanie `shared/action.json`, SQLite `records(id PK, point_id, kind, ref, fp, resource, source, device_ts, server_seq)`, `sync_state(point_id, last_sync)`, `decisions(fp, resource, status)` | Serwer startuje: `uvicorn app:app --host 0.0.0.0 --port 8000` (z katalogu `server/`) |
| B2 | `POST /api/v1/sync` wg KONTRAKTY §5 (token, `INSERT OR IGNORE`, kursor, rekordy innych punktów, `last_sync`) | — |
| B3 | `GET /api/v1/state`, `POST /api/v1/decision`, flagi wg §7; `GET /` serwuje `static/index.html` | — |
| B4 | `server/test_app.py` (pytest + TestClient): powtórka żądania nic nie dubluje, kursor nie zwraca własnych rekordów, ta sama osoba w P-A i P-B → flaga, VOID zdejmuje flagę | **Punkt 1:30** |
| B5 | `server/demo.sh`: curl-e udające punkty A i B (C i A mogą testować bez telefonu) + `POST /api/v1/reset` do powtarzania demo | — |
| B6 | Po 3:00: pomoc C (slajdy z liczbami, odpowiedzi dla jury), próby demo | — |

## C — Panel, demo, pitch (dowolny laptop + telefony)
| # | Zadanie | Gotowe, gdy |
| --- | --- | --- |
| C0 | Telefon 1: portfel, PIN, PID z FormEU **z danymi właściciela e-dowodu**. Test offline z pobranym weryfikatorem. Gotowa aplikacja do e-dowodu (np. ReadID Me) + CAN → czy czyta | Zrzuty ekranu, wynik w wątku |
| C1 | `server/static/index.html` (+ `mock_state.json` do pracy bez serwera): wydania zasób × organizacja, tabela świeżości punktów, lista flag z przyciskami WYJAŚNIONE / KOLIZJA / NADUŻYCIE; odświeżanie co 3 s; duże litery pod rzutnik | **Punkt 1:30** na danych testowych |
| C2 | `docs/DEMO.md`: scenariusz minuta po minucie (kto trzyma który telefon, co mówi) | — |
| C3 | `docs/PITCH.md` + slajdy: problem, rozwiązanie, demo, korzyści budżetowe, ograniczenia, odpowiedzi dla jury (materiał w dokumencie z analizą) | 9:30 szkic, 11:00 final |
| C4 | Wideo 60 s całej ścieżki (zapas na wypadek awarii BLE) | **Punkt 9:00** |
