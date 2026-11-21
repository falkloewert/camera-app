# Änderungsprotokoll (`camera-app` ab 2026-11-21)

> Kurzes Fakten-Protokoll ab Neustart/Architektur-Beschluss (≤ 10 Zeilen je Eintrag).
> Vollständige Open-Camera-Fork-Historie (2026-08-27 bis 2026-10-11, 872 Zeilen): [`docs/archive/changelog-opencamera-2026.md`](archive/changelog-opencamera-2026.md).

## Einträge

- **2026-11-21 (Architektur-Audit & Grundsatzbeschluss, PR #19, Refs #18):**
  Bestands-Scan des Open-Camera-Forks (`docs/ARCHITECTURE-AUDIT.md`) und Grundsatzbeschluss **Option C → B**: kurzer Hardware-Spike am Pixel 9 Pro, danach sauberer modularer Neubau als Hybrid-Stack (**Kotlin + Jetpack Compose + CameraX 1.6 + Media3** + **Rust-Stitching-Kern**). Neues strategisches Ziel **Public-Ready** (`minSdk = 31`, Capability-Discovery, 100 % eigener Code/Assets), Autonomie-Regel in `AGENTS.md` und Branding-Richtung (Salbei-Blenden-Icon, Arbeitsname „Falks Kamera“, Issue #16) verankert.

- **2026-11-21 (Hardware-Machbarkeits-Spike, PR #21, Refs #20):**
  Isoliertes Gradle-Modul `:spike` (`de.falkloewert.cameraapp.spike`, Kotlin + Compose + CameraX 1.6.2, `minSdk 31`, 0 Lint-Errors) gebaut und gemergt: dynamische Capability-Discovery, CameraX Extensions + Ultra HDR, `ConcurrentCamera` mit unabhängigem Zoom, `Camera2Interop` Pro-Kontrollen + 120/240 fps High-Speed sowie synthetischer Immich-360°-GPano-XMP-Export. Praxistest am Pixel 9 Pro steht noch aus.

- **2026-11-21 (Doku-Single-Source-of-Truth & Aufräumung, Issue #22):**
  `docs/` auf 6 schlanke Wahrheits-Dateien konsolidiert (`SPEC.md`, `ARCHITECTURE.md`, `DESIGN-SYSTEM.md`, `ARCHITECTURE-AUDIT.md`, `testing-boundaries.md`, `changelog.md`) plus 4 Kern-Referenz-PNGs in `docs/design-reference/`. Alle 33 alten Kickoffs, Reviews, Council-Notizen, alte Einzel-Specs/App-Screenshots und die 872-Zeilen-Historie nach `docs/archive/` verschoben; 32 ungenutzte Open-Camera-Hilfedateien unter `_docs/` entfernt; Verweise in `AGENTS.md`, `CLAUDE.md`, `README.md` und `.graphifyignore` aktualisiert.
