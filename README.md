# RAZ — wspólna ewidencja pomocy

**Pomoc tam, gdzie jest potrzebna. Nawet bez internetu.**

![Hackathon](https://img.shields.io/badge/BEST%20BHL-2026-2563EB?style=flat-square)
![Offline first](https://img.shields.io/badge/architektura-offline--first-0F766E?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Android-7C3AED?style=flat-square)
![FastAPI](https://img.shields.io/badge/FastAPI-Python-059669?style=flat-square)
![SQLite](https://img.shields.io/badge/baza-SQLite-334155?style=flat-square)

Projekt powstał podczas hackathonu **BEST BHL 2026**. RAZ pomaga gminom i organizacjom humanitarnym koordynować wydawanie deficytowych zasobów po klęskach żywiołowych — bez konieczności utrzymywania stałego połączenia z internetem.

[Jak działa](#jak-działa-raz) · [Architektura](#architektura-systemu) · [Uruchomienie](#uruchomienie-lokalne) · [Bezpieczeństwo](#bezpieczeństwo-i-prywatność) · [Testy](#testy)

## Problem, który rozwiązujemy

Po powodzi OPS, Caritas i inne organizacje mogą wydawać osuszacze, agregaty i pozostałe zasoby na podstawie niezależnych list. Brak wymiany informacji sprzyja wielokrotnemu pobieraniu ograniczonej pomocy, a awarie infrastruktury utrudniają korzystanie z centralnych systemów.

RAZ łączy punkty w jedną ewidencję, pozwala podejmować decyzje lokalnie i wykrywa przekroczenia limitów po wymianie rekordów. Flaga duplikatu jest sygnałem do wyjaśnienia, a nie automatycznym stwierdzeniem nadużycia.

## Architektura systemu

```mermaid
flowchart TB
    subgraph ID["01 · IDENTYFIKACJA MIESZKAŃCA"]
        direction LR
        EUDI["Portfel UE<br/>QR + Bluetooth"]
        NFC["E-dowód<br/>NFC + CAN"]
        MAN["Okazany dokument<br/>Wpis ręczny"]
    end

    subgraph POINT["02 · PUNKT POMOCY — APLIKACJA OFFLINE-FIRST"]
        direction TB
        FP["Pseudonim osoby<br/>HMAC-SHA256"]
        RULE{"Lokalna decyzja<br/>limit + świeżość danych"}
        GREEN["ZIELONY<br/>Wydanie możliwe"]
        YELLOW["ŻÓŁTY<br/>Tylko rezerwacja"]
        RED["CZERWONY<br/>Limit osiągnięty"]
        ENC["Szyfrowanie tożsamości<br/>Klucz publiczny OPS"]
        STORE[("Lokalny rejestr<br/>UUID · ISSUE · RESERVE · VOID")]
        FP --> RULE
        RULE --> GREEN & YELLOW & RED
        GREEN --> STORE
        YELLOW --> STORE
        ENC -->|id_enc| STORE
    end

    EUDI & NFC & MAN --> FP
    EUDI & NFC & MAN --> ENC

    subgraph LINKS["03 · KANAŁY WYMIANY"]
        direction LR
        HTTP["HTTPS<br/>Kod punktu · Sync API"]
        SMS["SMS · RAZ1<br/>Kompaktowe paczki"]
        LORA["LoRa / Meshtastic<br/>Rozszerzenie sprzętowe"]
    end

    STORE <-->|Rekordy| HTTP
    STORE <-->|Bez id_enc| SMS
    STORE <-.->|Bez id_enc| LORA
    SMS <--> PEER["Inny punkt pomocy<br/>Lokalny rejestr"]
    LORA <-.-> PEER

    subgraph HUB["04 · CENTRUM KOORDYNACJI"]
        direction TB
        API["FastAPI<br/>Walidacja i scalanie UUID"]
        DB[("SQLite<br/>Wydania i rezerwacje")]
        SEC[("Osobna tabela<br/>Szyfrogramy OPS")]
        FLAG{"Aktywne rekordy<br/>ponad limit?"}
        PANEL["Panel koordynatora<br/>Magazyny · synchronizacje · flagi"]
        REVEAL["Odkrycie tożsamości OPS<br/>Operator + powód + klucz prywatny"]
        AUDIT[("Dziennik audytu")]
        API --> DB
        API --> SEC
        DB --> FLAG
        DB --> PANEL
        FLAG -->|Tak| PANEL
        PANEL -->|Żądanie dla aktywnej flagi| REVEAL
        SEC --> REVEAL
        REVEAL --> AUDIT
    end

    HTTP <--> API
    PEER <-->|HTTPS| API

    classDef identity fill:#EFF6FF,stroke:#60A5FA,color:#1E3A8A,stroke-width:1.5px;
    classDef local fill:#F0FDFA,stroke:#14B8A6,color:#134E4A,stroke-width:1.5px;
    classDef decision fill:#F8FAFC,stroke:#64748B,color:#334155,stroke-width:1.5px;
    classDef green fill:#DCFCE7,stroke:#22C55E,color:#14532D,stroke-width:2px;
    classDef yellow fill:#FEF3C7,stroke:#F59E0B,color:#78350F,stroke-width:2px;
    classDef red fill:#FEE2E2,stroke:#EF4444,color:#7F1D1D,stroke-width:2px;
    classDef transport fill:#E0F2FE,stroke:#0284C7,color:#0C4A6E,stroke-width:1.5px;
    classDef future fill:#F1F5F9,stroke:#94A3B8,color:#334155,stroke-dasharray:5 4;
    classDef hub fill:#EDE9FE,stroke:#8B5CF6,color:#4C1D95,stroke-width:1.5px;
    classDef secure fill:#FCE7F3,stroke:#DB2777,color:#831843,stroke-width:1.5px;
    class EUDI,NFC,MAN identity;
    class FP,STORE,PEER local;
    class RULE,FLAG decision;
    class GREEN green;
    class YELLOW yellow;
    class RED red;
    class HTTP,SMS transport;
    class LORA future;
    class API,DB,PANEL hub;
    class ENC,SEC,REVEAL,AUDIT secure;
```

Linie przerywane oznaczają kanał LoRa wymagający dodatkowej infrastruktury. RAZ1 przez SMS jest dostępny niezależnie od połączenia internetowego, ale wymaga sieci komórkowej. Dane osobowe zaszyfrowane dla OPS nie są przekazywane w paczkach RAZ1 ani w odpowiedzi synchronizacyjnej innych punktów.

## Jak działa RAZ

1. **Identyfikacja:** wolontariusz odczytuje dane z portfela EUDI, e-dowodu przez NFC lub wpisuje je ręcznie na podstawie dokumentu. Wpis ręczny ma niższy poziom zaufania.
2. **Pseudonimizacja:** aplikacja normalizuje nazwisko, pierwsze imię i datę urodzenia, a następnie oblicza 128-bitowy fragment HMAC-SHA256, kodowany jako 22 znaki base64url. Te same znormalizowane dane i klucz akcji dają ten sam pseudonim.
3. **Decyzja offline:** lokalne rekordy i świeżość informacji z innych punktów określają możliwość wydania.
4. **Zapis:** zdarzenie otrzymuje własny UUID; anulowanie tworzy odrębny rekord `VOID`, nie usuwa historii. Przy dostępnej konfiguracji OPS do wydania lub rezerwacji można dołączyć zaszyfrowaną tożsamość.
5. **Wymiana:** telefon przesyła własne rekordy, pobiera historię pozostałych punktów i scala ją po UUID. Alternatywny kanał RAZ1 umożliwia wymianę przez SMS bez internetu.
6. **Koordynacja:** serwer wykrywa aktywne rekordy ponad limit; koordynator widzi stan zasobów i może rozpatrzyć flagę.

| Status | Znaczenie | Dostępna czynność |
| --- | --- | --- |
| 🟢 **ZIELONY** | Limit nie został osiągnięty, a dla drogiego zasobu dane są świeże. | Wydaj lub zarezerwuj. |
| 🟡 **ŻÓŁTY** | Limit nie został osiągnięty, ale dla drogiego zasobu brakuje aktualnych danych z innych punktów. | Tylko rezerwacja. |
| 🔴 **CZERWONY** | Aktywne wydania i rezerwacje osiągnęły limit. | Nie wydawaj ani nie rezerwuj kolejnego zasobu. |

### Przykład: dwa punkty, jedna ewidencja

```mermaid
sequenceDiagram
    participant A as OPS · P-A
    participant S as Serwer RAZ
    participant B as Caritas · P-B
    A->>A: Wydanie osuszacza offline
    A->>S: Sync — własne rekordy + kod punktu
    S-->>A: Potwierdzenie + historia innych punktów
    B->>S: Sync — własne rekordy + kod punktu
    S-->>B: Rekord wydania z OPS
    B->>B: Ta sama osoba → CZERWONY
    Note over A,B: Jeżeli oba punkty wydadzą zasób przed wymianą danych,<br/>serwer wykryje przekroczenie limitu po synchronizacji.
```

## Łączność w warunkach kryzysowych

| Kanał | Zastosowanie | Stan |
| --- | --- | --- |
| HTTPS | Pełna wymiana z serwerem, w tym szyfrogramy OPS | Implementacja API i klienta |
| SMS / RAZ1 | Wymiana rekordów bez internetu, ręczna lub automatyczna po nadaniu uprawnień | Implementacja w Androidzie |
| LoRa / Meshtastic | Wymiana kompaktowych paczek przez radio | Format przygotowany; integracja sprzętowa do wdrożenia |

RAZ1 zachowuje identyfikatory rekordów i pozwala importować dane bez ponownego zliczania tych samych wydań. Import SMS nie aktualizuje świeżości synchronizacji HTTPS, dlatego nie odblokowuje automatycznie drogich zasobów.

Według pomiarów opisanych w [dokumentacji RAZ1](lora/README.md), paczka z jednym rekordem ma **47 B**, a każdy kolejny rekord dodaje **34 B**. Dla porównania przykładowe żądanie JSON z jednym wydaniem ma 233 B bez nagłówków HTTP. Są to wielkości różnych formatów przesyłania, a nie pomiar całego ruchu HTTPS. Jeden SMS mieści około trzech wydań.

## Technologie i struktura projektu

| Warstwa | Technologie |
| --- | --- |
| Aplikacja punktu | Kotlin, Compose Multiplatform, Ktor, JMRTD, NFC, lokalne pliki JSON |
| Serwer | Python, FastAPI, Uvicorn, SQLite, `cryptography` |
| Panel | HTML, CSS, JavaScript |
| Wspólne formaty | HMAC-SHA256, UUID, RAZ1, RSA-OAEP/SHA-256 |
| Testowanie | pytest, Kotlin Test, Python unittest, wspólne wektory testowe |

```text
RAZ/
├── android/              # aplikacja punktu, fork weryfikatora EUDI
├── server/
│   ├── app.py            # synchronizacja, stan, decyzje i reset
│   ├── ops.py            # szyfrogramy, odkrywanie tożsamości i audyt
│   ├── make_codes.py     # generator kodów punktów
│   ├── setup_ops.py      # konfigurator kluczy OPS
│   ├── demo.sh           # izolowana demonstracja synchronizacji
│   ├── ops_demo.py       # demonstracja integracji OPS
│   └── static/           # panel koordynatora
├── shared/               # konfiguracja akcji, odcisk i wektory testowe
├── lora/                 # kodek RAZ1, pomiary, testy i dokumentacja
├── docs/                 # materiały demo i pitch
└── dokumentacja_tech.txt # opis techniczny projektu
```

## Uruchomienie lokalne

### 1. Backend

Wymagania: Python 3.11+ (ze względu na zależności testowe), `pip`; dla skryptu demo także powłoka POSIX i `curl`.

```bash
git clone https://github.com/OKKJ-BEST-Hackathon-2026/RAZ.git
cd RAZ/server
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python make_codes.py
```

Na Windows użyj `.venv\Scripts\Activate.ps1` w PowerShell zamiast `source`. Generator wypisuje indywidualne kody punktów i zapisuje ich skróty w `server/point_codes.json`. Nie udostępniaj kodów w repozytorium. Ponowne generowanie wymaga świadomej rotacji (`--force`) i restartu serwera.

```bash
python -m uvicorn app:app --host 127.0.0.1 --port 8000 --ws none
```

- Panel koordynatora: [http://127.0.0.1:8000/](http://127.0.0.1:8000/)
- Swagger UI: [http://127.0.0.1:8000/docs](http://127.0.0.1:8000/docs)
- Stan ewidencji: [http://127.0.0.1:8000/api/v1/state](http://127.0.0.1:8000/api/v1/state)

Do testów na telefonach użyj skonfigurowanego adresu HTTPS serwera. Na VPS wystawiaj backend za reverse proxy z TLS i kontrolą dostępu do panelu i API koordynatora; Uvicorn może pozostać na `127.0.0.1`.

### 2. Integracja OPS

Jeśli para kluczy nie została jeszcze skonfigurowana, uruchom w katalogu `server/`:

```bash
python setup_ops.py
```

Skrypt zapisuje prywatny klucz RSA-2048 poza repozytorium (domyślnie `~/.config/raz/ops_private.pem`) oraz klucz publiczny w `shared/action.json`. Jeżeli plik konfiguracyjny zawiera już klucz publiczny, potrzebny jest odpowiadający mu klucz prywatny — nie generuj nowej pary bez uzgodnionej rotacji. Ścieżkę klucza prywatnego można ustawić przez `RAZ_OPS_KEY`.

### 3. Android

Zainstaluj Android Studio i przygotuj środowisko zgodnie z [instrukcją projektu bazowego](android/README.md) (JDK 17 i właściwe Android SDK). Przed kompilacją upewnij się, że obie kopie konfiguracji akcji są identyczne.

Z katalogu głównego repozytorium:

```bash
cp shared/action.json android/verifierApp/src/commonMain/composeResources/files/aid/action.json
cd android
./gradlew :androidVerifierApp:assembleDevDebug
```

Na Windows użyj `gradlew.bat`. Zainstaluj wariant Dev Debug na telefonie, wybierz punkt pomocy, wprowadź jego indywidualny kod i ustaw adres serwera. Aktywacja bez internetu może pozostać niepotwierdzona do pierwszej udanej synchronizacji.

### 4. Konfiguracja wdrożenia

| Zmienna | Znaczenie |
| --- | --- |
| `RAZ_DB_PATH` | Alternatywna ścieżka SQLite; domyślnie `server/raz.db` |
| `RAZ_CODES_PATH` | Alternatywna ścieżka pliku skrótów kodów punktów |
| `RAZ_OPS_KEY` | Ścieżka prywatnego klucza OPS |
| `RAZ_ADMIN_TOKEN` | Niezależny sekret administratora do resetu demo |
| `RAZ_ALLOW_RESET` | `1` włącza możliwość resetu; domyślnie wyłączony |
| `RAZ_LEGACY_TOKEN` | Opcjonalna zgodność ze starym klientem; pozostaw nieustawiony w normalnym wdrożeniu |

## API

| Metoda | Endpoint | Funkcja |
| --- | --- | --- |
| POST | `/api/v1/sync` | Synchronizacja punktu z kodem Bearer |
| GET | `/api/v1/config` | Jawna część konfiguracji akcji |
| GET | `/api/v1/state` | Wydania, świeżość synchronizacji i flagi |
| POST | `/api/v1/decision` | Zapis decyzji koordynatora |
| GET | `/api/v1/ops/status` | Dostępność mechanizmu OPS |
| POST | `/api/v1/ops/reveal` | Odkrycie tożsamości dla aktywnej flagi |
| GET | `/api/v1/ops/audit` | Dziennik audytu OPS |
| POST | `/api/v1/reset` | Chroniony reset bazy demonstracyjnej |

Dokładny format żądań i odpowiedzi jest dostępny w Swagger UI. Endpointy koordynatora i OPS wymagają ochrony na poziomie wdrożenia, np. reverse proxy.

## Bezpieczeństwo i prywatność

- **Pseudonimizacja:** odcisk nie zawiera jawnego nazwiska ani daty urodzenia. Nie jest jednak anonimizacją, a wspólne dane identyfikacyjne nie gwarantują unikatowej tożsamości.
- **Autoryzacja punktu:** indywidualny kod powiązany z punktem; serwer przechowuje skrót SHA-256 i waliduje przynależność przesyłanych rekordów.
- **Idempotencja:** ponowne przesłanie identycznego UUID nie tworzy duplikatu; sprzeczna treść dla tego samego identyfikatora powoduje HTTP 409.
- **OPS:** szyfrogramy RSA-OAEP z SHA-256 są przechowywane oddzielnie i nie trafiają do innych punktów. Odkrycie wymaga aktywnej flagi, operatora i powodu; serwer zapisuje audyt obsłużonych operacji i odmów bez flagi.
- **Reset:** domyślnie wyłączony; wymaga osobnego tokena administratora, nagłówka `X-RAZ-Confirm-Reset: reset` oraz świadomego włączenia. Tworzy kopię bazy i zachowuje audyt.

**RAZ jest prototypem hackathonowym.** Konfiguracja demonstracyjna, w tym współdzielony klucz HMAC, nie jest gotowym modelem bezpieczeństwa produkcyjnego. Przed rzeczywistym użyciem należy wdrożyć kontrolę ról i uwierzytelnianie operatorów OPS, pełny audyt również błędnych prób, zarządzanie i rotację kluczy, retencję danych, podstawę prawną przetwarzania oraz zweryfikować bezpieczeństwo kanału SMS/RAZ1. Zaszyfrowane dane nadal są danymi osobowymi.

## Testy

```bash
# Z katalogu głównego repozytorium, z aktywnym środowiskiem Python:
(cd server && python -m pytest -v)
python -m unittest lora/test_compact.py -v

# Testy aplikacji Android:
(cd android && ./gradlew :verifierApp:testAndroidHostTest)
```

Testy obejmują m.in. decyzje lokalne, normalizację danych, idempotencję synchronizacji, kody punktów, szyfrowanie OPS i zgodność paczek RAZ1 między Pythonem a Kotlinem.

### Demo bez telefonu

Z katalogu głównego repozytorium, w powłoce POSIX, ustaw `RAZ_CODE_A` i `RAZ_CODE_B` na kody wygenerowane dla punktów (nie zapisuj ich w repozytorium), a następnie uruchom:

```bash
sh server/demo.sh
```

Domyślnie skrypt uruchamia odizolowany serwer z tymczasową bazą. Nie resetuje bazy używanej przez telefony. Demonstrację OPS wykonuj na przeznaczonej do testów instancji z dopasowaną parą kluczy, używając `python server/ops_demo.py wyslij` i kodów obu punktów.

## Ograniczenia prototypu

- Decyzje offline zależą od danych dostępnych lokalnie; równoległe wydania przed synchronizacją mogą zostać wykryte dopiero później.
- Synchronizacja zwraca rekordy innych punktów, dlatego wiele telefonów z tym samym identyfikatorem punktu nie otrzymuje pełnej wspólnej historii. W demonstracji używaj odrębnych punktów.
- Synchronizacja HTTPS odbywa się głównie na żądanie; automatyczna wymiana SMS ma ograniczenia sieci i harmonogramu Androida.
- Panel może przełączyć się na oznaczone dane testowe przy braku serwera. Podczas testów sprawdzaj wskaźnik połączenia.
- LoRa wymaga sprzętu i dalszej integracji; format RAZ1 jest już przygotowany.

## Dokumentacja i licencja

- [Dokumentacja techniczna](dokumentacja_tech.txt)
- [RAZ1 — format, testy i pomiary](lora/README.md)
- [Integracja SMS / LoRa w aplikacji](lora/WPIECIE.md)
- [Projekt bazowy Android](android/README.md)

Aplikacja bazuje na otwartoźródłowym [EUDI App Multiplatform Verifier UI](https://github.com/eu-digital-identity-wallet/eudi-app-multiplatform-verifier-ui). Licencja komponentu bazowego: [EUPL 1.2](android/LICENSE.txt); zob. także [NOTICE](android/NOTICE.txt).

---

**RAZ · BEST BHL 2026**  
Wspólna ewidencja. Lokalna decyzja. Lepsza koordynacja pomocy.
