# KONTRAKTY — realizacja, synchronizacja, stack (stan: 5.12, 22:55)

Uzupełnia START.md. Jedna wersja: zmiany tylko za zgodą A, B i C.

## 1. Stack
| Część | Technologia | Uwagi |
| --- | --- | --- |
| Aplikacja punktu (telefon 2) | Fork `eudi-app-multiplatform-verifier-ui` (Kotlin, Compose), biblioteka `eudi-lib-android-verifier-core` (ISO 18013-5, QR + BLE) | Nasz kod w pakiecie `aid` |
| Sieć i dane w aplikacji | Ktor (HTTP), kotlinx.serialization (JSON), okio (plik) | Już są w projekcie |
| E-dowód (NFC) | JMRTD + scuba-sc-android (PACE z CAN, odczyt DG1/MRZ) | Jedyna nowa zależność, dopiero po działającym portfelu |
| Serwer (laptop B) | Python 3.10+, FastAPI, uvicorn, `sqlite3` ze standardowej biblioteki | Jeden plik `server/app.py` |
| Panel (laptop B, przeglądarka) | Jeden `index.html` + czysty JavaScript, odpytuje serwer co 3 s | Bez frameworków i builda |
| Sieć w demo | Hotspot z telefonu 1; telefon 2 i laptop B w tej sieci | Wi-Fi sali pomijamy |

## 2. Aplikacja z punktu widzenia wolontariusza
1. **Start:** u góry „Punkt: A — OPS ▾” (przełącznik profilu A/B) i pasek stanu „Offline · dane z punktu B: nigdy / 2 h temu”. Trzy duże przyciski: **Skanuj portfel**, **Przyłóż e-dowód**, **Wpis ręczny**. Na dole: **Synchronizuj**, **Zapisane rekordy**.
2. **Skanuj portfel:** istniejące ekrany UE (skan QR z telefonu mieszkańca, połączenie BLE).
3. **Przyłóż e-dowód:** pole CAN (6 cyfr z przodu dowodu), potem „przyłóż dowód do telefonu”.
4. **Wpis ręczny:** nazwisko, imię, data urodzenia. Wynik oznaczony „wymaga weryfikacji”.
5. **Wynik:** na górze źródło („Portfel UE ✓ podpis zweryfikowany” / „e-dowód ✓” / „wpis ręczny ⚠”) i imię z inicjałem nazwiska tylko do potwierdzenia twarzą w twarz (nie zapisujemy). Pod spodem kafel na każdy zasób:
   - ZIELONY „Można wydać” → [Wydaj]
   - CZERWONY „Wydano w punkcie A (OPS) o 14:32”
   - ŻÓŁTY „Dane z punktu B sprzed 7 h” → [Rezerwuj]
6. **Zapisane rekordy:** lista: odcisk, zasób, czas, punkt. Tabela świeżości: punkt, ostatnia synchronizacja.

## 3. Dane
Konfiguracja akcji (`shared/action.json`, wbudowana w aplikację i wczytywana przez serwer; poniżej skrót):
```json
{"action_id":"powodz-demo","hmac_key_b64u":"<32B>","token":"demo-token",
 "points":[{"id":"P-A","name":"OPS Lądek","org":"OPS"},{"id":"P-B","name":"Caritas Stronie","org":"CARITAS"}],
 "resources":[
  {"code":"OSUSZACZ","name":"Osuszacz","limit":1,"expensive":false},
  {"code":"AGREGAT","name":"Agregat","limit":1,"expensive":true,"max_age_h":6}]}
```
Rekord (jedyne, co zapisuje punkt):
```json
{"id":"<uuid>","point_id":"P-A","kind":"ISSUE","ref":null,"fp":"<22 znaki>",
 "resource":"OSUSZACZ","source":"EUDI|EID_NFC|MANUAL","device_ts":"2026-12-06T09:14:03Z"}
```
`kind`: `ISSUE` (wydanie), `RESERVE` (rezerwacja), `VOID` (anulowanie rekordu `ref`). Rekordy są niezmienne. Każdy profil punktu ma osobny plik `records-P-A.jsonl` / `records-P-B.jsonl` i osobny stan synchronizacji.

## 4. Odcisk
```
N(x)  = Ł→L, ł→l, NFKD, usuń znaki diakrytyczne, WIELKIE LITERY, wszystko poza A–Z i 0–9 → jedna spacja, przytnij
fp    = base64url(HMAC-SHA256(klucz, "v1|" + N(nazwisko) + "|" + pierwszy_wyraz(N(imiona)) + "|" + RRRR-MM-DD)[0:16])
```
- Portfel: `family_name`, `given_name`, `birth_date`.
- E-dowód (MRZ z DG1): `NAZWISKO<<IMIE<DRUGIE` → nazwisko, imiona (`<` = spacja). Data RRMMDD → RRRR: rok > bieżący dwucyfrowy → 19RR, inaczej 20RR.
- Wektory testowe: `shared/fp_vectors.json`. Kotlin i Python muszą dawać identyczne wyniki.

## 5. Synchronizacja (jeden endpoint, serwer jako hub)
`POST /api/v1/sync`, nagłówek `Authorization: Bearer demo-token`
```json
// żądanie
{"point_id":"P-B","cursor":12,"records":[ /* rekordy tego punktu jeszcze niepotwierdzone */ ]}
// odpowiedź
{"accepted":["<id>", "..."],
 "records":[ /* rekordy INNYCH punktów z server_seq > cursor */ ],
 "cursor":19,
 "last_sync":{"P-A":"2026-12-06T09:20:11Z","P-B":"2026-12-06T09:31:02Z"}}
```
- **Scalanie:** serwer `INSERT OR IGNORE` po `id` (powtórka żądania jest bezpieczna), nadaje `server_seq`. Telefon dopisuje otrzymane rekordy do pliku profilu i zapamiętuje `cursor` oraz `last_sync`.
- **Potwierdzenie:** rekordy z `accepted` telefon oznacza jako wysłane i nie wysyła ich ponownie.
- **Kolejność wysyłki:** `VOID`, potem zasoby drogie, potem reszta.

## 6. Decyzja w punkcie (offline, tylko z danych lokalnych)
```
aktywne = ISSUE + RESERVE dla (fp, zasób) minus te wskazane przez VOID
jeśli liczba(aktywne) >= limit                                        → CZERWONY (punkt, organizacja, godzina ostatniego)
jeśli zasób drogi i dla innego punktu (teraz − last_sync) > max_age_h
   albo innego punktu nigdy nie widzieliśmy                           → ŻÓŁTY (wolno tylko rezerwować)
inaczej                                                               → ZIELONY
```

## 7. Serwer dla panelu
- `GET /api/v1/state` → `{"issued":[{"resource","org","count"}],"last_sync":{...},"flags":[{"fp","resource","records":[{"point_id","org","kind","device_ts"}],"decision"}]}`
  Flaga = (fp, zasób) z liczbą aktywnych > limit.
- `POST /api/v1/decision` `{"fp","resource","status":"WYJASNIONE|KOLIZJA|NADUZYCIE"}`
- `GET /` → panel.

## 8. Wąskie gardła i co z nimi robimy
| Ryzyko | Skutek | Zabezpieczenie |
| --- | --- | --- |
| Cały Android na jednym laptopie i jednej osobie | Kolejka buildów, A jest wąskim gardłem | A robi tylko Androida; B i C nie czekają na A (serwer testują curl-em, panel na danych z testów) |
| Pierwszy sync Gradle (kilka GB) | Utrata godziny | Start teraz, przed kodowaniem |
| Wpięcie w kod UE (`TransferStatusViewModel`) | Najtrudniejszy punkt integracji | Pierwsze zadanie A po buildzie, zanim powstanie reszta |
| BLE na sali | Demo się wysypie | Telefony blisko siebie, nagrane wideo jako zapas |
| E-dowód: PACE z CAN w JMRTD niepotwierdzony dla PL | Brak ścieżki NFC | Test z gotową aplikacją do 23:15; wpis ręczny jako zapas |
| Jednorazowe kopie PID w portfelu | Portfel nie poda danych | Świeży PID rano (wymaga internetu) |
| Połączenie telefon → laptop (hotspot, zapora) | Brak synchronizacji | Test B do 23:15 |
| Zgodność odcisku portfel / e-dowód / wpis ręczny | Duplikat niewykryty | Wspólne wektory testowe; PID z danymi właściciela dowodu |
| Dwa profile na jednym telefonie | Pomieszane dane | Osobny plik i stan na profil; uczciwie mówimy o tym na scenie |
| Bezpieczeństwo uproszczone (stały token, klucz w aplikacji) | Pytanie jury | Mówimy wprost: we wdrożeniu QR konfiguracyjny + Keystore |
