# HTTPS + kody punktów — plan do 9:00 (6.12)

Stan wyjściowy (main `ba54794`, 4:07): `POST /api/v1/sync` chroni jeden wspólny `token: "demo-token"` z `shared/action.json`, który siedzi też w APK. Panel, `/api/v1/decision` i **`/api/v1/ops/reveal` (odkrywanie tożsamości) są otwarte dla każdego**, kto zna IP VPS. Ruch idzie po `http://`, a aplikacja ma `usesCleartextTraffic="true"`.

Cel: (1) HTTPS na VPS, (2) każdy punkt ma własny kod, który pasuje tylko do niego, (3) panel OPS za hasłem.

---

## 1. Kod czy certyfikat? (prosto)

| | **Kod punktu** (robimy dziś) | **Certyfikat punktu** (wdrożenie) |
|---|---|---|
| Co to jest | Sekret jak PIN: `LDK4-7QMX-9PRA` | Para kluczy. Klucz prywatny powstaje w sprzętowym Keystore telefonu i nigdy go nie opuszcza. Certyfikat to podpisane przez gminę/OPS zaświadczenie: „ten klucz publiczny należy do punktu OPS Lądek” |
| Jak serwer sprawdza | Porównuje skrót kodu z zapisanym skrótem dla tego `point_id` | Telefon podpisuje połączenie (mTLS), serwer sprawdza podpis i to, kto wystawił certyfikat |
| Da się skopiować? | Tak: kto zna kod, ten „jest” punktem | Nie: klucz nie wychodzi z telefonu |
| Unieważnienie | Zmiana kodu (wszystkie telefony punktu) | Unieważnienie jednego telefonu |
| Koszt | ~1 h serwer + ~2 h Android | Własne CA, wydawanie certyfikatów, mTLS w Caddy i OkHttp: kilka godzin, duże ryzyko |

**Na hackathon: kod.** W pitchu: „Kod służy do sparowania telefonu z punktem. We wdrożeniu kod jest jednorazowy, telefon generuje klucz w Keystore i dostaje certyfikat punktu (mTLS)”.

Uwaga, to są **dwa różne certyfikaty**, nie mylić na pytaniach jury:
- **punkt → nasz serwer**: o tym jest ten plan (kod dziś, certyfikat punktu w przyszłości);
- **punkt → portfel mieszkańca**: certyfikat dostępu strony ufającej z rejestru UE (rozporządzenie wykonawcze 2025/848, rejestry od 24.12.2026). Dzięki niemu portfel pokazuje „OPS gminy X” zamiast „relying party could not be verified”. Tego dziś nie zrobimy, wydaje go krajowy rejestr.

---

## 2. Kontrakt A ↔ B (USTALONY — ten wariant obowiązuje, gdy §3/§4 mówią inaczej)

Dopasowany do `main` @ `d25ed6f` (po OPS i stronie „Nowa akcja”). Zasada: **nic nowego w formacie żądań i odpowiedzi**, zmienia się tylko to, co niesie nagłówek `Authorization` i skąd serwer bierze wzorzec.

**Kod punktu**
- 12 znaków z alfabetu `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`, pokazywany jako `XXXX-XXXX-XXXX`.
- Normalizacja po obu stronach: usuń białe znaki i `-`, wielkie litery. Telefon zapisuje i wysyła kod już znormalizowany (12 znaków); serwer i tak normalizuje.
- Serwer trzyma tylko skrót: `sha256_hex(action_id + "|" + point_id + "|" + kod)` w `server/point_codes.json` (`{"P-A": "<hex>", ...}`, poza gitem). Ścieżka z env `RAZ_CODES_PATH`. Brak pliku → serwer startuje, ostrzega w logu, żaden kod nie pasuje (działa tylko legacy). Nowa akcja (`action_id`) = nowe kody.

**Synchronizacja (`POST /api/v1/sync`) — body i odpowiedź bez zmian (KONTRAKTY §5)**
- Nagłówek: `Authorization: Bearer <kod>`. Transport w Androidzie już wysyła `Bearer …` — podmieniamy tylko wartość.
- Kolejność sprawdzeń na serwerze: format (422) → nieznany `point_id` (422 „Nieznany punkt”) → kod dla **tego** `point_id` (401) → rekordy (422/409 jak dziś).
- 401 zawsze z `{"detail": "Kod nie pasuje do punktu"}` (zły kod, kod innego punktu, brak nagłówka). Telefon rozpoznaje **tylko kod statusu**, nie treść.
- `RAZ_LEGACY_TOKEN` (env, opcjonalny): jeśli ustawiony, `Bearer <legacy>` przechodzi dla każdego punktu. Na czas przejścia stary APK i `ops_demo.py` działają bez zmian. Wyłączamy po E2E (8:30).

**Aktywacja = zwykły sync**: `{"point_id": "P-A", "cursor": 0, "records": []}`.
- 200 → kod dobry, telefon od razu scala otrzymane rekordy. Skutek uboczny (akceptujemy): panel pokazuje punkt jako zsynchronizowany.
- 401 → telefon usuwa kod tylko w trakcie **aktywacji**. Przy zwykłej synchronizacji 401 = komunikat „Kod nie pasuje do punktu”, kod zostaje (żeby błąd proxy nie skasował kodu w trakcie demo).
- Brak sieci → kod zostaje zapisany, punkt może wydawać offline.

**Reset demo — zostaje obecny mechanizm, zmienia się tylko token**
- Bez zmian: `RAZ_ALLOW_RESET=1` + nagłówek `X-RAZ-Confirm-Reset: reset` + kopia bazy.
- Zamiast `demo-token`: `Authorization: Bearer $RAZ_ADMIN_TOKEN` (env). Brak zmiennej → reset zawsze 401. Kody punktów **nie** pozwalają na reset.

**`token` w `action.json`**
- Serwer i skrypty B (`app.py`, `test_app.py`, `ops_demo.py`, `demo.sh`) **przestają czytać** `ACTION["token"]` — działają niezależnie od tego, czy pole jest w pliku. `demo.sh`/`ops_demo.py` biorą kody z env `RAZ_CODE_A`, `RAZ_CODE_B` (albo `RAZ_LEGACY_TOKEN`).
- Android: `token` w `Action` staje się opcjonalny (`= ""`), nieużywany.
- Usunięcie pola z pliku robi **A, jednym commitem** w obu kopiach (`shared/action.json` i `composeResources/files/aid/action.json`), dopiero po commicie z opcjonalnym `token`. Powód: `AidConfigTest` wymaga identycznych plików, a stary model bez domyślnej wartości nie sparsowałby pliku bez `token`.
- `akcja.html` (C) może dalej dopisywać `token` — nikt go nie czyta, nic się nie psuje; usunięcie to porządek na później.

**Adres serwera**
- Domyślny w aplikacji: `https://57-131-159-119.sslip.io`.
- `normalizeUrl`: bez schematu → `https://`. Plan B (laptop w hotspocie) wymaga wpisania jawnie `http://IP:8000`, dopóki cleartext jest włączony.

**Czego nie dotykamy**: format rekordów, `id_enc`/OPS, `/api/v1/state`, `/decision`, `/ops/*` (te chroni hasło w Caddy, bez zmian w kodzie), paczki LoRa/SMS.

---

## 3. Osoba B — serwer i VPS (5:15–7:15)

### B1. HTTPS przez Caddy (5:15–6:00)

Na VPS (Debian/Ubuntu):
```bash
sudo apt install -y debian-keyring debian-archive-keyring apt-transport-https curl
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | sudo tee /etc/apt/sources.list.d/caddy-stable.list
sudo apt update && sudo apt install -y caddy
sudo ufw allow 80,443/tcp 2>/dev/null || true   # jeśli ufw jest włączony
caddy hash-password --plaintext 'HASLO_PANELU'   # skopiuj wynik do Caddyfile
```

`/etc/caddy/Caddyfile`:
```caddy
57-131-159-119.sslip.io {
    encode gzip
    # Panel, decyzje, odkrywanie tożsamości: tylko z hasłem. Sync chroni kod punktu.
    @panel not path /api/v1/sync
    basic_auth @panel {
        ops WKLEJ_HASH_Z_hash-password
    }
    reverse_proxy 127.0.0.1:8000
}
```
```bash
sudo systemctl reload caddy && journalctl -u caddy -n 30 --no-pager   # szukaj "certificate obtained"
```
Uvicorn przestaje słuchać na świecie (port 8000 tylko lokalnie):
```bash
python3 -m uvicorn app:app --host 127.0.0.1 --port 8000 --ws none
```
Sprawdzenie: `curl -I https://57-131-159-119.sslip.io/` → 401 (hasło), `curl -I http://57-131-159-119.sslip.io/` → przekierowanie na https, `curl -m 5 http://57.131.159.119:8000/` → brak połączenia.

Jeśli Let's Encrypt odmówi dla sslip.io (limit): ta sama konfiguracja z `57.131.159.119.nip.io` albo darmową subdomeną duckdns.org.

Panel nie wymaga zmian w kodzie: używa względnych adresów `fetch`, przeglądarka sama dołącza hasło.

### B2. Kody punktów (6:00–7:00)

Nowy plik `server/make_codes.py`:
```python
"""Generuje kody punktów. Wypisuje kody (do wydrukowania), zapisuje tylko skróty."""
import hashlib, json, re, secrets
from pathlib import Path

HERE = Path(__file__).resolve().parent
ACTION = json.loads((HERE.parent / "shared" / "action.json").read_text(encoding="utf-8"))
ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

def norm(code: str) -> str:
    return re.sub(r"[\s-]", "", code).upper()

def code_hash(point_id: str, code: str) -> str:
    # point_id w skrócie: kod jednego punktu nigdy nie pasuje do drugiego.
    return hashlib.sha256(f"{ACTION['action_id']}|{point_id}|{norm(code)}".encode()).hexdigest()

if __name__ == "__main__":
    hashes = {}
    for p in ACTION["points"]:
        raw = "".join(secrets.choice(ALPHABET) for _ in range(12))
        code = "-".join(raw[i:i + 4] for i in range(0, 12, 4))
        hashes[p["id"]] = code_hash(p["id"], code)
        print(f"{p['id']}  {p['name']:<20} {code}")
    (HERE / "point_codes.json").write_text(json.dumps(hashes, indent=2), encoding="utf-8")
```
Dopisać `server/point_codes.json` do `.gitignore`. Kody z wyjścia → karteczki „karta punktu” dla C.

Zmiany w `server/app.py`:
- `import make_codes` na górze; `CODES = json.loads((HERE / "point_codes.json").read_text())` (ścieżka z env `RAZ_CODES_PATH`, żeby testy mogły podać własną).
- Zamiast `require_token`:
```python
def require_point(authorization: str | None, point_id: str) -> None:
    code = (authorization or "").removeprefix("Bearer ").strip()
    expected = CODES.get(point_id, "")
    legacy = os.environ.get("RAZ_LEGACY_TOKEN")  # tylko na czas przejścia, do ~8:30
    if legacy and secrets.compare_digest(code.encode(), legacy.encode()):
        return
    if not expected or not secrets.compare_digest(make_codes.code_hash(point_id, code), expected):
        raise HTTPException(401, "Kod nie pasuje do punktu", headers={"WWW-Authenticate": "Bearer"})
```
- W `sync()`: najpierw `if payload.point_id not in POINTS: 422`, potem `require_point(authorization, payload.point_id)`. Reszta bez zmian: `validate_record` już pilnuje, że wszystkie rekordy mają ten sam `point_id`, więc Caritas z kodem Caritas nie zapisze rekordu „jako OPS”.
- `reset()`: `require_admin(authorization)` z `RAZ_ADMIN_TOKEN` (env). Bez ustawionej zmiennej reset zawsze 401.
- Usunąć `"token"` z `shared/action.json` **i** z `android/.../composeResources/files/aid/action.json` (A robi to samo u siebie; uzgodnić, kto commituje plik).
- Start na VPS na czas przejścia: `RAZ_LEGACY_TOKEN=demo-token RAZ_ADMIN_TOKEN=... python3 -m uvicorn app:app --host 127.0.0.1 --port 8000 --ws none`. Stary APK dalej działa, dopóki A nie zainstaluje nowego.

### B3. Testy i porządki (7:00–7:15)
`server/test_app.py`: zamiast `AUTH` z `ACTION['token']` fixture z tymczasowym `point_codes.json` (znane kody). Nowe testy:
- dobry kod P-A → 200; kod P-A wysłany jako P-B → 401; brak nagłówka → 401;
- kod P-A, `point_id: P-A`, rekord z `point_id: P-B` → 422 (już jest, upewnić się);
- reset bez `RAZ_ADMIN_TOKEN` → 401.

`server/demo.sh`: brać kod z env (`RAZ_CODE_A`, `RAZ_CODE_B`) zamiast `token` z `action.json`.

```bash
cd server && python3 -m pytest -q
```

---

## 4. Osoba A — Android (5:15–8:15)

Pliki w `android/verifierApp/src/commonMain/kotlin/eu/europa/ec/euidi/verifier/aid/`.

### A1. HTTPS domyślnie (5 min)
`AidSync.kt`, `normalizeUrl`: bez schematu → `https://`. Komentarz i test w `AidSyncTest` odpowiednio. Domyślny adres w `AidHomeScreen`/ekranie aktywacji: `https://57-131-159-119.sslip.io`.

### A2. Kody w magazynie i syncu (do ~6:15)
- `AidModels.kt`: `val token: String = ""` (pole przestaje być wymagane; po usunięciu z `action.json` JSON dalej się parsuje). Potem można usunąć całkiem.
- `AidStore.kt`, `AidSettings`: dodać `@SerialName("point_codes") val pointCodes: Map<String, String> = emptyMap()` oraz `setPointCode(pointId, code)` i `removePointCode(pointId)`. Uczciwie: kod leży w prywatnym katalogu aplikacji (nie Keystore); na slajd „ograniczenia”.
- `AidSync.kt`:
  - `val code = store.settings().pointCodes[pointId] ?: throw SyncException("Brak kodu punktu")`, `transport.send(url, code, request)` zamiast `a.token`.
  - 401 → osobny wyjątek/wynik `SyncResult.Unauthorized` (komunikat „Kod nie pasuje do punktu”), żeby ekran aktywacji odróżnił zły kod od braku sieci.
  - Funkcja `activate(pointId, code, url)`: normalizuj kod (spacje, `-`, wielkie litery), zapisz kod i adres, wywołaj `sync(pointId)`. `Unauthorized` → `removePointCode` + błąd. Brak sieci → kod zostaje, komunikat „Brak sieci: kod zapisany, sprawdzimy przy pierwszej synchronizacji” (offline-first: punkt może wydawać od razu).

### A3. Ekran „Wybierz swój punkt” (do ~7:30)
Nowy `ui/AidSetupScreen.kt` + `NavItem.AidSetup` w `presentation/navigation/NavItem.kt` + rejestracja w `NavHost.kt` (obok `aidHomeScreen`).
- Lista punktów z `AidConfig.action().points` (nazwa + organizacja), kliknięcie rozwija pole „Kod punktu” (`KeyboardCapitalization.Characters`) i przycisk „Aktywuj”.
- Pole adresu serwera schowane pod „Zaawansowane” z wartością domyślną.
- Wynik: zielony „Punkt OPS Lądek aktywny” → `navigate(AidHome) { popUpTo(AidSetup) { inclusive = true } }`; czerwony „Kod nie pasuje do punktu Caritas Stronie”; żółty „brak sieci, kod zapisany”.

`AidHomeScreen.kt`:
- w `refresh()`: jeśli `settings.pointCodes` puste → `navController.navigate(NavItem.AidSetup)` (start NavHost zostaje na `AidHome`, mniej zmian);
- przełącznik profili pokazuje **tylko aktywowane punkty** + przycisk „+ Dodaj punkt” → `AidSetup`. Dzięki temu demo z dwoma profilami na jednym telefonie dalej działa (aktywujemy oba kody);
- domyślny wybór: pierwszy aktywowany zamiast `a.points.first()`;
- pole adresu serwera można zostawić (wypełnione https).

### A4. Testy, cleartext, build (7:30–8:15)
- `AidSyncTest`, `AidModelsTest`, `AidEngineTest`, `AidPacketTest`, `AidPacketServiceTest`: zamiast `token = "demo-token"` kod w ustawieniach; nowy test: 401 → `Unauthorized`, kod usunięty.
- `androidVerifierApp/src/main/AndroidManifest.xml`: `usesCleartextTraffic="false"` **dopiero gdy C potwierdzi HTTPS na obu telefonach**. Osobny commit, łatwy do cofnięcia, bo to wyłącza plan B (laptop po `http://` w hotspocie).
- `gradlew installDevDebug` na oba telefony.

Paczki LoRa/SMS (RAZ1) zostają bez zmian: nie idą przez serwer, kod ich nie dotyczy (ograniczenie do wspomnienia, nie do naprawy dziś).

---

## 5. Osoba C — testy, telefony, demo (równolegle)

- 5:30: ustalić z B hasło panelu i zapisać w menedżerze haseł zespołu (nie w repo, nie w DEMO.md).
- Po B1 (~6:00): na obu telefonach w przeglądarce `https://57-131-159-119.sslip.io` → kłódka, pytanie o hasło. Na laptopie panel z hasłem. Test przez **dane komórkowe**, nie tylko Wi-Fi.
- Po B2 (~7:00) z laptopa:
```bash
U=https://57-131-159-119.sslip.io/api/v1/sync
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $KOD_A" -H 'Content-Type: application/json' -d '{"point_id":"P-A","cursor":0,"records":[]}' $U   # 200
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $KOD_A" -H 'Content-Type: application/json' -d '{"point_id":"P-B","cursor":0,"records":[]}' $U   # 401
curl -s -o /dev/null -w '%{http_code}\n' -X POST https://57-131-159-119.sslip.io/api/v1/ops/reveal   # 401 (hasło)
```
- Karty punktów: dwie karteczki „OPS Lądek / kod …”, „Caritas Stronie / kod …” (rekwizyt na demo, 10 s w pitchu: „kod pasuje tylko do jednego punktu”).
- Po APK A (~8:15): pełny test E2E z `DEMO.md` (portfel → ZIELONY → sync → CZERWONY w B → panel → odkryj) + nowe kroki: pierwszy start pokazuje listę, zły kod (kod Caritas przy OPS) → czerwony komunikat.
- `docs/DEMO.md`: dopisać aktywację; slajd „Bezpieczeństwo”: HTTPS, kod punktu, panel za hasłem, dziennik odkryć; „dalej: certyfikat punktu w Keystore (mTLS) + certyfikat strony ufającej z rejestru UE”.

(Jeśli jest 4. osoba: przejmuje od C slajd i karty, C tylko testuje.)

---

## 6. Kolejność i punkty kontrolne

| Godz. | Co musi działać | Jeśli nie |
|---|---|---|
| 6:00 | HTTPS + hasło panelu (B1), stary APK synchronizuje po https (wpisany adres) | Zostajemy na http, kody robimy dalej |
| 7:15 | Kody na serwerze, `RAZ_LEGACY_TOKEN` jeszcze włączony, testy zielone | Bez kodów; zostaje HTTPS + hasło panelu |
| 8:15 | Nowy APK z ekranem wyboru punktu na obu telefonach | Stary APK + legacy token, kody tylko na slajdzie |
| 8:30 | C: pełne E2E. Potem B wyłącza `RAZ_LEGACY_TOKEN`, A wyłącza cleartext | Zostawiamy włączone, mówimy uczciwie |
| 9:00 | Koniec. Od teraz tylko demo, film, slajdy | — |

Merge: B pracuje w `server/` + `shared/action.json`, A w `android/`. Jedyny wspólny plik to `action.json` (usunięcie `token`): robi to B, A tylko robi `token` opcjonalnym, więc kolejność merge nie ma znaczenia.
