# camera-app

Android-Kamera-App im klaren Material-3-Look (dunkel, neutral Schwarz-Weiß): eigener modularer **Kotlin / Jetpack-Compose / CameraX 1.7 / Media3 + Rust-Stitching-Neubau** (`:app-v2`, Beschluss 2026-11-21, Option C → B). Der frühere Open-Camera-Fork (`:app`, Java) ist seit #262 entfernt; sein Stand liegt im Git-Tag `v1-opencamera-archive` und in der Git-Historie.

- **Primäres Testgerät:** Google Pixel 9 Pro (Android 17 / API 37)
- **Zielrichtung ab Neubau:** **Public-Ready** (`minSdk = 31`, dynamische Capability-Discovery, 100 % eigener Code & Assets)
- **Geplante Kern-Features:** Vollauflösungs-Panorama & 360°-Photo-Sphere (Immich-kompatibel, Rust-Kern), Filmchen-Clip-Tagebuch (Media3), Dual-Kamera mit unabhängigem Zoom, Zeitraffer/Zeitlupe und Pro-Steuerung

## Dokumentation (Single Source of Truth)

| Datei | Inhalt |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | Aktuelle Produkt-Spec, offene Features & Roadmap |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Verbindliche Modul- & Schnittstellen-Landkarte (Kotlin + Rust-Kern) |
| [`docs/UI-REGELN.md`](docs/UI-REGELN.md) | Bedien- und Design-Regeln auf einer Seite: wohin kommt Neues, welches Element, wie sieht es aus |
| [`docs/DESIGN-SYSTEM.md`](docs/DESIGN-SYSTEM.md) | Konsolidierte UI-Spezifikation (Farben, dp-Maße, Drehmodell, Roboto Flex, Branding) |
| [`docs/ARCHITECTURE-AUDIT.md`](docs/ARCHITECTURE-AUDIT.md) | Bestands-Scan & Grundsatzentscheidung (2026-11-21) |
| [`docs/testing-boundaries.md`](docs/testing-boundaries.md) | Prüf- & Beweis-Schichten (Docker/CI, Emulator, Pixel 9 Pro) |
| [`docs/changelog.md`](docs/changelog.md) | Schlankes Änderungsprotokoll ab 2026-11-21 |

Visuelle Pixel-Referenzbilder liegen in [`docs/design-reference/`](docs/design-reference/), historische Protokolle und alte Kickoffs in [`docs/archive/`](docs/archive/). Arbeitsregeln für KI-Agenten stehen in [`AGENTS.md`](AGENTS.md).

## Entwickler-Bereich & Agenten-Steuerung (`:app-v2`)

In der App oben rechts auf **?** tippen, dann **7-mal auf „Version“**: der Bereich **Entwickler** erscheint. Dort schaltet **Agenten-Steuerung** die adb-Fernbedienung für Coding-Agenten ein (Befehle, Status als JSON, Sicherheit: [`docs/agent-steuerung.md`](docs/agent-steuerung.md)).

## Bauen & Prüfen

Für `:app-v2` auf dem Build-Rechner einmal Rust (ab 1.88, mit `rustup`) und die Android-Ziele über `./scripts/setup-panorama.sh` einrichten. Gradle nutzt Android NDK 29.0.14206865 und CMake 3.22.1. Von docker01 aus nur `./scripts/pc-check.sh <branch>` für den gepushten Branch verwenden. Auf dem Build-Rechner gilt

```bash
./scripts/check.sh
```

Führt lokal oder automatisch in der Docker-Sandbox (JDK 17 + Android SDK 36) `assembleDebug`, `testDebugUnitTest` und `lintDebug` für alle Module aus.

## Lizenz

Der eigene Code (alle Module, also `:app-v2`, `:core-*`, `:feature-*`, `:spike`, `rust/`) steht unter der **[PolyForm Noncommercial License 1.0.0](LICENSE.md)**: frei für private, nicht-kommerzielle Projekte, Forschung, Lehre und gemeinnützige Zwecke. **Kommerzielle Nutzung nur mit eigener Lizenz von Falk Loewert, auf Anfrage** (Issue oder GitHub-Profil).

Required Notice: Copyright Falk Loewert (https://github.com/falkloewert/camera-app)

Beiträge: Mit einem Pull Request erklärst du dich einverstanden, dass dein Beitrag unter dieser Lizenz steht und Falk Loewert ihn zusätzlich unter anderen Bedingungen lizenzieren darf (auch kommerziell oder später als Open Source).

Fremde Bibliotheken und Assets behalten ihre Lizenzen (u. a. AndroidX und Material Symbols Apache-2.0, Roboto Flex OFL). Der frühere Fork `:app` basiert auf [Open Camera](https://opencamera.org.uk/) und bleibt im Tag `v1-opencamera-archive` und in der Git-Historie unter der GNU General Public License v3 (Lizenztext dort als `gpl-3.0.txt`).
