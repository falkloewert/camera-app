<!-- Verknüpfe das zugehörige Issue, z. B. Closes #12 -->
Closes #

## Zusammenfassung
- 

## Ausgeführte Checks & Beweise
- [ ] `./scripts/check.sh` lokal grün (`assembleDebug` + `testDebugUnitTest` + `lintDebug`)
- [ ] Unit-Tests für neue/geänderte Logik ergänzt (falls anwendbar)
- [ ] `.agents/skills/test-camera-app.md` / `scripts/emulator-smoke.sh` aktualisiert (falls neue UI/Modi)
- [ ] GitHub Actions CI grün (`camera-app-v2-debug-apk` gebaut)
- [ ] UI-Evidence-Artifact geprüft (falls App-Code geändert: `ui-evidence-bundle`)

## Nicht bewiesen (am Pixel 9 Pro prüfen)
<!-- Pflicht bei App-Code. Was zeigen Unit-Tests und Emulator NICHT? Quelle: docs/testing-boundaries.md, Stufe 3.
     Konkret: welche Geräteeigenschaft, welcher Prüfschritt. Keine Floskeln wie "Kamera nicht getestet".
     Reiner Infra-/Test-/Doku-PR: "Nichts, kein App-Verhalten geändert." -->
| Nicht bewiesen | Prüfschritt am Pixel (max. 3 Zeilen) |
|---|---|
| | |

Test-App: `scripts/testapp bereit <pr>` (eigene App am Pixel, Karte in Falks Testliste). APK auch als CI-Artifact `camera-app-v2-debug-apk`.
