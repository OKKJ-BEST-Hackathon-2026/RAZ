# Odkrywanie tożsamości przez OPS — instrukcja dla A i B

Autor: C. Stan na 6.12, 2:20, dopasowane do `main` @ f565c28. **Nic z tego nie jest jeszcze wpięte.**
Zmienia kontrakt rekordu (KONTRAKTY §3: nowe pole `id_enc`), więc wymaga zgody A, B i C.

## O co chodzi (1 minuta)
Punkt nadal liczy odcisk i na jego podstawie decyduje. Dodatkowo przy wydaniu dokleja do rekordu `id_enc`:
nazwisko, imię i datę urodzenia zaszyfrowane **kluczem publicznym OPS**. Telefon nie umie tego odszyfrować.
Serwer odszyfruje `id_enc` **tylko** dla rekordów aktywnego duplikatu (flaga z panelu), na prośbę pracownika OPS
z podanym powodem. Każda próba (także odrzucona) trafia do dziennika. `id_enc` nigdy nie jest odsyłany innym punktom.

Na pitch: już nie mówimy „zapisujemy tylko pseudonim”, tylko „dane są zaszyfrowane kluczem OPS i odkrywane wyłącznie
przy duplikacie, z dziennikiem”. Zaszyfrowane dane osobowe to nadal dane osobowe (RODO).

## Co już jest w repo (pliki C)
| Plik | Co robi |
| --- | --- |
| `server/ops.py` | Router FastAPI: `GET /api/v1/ops/status`, `POST /api/v1/ops/reveal` `{fp, resource, operator, reason}`, `GET /api/v1/ops/audit`; funkcja `save_identity(db, record_id, id_enc)`. Własne tabele `ops_identity`, `ops_audit` w tej samej bazie SQLite. |
| `server/ops_demo.py` | `klucz` (tworzy klucz, wypisuje klucz publiczny), `publiczny`, `wyslij [URL]` (A i B wydają agregat tej samej osobie z `id_enc`). |
| `server/static/index.html` | Przycisk „ODKRYJ TOŻSAMOŚĆ” przy duplikacie, okno „kto” + „powód”, wynik przez 60 s, dziennik. Bez integracji przycisk jest ukryty. |

Dopóki `app.py` nie importuje `ops`, nic się nie zmienia w działaniu serwera ani aplikacji.

## Wspólne ustalenia (A i B)
- Szyfr: **RSA-2048, OAEP, SHA-256, MGF1 z SHA-256**, bez etykiety.
- Tekst jawny (UTF-8): `NAZWISKO|IMIĘ|RRRR-MM-DD` — dane tak, jak przyszły (portfel / MRZ / wpis ręczny), **bez** normalizacji z odcisku; znak `|` w danych zamieniony na spację.
- `id_enc` = base64url **bez** `=`. Długość dla RSA-2048: 342 znaki.
- Klucz publiczny: SPKI DER w base64url, w `action.json` pod `ops_public_key_b64u`.
- Klucz prywatny: plik PEM tylko na laptopie z serwerem, domyślnie `~/.config/raz/ops_private.pem` (poza repo; inna ścieżka: zmienna `RAZ_OPS_KEY`).
- Rekordy VOID i rekordy innych punktów nie mają `id_enc` (`null`).

### Klucz (robi B, raz)
```
cd server
python3 ops_demo.py klucz
```
Wypisze linię `"ops_public_key_b64u": "..."`. B wkleja ją do `shared/action.json`, A do
`android/verifierApp/src/commonMain/composeResources/files/aid/action.json` (te pliki muszą zostać identyczne).
Uwaga: nowy klucz = nowy klucz publiczny w aplikacji. Nie generować drugi raz po zbudowaniu APK.

---

## Część B — serwer (`server/app.py`, `server/requirements.txt`)

### 1. Zależność
Sprawdzenie: `python3 -c "import cryptography; print(cryptography.__version__)"`
Brak → `pip install cryptography` (w venv) albo `sudo apt install python3-cryptography`.
Do `server/requirements.txt` dopisać linię `cryptography`.
Bez tej biblioteki serwer działa dalej, tylko `reveal` zwraca 503 z komunikatem.

### 2. app.py — 6 linii (diff względem obecnego `main`)
```diff
--- a/server/app.py
+++ b/server/app.py
@@ -28,6 +28,8 @@
 from fastapi.staticfiles import StaticFiles
 from pydantic import BaseModel, ConfigDict, Field, StrictInt, StrictStr
 
+import ops  # OPS: odkrywanie tożsamości tylko dla duplikatów
+
 HERE = Path(__file__).resolve().parent
 with (HERE.parent / "shared" / "action.json").open(encoding="utf-8") as file:
     ACTION = json.load(file)
@@ -81,6 +83,7 @@
     resource: StrictStr
     source: Literal["EUDI", "EID_NFC", "MANUAL"]
     device_ts: StrictStr
+    id_enc: StrictStr | None = None  # OPS: zaszyfrowana tożsamość; nie trafia do records ani do innych punktów
 
 
 class SyncRequest(Payload):
@@ -239,6 +242,8 @@
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", (*values, seq),
                     )
                     inserted_count += 1
+                if record.id_enc:  # OPS: także dla powtórek (INSERT OR IGNORE)
+                    ops.save_identity(db, record.id, record.id_enc)
                 accepted[record.id] = None
             db.execute("UPDATE sequence_state SET last_seq = ? WHERE singleton = 1", (seq,))
 
@@ -327,6 +332,7 @@
     def index():
         return FileResponse(HERE / "static" / "index.html")
 
+    api.include_router(ops.create_router(path, POINTS, RESOURCES))  # OPS
     api.mount("/static", StaticFiles(directory=HERE / "static"), name="static")
     return api
 
```
Dlaczego tak:
- `id_enc` jest polem modelu `Record` (inaczej `extra="forbid"` odrzuci paczkę z telefonu: 422).
- `id_enc` **nie** jest w `FIELDS`/`RECORD_FIELDS`, więc nie trafia do tabeli `records`, nie bierze udziału w porównaniu powtórek (409) i nie jest odsyłany innym punktom.
- `save_identity` jest wołane także dla powtórek: telefon wysyła teraz przy każdej synchronizacji wszystkie własne rekordy, a `INSERT OR IGNORE` uzupełni brakujące `id_enc` bez dubli.
- Błędne `id_enc` → 422 i cała paczka się wycofuje (ta sama transakcja).

### 3. Test B (bez telefonu)
```
cd server
python3 -m pytest -q test_app.py          # dalej 16/16
python3 ops_demo.py klucz                 # jeśli jeszcze nie ma klucza
python3 -m uvicorn app:app --host 0.0.0.0 --port 8000 --ws none
python3 ops_demo.py wyslij                # w drugim terminalu
curl -s http://127.0.0.1:8000/api/v1/ops/status    # {"enabled":true,...}
```
Sprawdzone przez C na kopii `main` @ f565c28 z tym diffem: testy 16/16, `wyslij` → flaga, `reveal` zwraca dane,
`sync` innego punktu nie zawiera `id_enc`.

**B gotowe, gdy:** testy przechodzą, `ops/status` = `enabled: true`, w panelu przy fladze „Agregat” jest przycisk
„ODKRYJ TOŻSAMOŚĆ” i po podaniu kto/powód pojawia się „Kowalska Anna, ur. 1975-03-14” oraz wpis w dzienniku.

---

## Część A — aplikacja (Kotlin)

### 1. Model (`aid/AidModels.kt`)
```kotlin
// Action:
@SerialName("ops_public_key_b64u") val opsPublicKeyB64u: String? = null,
// AidRecord (na końcu, domyślnie null — stare pliki .jsonl dalej się wczytają):
@SerialName("id_enc") val idEnc: String? = null,
```
`AidJson` ma `encodeDefaults = true`, więc rekordy bez szyfrogramu wyślą `"id_enc": null` — serwer to akceptuje.

### 2. Szyfrowanie (expect/actual jak `hmacSha256`)
`commonMain/.../aid/AidPlatform.kt`:
```kotlin
/** RSA-OAEP-SHA256 (MGF1-SHA256) „NAZWISKO|IMIĘ|RRRR-MM-DD” kluczem publicznym OPS → base64url bez '='. */
internal expect fun encryptIdentity(publicKeyB64u: String, family: String, given: String, birthDate: String): String?
```
`androidMain/.../aid/AidPlatform.android.kt` (java.util.Base64 działa też w testach JVM):
```kotlin
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

internal actual fun encryptIdentity(publicKeyB64u: String, family: String, given: String, birthDate: String): String? {
    val key = KeyFactory.getInstance("RSA")
        .generatePublic(X509EncodedKeySpec(java.util.Base64.getUrlDecoder().decode(publicKeyB64u)))
    val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
    // WAŻNE: jawne MGF1-SHA256. Bez OAEPParameterSpec Android użyje MGF1-SHA1 i serwer NIC nie odszyfruje.
    cipher.init(Cipher.ENCRYPT_MODE, key,
        OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
    val plain = listOf(family, given, birthDate).joinToString("|") { it.replace("|", " ") }
    return java.util.Base64.getUrlEncoder().withoutPadding()
        .encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
}
```
`iosMain/.../aid/AidPlatform.ios.kt`: `internal actual fun encryptIdentity(...): String? = null`
Sprawdzone przez C: identyczny kod w Javie (to samo API `javax.crypto`) daje szyfrogram, który `ops.py` odszyfrowuje, z polskimi znakami.

### 3. Gdzie wołać
- Szyfrować **raz**, przy tworzeniu rekordu ISSUE/RESERVE, i zapisać w `AidRecord.idEnc` (plik `.jsonl` profilu).
  Przy synchronizacji wysyłać zapisany szyfrogram, nie liczyć nowego: po wyjściu z ekranu wyniku danych osoby już nie ma.
- Najprościej: `AidResultScreen.reload()` ma `Person`; tam policzyć
  `val idEnc = a.opsPublicKeyB64u?.let { encryptIdentity(it, p.familyName, p.givenName, p.birthDate) }`
  i przekazać do `engine.issue(...)` / `engine.reserve(...)` nowym parametrem `idEnc: String? = null`,
  który `AidEngine.record()` wpisuje do `AidRecord(... idEnc = idEnc)`.
- `void()` zostaje bez zmian (`idEnc = null`).
- Brak klucza w `action.json` → `idEnc = null` → wszystko działa jak dziś.
- Nie logować `Person` ani tekstu jawnego (CLAUDE.md).

### 4. Test A
- Test jednostkowy (androidHostTest): `encryptIdentity(...)` dla klucza z `action.json` zwraca 342 znaki base64url.
- Test na telefonie z serwerem B: profil A, portfel → ZIELONY → Wydaj agregat; profil B, wpis ręczny tej samej osoby →
  Wydaj (albo rezerwuj); synchronizacja obu → panel: flaga → „ODKRYJ TOŻSAMOŚĆ” → widać dane osoby z portfela i z wpisu.

**A gotowe, gdy:** w panelu po odkryciu przy obu wizytach są dane osoby (nie „nie da się odszyfrować” ani „brak zaszyfrowanych danych”).
„Nie da się odszyfrować” = prawie na pewno brak `OAEPParameterSpec` (MGF1-SHA1) albo inny klucz publiczny niż na serwerze.

---

## Test end-to-end (A + B + C)
1. B: klucz, linia w obu `action.json`, diff w `app.py`, `cryptography`, serwer na `0.0.0.0:8000`.
2. A: build z kluczem publicznym, telefon w sieci hotspotu.
3. Profil A (OPS): portfel → Wydaj agregat. Profil B (Caritas): wpis ręczny tej samej osoby → Wydaj/Rezerwuj.
4. Synchronizuj oba profile → panel pokazuje flagę.
5. C w panelu: „ODKRYJ TOŻSAMOŚĆ”, kto + powód → dane przez 60 s, wpis „ODKRYTO” w dzienniku.
6. Kontrola odmowy: `reveal` dla osoby bez duplikatu → 403 i wpis „ODMOWA” w dzienniku.

## Ograniczenia (mówimy wprost)
- `reveal` i `audit` nie mają logowania: w demo panel działa w zaufanej sieci, „kto” wpisuje sam pracownik. We wdrożeniu: logowanie OPS.
- Klucz prywatny to plik na laptopie, nie HSM. Kto ma ten plik, odszyfruje wszystkie `id_enc`.
- Dziennik nie zawiera danych osobowych (pseudonim, zasób, kto, powód, wynik).
- Telefon wysyła przy każdej synchronizacji wszystkie własne rekordy, więc z `id_enc` każdy rekord to ok. 350 znaków więcej.
