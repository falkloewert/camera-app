# camera-app — Regeln für KI-Agenten

> **Maßgebliche Hauptdatei:** [`AGENTS.md`](AGENTS.md) (gilt für Claude, Gemini/Antigravity, Codex und alle weiteren Coding-Agenten).
> Die alte PM-/Kickoff-Arbeitsweise (direkt auf `master` pushen, Verbot von Subagenten aus 2026-09-14) wurde am **2026-11-21** durch den autonomen **Software-Factory-Workflow** abgelöst.

## Kurzfassung (Details in `AGENTS.md` & `.agents/skills/test-camera-app.md`)

- **Autonom über Branches & PRs:** Pro GitHub-Issue eigener Branch/Worktree, nie direkt auf `master` pushen bei autonomen Läufen, Commits immer mit expliziten Dateipfaden (`git commit -m "…" -- <Dateien>`).
- **Technik selbst entscheiden (Falks Regel 2026-11-21):** Architektur, Frameworks, Modulstruktur, CI/Tests und Refactorings entscheiden Agenten eigenständig. Falk nur bei echten Produkt-/Design-Fragen, fehlenden Zugangsdaten oder Pixel-Abnahme fragen – kurz & direkt.
- **Public-Ready ab Neubau:** 100 % eigener Code/Assets (keine GPL-Altlast), `minSdk 31` + Capability-Discovery statt Pixel-Hardcoding.
- **Pflicht-Check vor PR:** `./scripts/pc-check.sh <branch>` auf dem Zorin-PC (`assembleDebug` + `testDebugUnitTest` + `lintDebug`) muss grün sein; nie Gradle auf docker01.
- **Beweise & Selbstpflege:** Hardware-unabhängige Logik mit JVM-Unit-Tests absichern; bei neuen UI-Flows `.agents/skills/test-camera-app.md` mitpflegen.
- **Abo-Kontingent schonen:** Keine Pay-per-Token-API; Standard-Modell zuerst, gezielt lesen, kurze Antworten, deterministische Checks über PC/CI laufen lassen.
- **App-Package:** Alt-App `de.falkloewert.cameraapp` (`net.sourceforge.opencamera.MainActivity`), Neubau `:app-v2` `de.falkloewert.cameraapp.v2` (`.MainActivity`), nie Upstream `net.sourceforge.opencamera`.
- **Single Source of Truth (`docs/`):** [`docs/SPEC.md`](docs/SPEC.md) (Produkt & Roadmap) · [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) (Module & Schnittstellen) · [`docs/DESIGN-SYSTEM.md`](docs/DESIGN-SYSTEM.md) (UI, Farben, dp-Maße) · [`docs/ARCHITECTURE-AUDIT.md`](docs/ARCHITECTURE-AUDIT.md) (Entscheidungsbasis) · [`docs/testing-boundaries.md`](docs/testing-boundaries.md) (Prüfgrenzen) · [`docs/changelog.md`](docs/changelog.md) (Historie ab 2026-11-21; Alt-Historie in `docs/archive/`).

Datenmodell, Begriffe und Regeln: [docs/datenmodell.md](docs/datenmodell.md). Vor neuen Feldern, Schaltern oder globalem Zustand dagegen prüfen.
