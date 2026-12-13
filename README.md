# camera-app

Android-Kamera-App im klaren Material-3-Look (dunkel, neutral Schwarz-Weiß) — aktuell im Übergang vom Open-Camera-Fork (`:app`, Java) zum eigenen modularen **Kotlin / Jetpack-Compose / CameraX 1.6 / Media3 + Rust-Stitching-Neubau** (Beschluss 2026-11-21, Option C → B).

- **Primäres Testgerät:** Google Pixel 9 Pro (Android 17 / API 37)
- **Zielrichtung ab Neubau:** **Public-Ready** (`minSdk = 31`, dynamische Capability-Discovery, 100 % eigener Code & Assets)
- **Geplante Kern-Features:** Vollauflösungs-Panorama & 360°-Photo-Sphere (Immich-kompatibel, Rust-Kern), Filmchen-Clip-Tagebuch (Media3), Dual-Kamera mit unabhängigem Zoom, Zeitraffer/Zeitlupe und Pro-Steuerung

## Dokumentation (Single Source of Truth)

| Datei | Inhalt |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | Aktuelle Produkt-Spec, offene Features & Roadmap |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Verbindliche Modul- & Schnittstellen-Landkarte (Kotlin + Rust-Kern) |
| [`docs/DESIGN-SYSTEM.md`](docs/DESIGN-SYSTEM.md) | Konsolidierte UI-Spezifikation (Farben, dp-Maße, Drehmodell, Roboto Flex, Branding) |
| [`docs/ARCHITECTURE-AUDIT.md`](docs/ARCHITECTURE-AUDIT.md) | Bestands-Scan & Grundsatzentscheidung (2026-11-21) |
| [`docs/testing-boundaries.md`](docs/testing-boundaries.md) | Prüf- & Beweis-Schichten (Docker/CI, Emulator, Pixel 9 Pro) |
| [`docs/changelog.md`](docs/changelog.md) | Schlankes Änderungsprotokoll ab 2026-11-21 |

Visuelle Pixel-Referenzbilder liegen in [`docs/design-reference/`](docs/design-reference/), historische Protokolle und alte Kickoffs in [`docs/archive/`](docs/archive/). Arbeitsregeln für KI-Agenten stehen in [`AGENTS.md`](AGENTS.md).

## Entwickler-Bereich & Agenten-Steuerung (`:app-v2`)

In der App oben rechts auf **?** tippen, dann **7-mal auf „Version“**: der Bereich **Entwickler** erscheint. Dort schaltet **Agenten-Steuerung** die adb-Fernbedienung für Coding-Agenten ein (Befehle, Status als JSON, Sicherheit: [`docs/agent-steuerung.md`](docs/agent-steuerung.md)).

## Bauen & Prüfen

```bash
./scripts/check.sh
```

Führt lokal oder automatisch in der Docker-Sandbox (JDK 17 + Android SDK 36) `assembleDebug`, `testDebugUnitTest` und `lintDebug` für `:app` und `:spike` aus.

## Lizenz-Hinweis

Das noch enthaltene Legacy-Modul `:app` basiert auf [Open Camera](https://opencamera.org.uk/) und steht unter der **GNU General Public License v3** (siehe [`gpl-3.0.txt`](gpl-3.0.txt)). Neue Module ab dem Hardware-Spike (`:spike`) und dem v2-Neubau bestehen zu 100 % aus eigenem Code und sauber lizenzierten Bibliotheken/Assets (u. a. Material Symbols Apache-2.0, Roboto Flex OFL).
