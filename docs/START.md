# START — co budujemy i kto co robi (stan: 5.12, 22:55)

Obowiązują dwa pliki: ten (co i kto) oraz `docs/KONTRAKTY.md` (jak: stack, ekrany, synchronizacja, wąskie gardła). Wszystko inne (dokument z analizą, folder `archiwum/`) to tło.

## Co budujemy (1 zdanie)
Wspólną ewidencję deficytowych zasobów (osuszacze, agregaty, bony) dla kilku organizacji w gminie: działa offline, tożsamość z portfela UE (EUDI), punkt zapisuje tylko pseudonim osoby, nie jej dane.

## Sprzęt
Telefon 1 = mieszkaniec (portfel UE). Telefon 2 = punkt wydawania (nasza aplikacja). E-dowód z NFC = druga ścieżka tożsamości. Bez emulatora.

## Demo (jedyna ścieżka, którą musimy dowieźć)
1. Telefon 2 jako punkt A (OPS), offline. Mieszkaniec pokazuje QR z portfela → BLE → ZIELONY → „Wydaj osuszacz”.
2. Telefon 2 przełączamy na punkt B (Caritas) — aplikacja ma dwa profile punktu z osobnymi danymi lokalnymi, jak dwa osobne telefony. Ta sama osoba przychodzi z e-dowodem (NFC) albo wpisem ręcznym → ZIELONY, bo punkt B nic nie wie. To jest problem, który pokazujemy.
3. Włączamy sieć → „Synchronizuj” dla obu profili → serwer → punkt B pokazuje CZERWONY „odebrał w A o HH:MM”, panel pokazuje flagę.
4. Pokazujemy, co jest zapisane: tylko ciąg znaków.
Na scenie mówimy wprost: „drugi punkt symulujemy profilem na tym samym telefonie”.

## Role
| Osoba | Laptop | Robi |
| --- | --- | --- |
| A | z Android Studio | cały kod Androida (fork weryfikatora UE + nasze ekrany + NFC) |
| B | z Pythonem | serwer synchronizacji |
| C | dowolny | panel koordynatora, telefony, demo, slajdy |

## Teraz: przygotowania (do 23:30)
**A:** po wrzuceniu repo RAZ: otworzyć katalog `android/` w Android Studio (Gradle JDK 17) → `./gradlew :androidVerifierApp:assembleDevDebug` → wgrać kablem na telefon 2 → test z portfelem offline (samolot + ręcznie Bluetooth). Jeśli A już sklonował oryginał UE, może od razu na nim sprawdzić build — to ten sam kod.
**B:** Python 3.10+, `pip install fastapi uvicorn`. Laptop na hotspocie telefonu, `python3 -m http.server 8000`, otworzyć z telefonu 2 w przeglądarce `http://<IP laptopa>:8000`. Musi działać.
**C:** telefon 1: portfel + PIN + PID (From list → PID → FormEU). **Wpisać nazwisko, imię i datę urodzenia właściciela e-dowodu, którego użyjemy** — inaczej odciski z portfela i z dowodu nie będą się zgadzać i demo nie pokaże duplikatu. Test offline z pobranym weryfikatorem na telefonie 2 (samolot + ręcznie Bluetooth). Zrzuty ekranu, zanotować format daty.
**C, e-dowód:** zainstalować na telefonie 2 z Google Play darmową aplikację do odczytu dokumentów z chipem (np. „ReadID Me”), wpisać CAN (6 cyfr z przodu dowodu), przyłożyć dowód. Jeśli pokaże imię, nazwisko i datę urodzenia, telefon i dowód nadają się do ścieżki NFC.

## 23:30 — punkt kontrolny
Odpisujemy w wątku: czy build A działa z portfelem, czy telefon widzi laptop B, czy e-dowód odczytał się przez NFC. Zadania szczegółowo: `docs/PODZIAL_PRACY.md`.

## Czego nie robimy w nocy
QR konfiguracyjny, Keystore, plik kuriera, paszport, szyfrowana tożsamość. E-dowód NFC robimy dopiero po działającej ścieżce z portfelem i wpisem ręcznym (wpis ręczny to zabezpieczenie, gdyby NFC nie wyszło). To slajdy albo dodatki rano.
