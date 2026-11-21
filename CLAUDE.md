# camera-app — Regeln für KI-Agenten

> **Maßgebliche Hauptdatei:** [`AGENTS.md`](AGENTS.md) (gilt für Claude, Gemini/Antigravity, Codex und alle weiteren Coding-Agenten).
> Die alte PM-/Kickoff-Arbeitsweise (direkt auf `master` pushen, Verbot von Subagenten aus 2026-09-14) wurde am **2026-11-21** durch den autonomen **Software-Factory-Workflow** abgelöst.

## Kurzfassung (Details in `AGENTS.md` & `.agents/skills/test-camera-app.md`)

- **Autonom über Branches & PRs:** Pro GitHub-Issue eigener Branch/Worktree, nie direkt auf `master` pushen bei autonomen Läufen, Commits immer mit expliziten Dateipfaden (`git commit -m "…" -- <Dateien>`).
- **Pflicht-Check vor PR:** `./scripts/check.sh` (`assembleDebug` + `testDebugUnitTest` + `lintDebug` in Docker/lokal) muss grün sein.
- **Beweise & Selbstpflege:** Hardware-unabhängige Logik mit JVM-Unit-Tests absichern; bei neuen UI-Flows `.agents/skills/test-camera-app.md` mitpflegen.
- **Abo-Kontingent schonen:** Keine Pay-per-Token-API; Standard-Modell zuerst, gezielt lesen, kurze Antworten, deterministische Checks über Docker/CI laufen lassen.
- **App-Package:** Immer `de.falkloewert.cameraapp` (`net.sourceforge.opencamera.MainActivity`) — nie Upstream `net.sourceforge.opencamera`.
- **Produkt-Spec:** `docs/SPEC.md` · **Testgrenzen:** `docs/testing-boundaries.md` · **Historie:** `docs/changelog.md`.
