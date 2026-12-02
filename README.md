# HibiscusC24 – C24 Bank Sync-Plugin für Hibiscus

Eigenständiges Jameica/Hibiscus-Plugin für den **Umsatz- und Saldoabruf** bei der **C24 Bank** (`https://banking.c24.de`) über Playwright.

> Dieses Projekt orientiert sich in Architektur und Jameica/Hibiscus-Anbindung stark an [SyncusGnampfus](https://github.com/gnampf1/SyncusGnampfus) – vielen Dank an gnampf1 für die hervorragende Vorlage!
>
> **Vibe-Coding-Info:** Das komplette Plugin (inkl. Maven-Build-Setup, QR-Login-Flow, Angular-SPA-Navigation, Saldo- & Umsatz-Scraping sowie Duplikatsprüfung) wurde am 02.12.2026 in rund **40 Minuten** (22:26 – 23:06 Uhr) mit **Antigravity** vibe-gecoded.

---

## Was man braucht (Voraussetzungen)

### Zur Nutzung in Jameica / Hibiscus
- **Jameica** `2.10.0+`
- **Hibiscus** `2.10.0+`
- Die beiden Jameica-Bibliotheks-Plugins:
  - **`Playwright`** (`1.50.0+`)
  - **`org.json`** (`20190722+`)

Tipp zur Installation der Bibliotheks-Plugins (wie bei [SyncusGnampfus](https://github.com/gnampf1/SyncusGnampfus)):
In Jameica unter **Datei → Einstellungen → Plugins → Repositories bearbeiten** das Repository `https://www.gnampf.cyou/hibiscus` hinzufügen und darüber `Playwright` sowie `org.json` installieren.

### Zum Selbst-Bauen (Linux / Arch Linux)
- **Java JDK 17+** (`javac`)
- **Maven** (`mvn`)
- **`curl`**, **`unzip`** und **`zip`** (für das Hilfsskript `scripts/fetch-deps.sh` und das Paketieren)

---

## Installation & Download

Du kannst das Plugin entweder fertig aus den **GitHub Releases** herunterladen oder selbst bauen:

- **Fertiges Paket (empfohlen):** Das aktuelle `HibiscusC24.zip` vom [letzten GitHub-Release](https://github.com/cinatic/SyncusGnampfusCehTwentyFortus/releases/latest) ([Repository](https://github.com/cinatic/SyncusGnampfusCehTwentyFortus)) herunterladen und in Jameica über **Datei → Einstellungen → Plugins → Neues Plugin installieren…** einspielen. Danach Jameica neu starten.
- **Selbst bauen:** Anleitung weiter unten unter *Build & Installation*.

---

## Einrichtung in Hibiscus

1. In Hibiscus auf **Konten → Konto manuell anlegen** gehen. **Keinen** Haken bei *Offline-Konto* setzen!
2. **BLZ:** `10010123` (C24 Bank GmbH) eintragen.
3. **IBAN** und **Kontonummer** (die letzten 10 Ziffern der IBAN) sowie einen Kontonamen eintragen.
4. Unter **Zugangsweg** **`C24 Bank`** auswählen und speichern.

### Ablauf beim Abruf
- **Kein Passwort in Hibiscus nötig:** Beim Start der Synchronisation öffnet das Plugin ein sichtbares Browserfenster auf `https://banking.c24.de`.
- **QR-Code & App-PIN:** Den QR-Code in der C24-App scannen und die 6-stellige PIN im Browser eingeben.
- **Automatischer Abruf:** Sobald das Dashboard geladen ist, klickt das Plugin auf das Konto, liest den aktuellen **Saldo** und die **Umsätze** (inkl. Infinite-Scroll-Nachladen) aus und speichert sie in Hibiscus.
- **Keine Doppeleinträge:** Jeder Umsatz wird anhand der eindeutigen C24-Transaktions-ID (`href`-ID) geprüft, sodass mehrfaches Synchronisieren keine Duplikate erzeugt.

---

## Build & Installation

### 1. Compile-Abhängigkeiten holen & bauen
```bash
git clone https://github.com/cinatic/SyncusGnampfusCehTwentyFortus.git
cd SyncusGnampfusCehTwentyFortus
chmod +x scripts/fetch-deps.sh
./scripts/fetch-deps.sh
mvn package
```

### 2. Plugin-ZIP für die Erstinstallation erzeugen
```bash
mkdir -p dist/HibiscusC24
cp plugin.xml target/HibiscusC24.jar dist/HibiscusC24/
(cd dist && zip -r HibiscusC24.zip HibiscusC24)
```
Anschließend `dist/HibiscusC24.zip` in Jameica über **Datei → Einstellungen → Plugins → Neues Plugin installieren…** einspielen und Jameica neu starten.

### 3. Schnelles Update bei Weiterentwicklung
Sobald das Plugin einmal installiert ist, reicht es, das neu gebaute JAR direkt in das Jameica-Plugin-Verzeichnis zu kopieren:
```bash
mvn package && cp target/HibiscusC24.jar ~/.jameica/plugins/HibiscusC24/
```
Danach Jameica einmal neu starten.

---

## Projektstruktur
- `plugin.xml` – Jameica-Plugin-Deskriptor und Abhängigkeiten (`hibiscus`, `Playwright`, `org.json`)
- `src/main/java/de/c24/hibiscus/Plugin.java` – Plugin-Einstiegspunkt
- `src/main/java/de/c24/hibiscus/C24SynchronizeBackend.java` – Hibiscus-SynchronizeBackend (`C24 Bank`)
- `src/main/java/de/c24/hibiscus/C24SynchronizeJobProviderKontoauszug.java` – Job-Provider für BLZ `10010123`
- `src/main/java/de/c24/hibiscus/C24SynchronizeJobKontoauszug.java` – Playwright-Steuerung, QR-Login, Saldo- & Umsatz-Scraping sowie Duplikatsprüfung
- `scripts/fetch-deps.sh` – Lädt Jameica- und Hibiscus-Jars zum Kompilieren nach `lib/`
