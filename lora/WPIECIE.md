# Wpięcie RAZ1 (SMS / LoRa) w aplikację: co jest gdzie

Cała funkcja siedzi w **nowych plikach**. W kodzie A jest jedna linia.

## Jedyna zmiana w pliku A
`android/verifierApp/src/commonMain/kotlin/eu/europa/ec/euidi/verifier/aid/ui/AidHomeScreen.kt`,
zaraz pod przyciskiem „Zapisane rekordy”:
```kotlin
AidPacketSection(onChanged = { scope.launch { refresh() } }) // LoRa/SMS: paczki RAZ1 (lora/WPIECIE.md)
```
Bez importów (ten sam pakiet `aid.ui`). Przy konflikcie: zostawić linie A i tę jedną linię.

## Nowe pliki
| Plik | Co robi |
|---|---|
| `aid/AidPacket.kt` | kodek RAZ1 (port `lora/compact.py`), `AidPacketService.export/import` na `AidStore` |
| `aid/ui/PacketScreen.kt` | przycisk „Bez internetu: SMS / LoRa” + pełnoekranowe okno: przygotuj paczki, SMS / Udostępnij / Kopiuj, Wklej / Wczytaj |
| `aid/ui/PacketTools.kt` + `.android.kt` + `.ios.kt` | SMS (`ACTION_SENDTO`, bez uprawnień), „Udostępnij” (`ACTION_SEND`), schowek |
| `commonTest/.../AidPacketTest.kt` | te same bajty co Python (wektory), odrzucanie podróbek, dzielenie na SMS |
| `commonTest/.../AidPacketVectors.kt` | **generowany** przez `python3 lora/make_vectors.py` |
| `androidHostTest/.../AidPacketServiceTest.kt` | A wydaje → paczka → B wczytuje → CZERWONY, bez serwera |
| `aid/AidSmsInbox.kt` | automatyczny odbiór: SMS z paczką → wszystkie profile poza nadawcą, zdarzenie dla UI |
| `androidMain/.../aid/AidSmsReceiver.kt` | odbiornik systemowy SMS (`RECEIVE_SMS`); bierze tylko treści z `RAZ1.` |
| `aid/ui/SmsAutoReceive.kt` + `.android.kt` + `.ios.kt` | przycisk „Włącz automatyczny odbiór SMS” (pytanie o uprawnienie) |
| `androidHostTest/.../AidSmsInboxTest.kt` | SMS z A → B CZERWONY; zwykły SMS ignorowany; podróbka odrzucona |
| `aid/AidSmsOutbox.kt` | automatyczna wysyłka: które własne rekordy jeszcze nie poszły, podział na SMS-y |
| `androidMain/.../aid/AidSmsSender.kt` | wysyłka `SmsManager` (`SEND_SMS`) z potwierdzeniem od sieci; pamięta `id` wysłanych; budzik co 30 min |
| `androidMain/.../aid/AidSmsAlarmReceiver.kt` | budzik: runda wysyłki i ustawienie następnej |
| `androidMain/.../aid/AidSmsBootReceiver.kt` | po restarcie telefonu / aktualizacji: automat wraca sam (jeśli włączony) |
| `aid/ui/SmsAutoSend.kt` + `.android.kt` + `.ios.kt` | numer drugiego punktu, „Włącz automatyczną wysyłkę” |
| `androidHostTest/.../AidSmsOutboxTest.kt` | idą tylko własne, niewysłane rekordy; SMS z A → B CZERWONY |

Manifest `verifierApp/src/androidMain/AndroidManifest.xml` (był pusty): uprawnienie `RECEIVE_SMS` i odbiornik, oznaczone `AID:`.

Nie zmieniamy: `AidStore`, `AidSync`, `AidModels`, `AidPlatform`, `NavItem`, `NavHost`, `action.json`, serwera.
Odbiór używa istniejącego `AidStore.applySync` (pusty `accepted`, ten sam kursor, bez `last_sync`).

## Zasady, które trzeba znać
- Paczka **dopisuje** rekordy innych punktów, ale **nie odświeża** świeżości („dane z punktu B”).
  CZERWONY działa od razu; ŻÓŁTY dla drogich zasobów zostaje do synchronizacji HTTP (nigdy fałszywy ZIELONY).
- Pole `id_enc` (docs/OPS_INTEGRACJA.md) **nie jedzie paczką** (~256 B, nie mieści się w ramce LoRa).
  Dojeżdża przez HTTP: telefon przy każdej synchronizacji wysyła wszystkie własne rekordy.
- Ten sam rekord przysłany paczką i potem przez HTTP to ten sam `id` i ta sama treść, więc serwer nie zgłosi 409.

## Testy
```bash
cd android && ./gradlew :verifierApp:testAndroidHostTest   # nazwa zadania: patrz Gradle → verifierApp → verification
python3 -m unittest lora/test_compact.py -v
```
Po zmianie formatu w `compact.py`: `python3 lora/make_vectors.py` (odświeża wektory dla Kotlina).

## Automatyczny odbiór SMS
Pod przyciskiem „Bez internetu…” jest „Włącz automatyczny odbiór SMS” (Android pyta raz; w oknie pisze
„wysyłać i wyświetlać SMS-y”, bo tak nazywa grupę uprawnień, prosimy tylko o odbiór). Potem każdy SMS z `RAZ1.`
wczytuje się sam: przechodzi te same kontrole (znacznik akcji, podpis MAC), trafia do każdego profilu na
telefonie oprócz nadawcy, pokazuje się dymek „SMS RAZ1: dopisano 1 rekord z OPS”. Zwykłe SMS-y są pomijane,
nic nie jest logowane. We wdrożeniu przez Sklep Play: SMS User Consent API zamiast `RECEIVE_SMS`.

## Automatyczna wysyłka SMS (co 30 minut)
W „Bez internetu…” → „Automatyczna wysyłka SMS”: numer drugiego punktu (na jednym telefonie: własny) →
„Włącz automatyczną wysyłkę” (Android pyta o `SEND_SMS`). Co 30–40 minut (budzik systemowy z oknem 10 min, także
przy zamkniętej aplikacji) aplikacja wysyła własne, jeszcze niewysłane rekordy wybranego profilu; jeśli nic nie czeka,
nie wysyła nic. Na ekranie startowym: „Wyślij zaległe SMS-em teraz” (np. na demo). Rekord liczy się jako wysłany
dopiero po potwierdzeniu od sieci; bez zasięgu czeka do następnej rundy. Powtórka niczego nie dubluje (odbiorca
scala po `id`). Ręczna wysyłka (Przygotuj paczki → SMS / Udostępnij do Meshtastic / Kopiuj) działa niezależnie.
Po restarcie telefonu i po aktualizacji aplikacji automat wraca sam (`RECEIVE_BOOT_COMPLETED`), jeśli był włączony.
W głębokim uśpieniu telefonu (Doze) zwykły budzik jest odkładany; zapasowy budzik „także w uśpieniu” robi rundę
najpóźniej po ok. 70 min. Wyłączenie: „Wyłącz automat” na ekranie startowym albo „Wyłącz” w „Bez internetu…”;
wyłączony automat nie wysyła nic i nie wraca po restarcie. Nie działa po „Wymuś zatrzymanie” (blokada Androida).
Kolejność łączy: internet → synchronizacja HTTP, sieć komórkowa → SMS (automat), brak sieci → ta sama paczka
przez LoRę/Meshtastic („Udostępnij”; automatycznie dopiero ze sprzętem).

## Demo na jednym telefonie
1. Profil A → wydanie osuszacza.
2. „Bez internetu: SMS / LoRa” → SMS → „Przygotuj paczki” → **SMS** → wyślij na własny numer.
3. Przychodzi SMS → z automatycznym odbiorem wczytuje się sam (dymek); bez niego: skopiuj → profil B → **Wklej** → **Wczytaj**.
4. Ta sama osoba w B → CZERWONY „Wydano w punkcie A (OPS)”, bez internetu.
