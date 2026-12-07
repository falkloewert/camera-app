# Prüf- & Beweis-Schichten (`camera-app`)

Damit Änderungen zuverlässig und kontingentschonend geprüft werden, trennt die Factory klar in **drei Stufen**:

## 1. Schnelle Deterministik (Docker & GitHub Actions CI, ~1 Min., 0 KI-Tokens)

Ausführung: `./scripts/check.sh` (lokal im Docker-Container) sowie `.github/workflows/ci.yml` bei jedem Pull Request.

- **Compile & Packaging:** `./gradlew assembleDebug` (erzeugt direkt die installierbare Debug-APK)
- **JVM-Unit-Tests:** `./gradlew testDebugUnitTest`
  - Hardware-unabhängige Logik: Auflösungs- & Video-Auswahl, Fokus-Bracketing, Weißabgleich-Umrechnung, Speicherpfade, Panorama-Sample-Size & GPano-XMP-Metadaten (`UnitTest.java`, `PanoramaLogicTest.java`)
- **Android Lint:** `./gradlew lintDebug` (Baseline und Trend-Beobachtung)

## 2. Emulator-Rundgang im Headless-Emulator (GitHub Actions, ~3–5 Min., 0 KI-Tokens)

Ausführung: `.github/workflows/ui-evidence.yml` + `scripts/emulator-smoke.sh` (mit emulierter Front-/Rückkamera).

- Installiert `:app-v2` (`de.falkloewert.cameraapp.v2`) mit automatisch erteilten Laufzeitrechten, läuft bei PRs auf `app-v2/**`, `core-camera/**`, `core-ui/**`.
- Prüft absturzfreien Ablauf (`pidof` nach jedem Schritt + `logcat` ohne `FATAL EXCEPTION` der App).
- Bedient die Kern-Knöpfe über content-desc: Foto (Datei muss entstehen), Video Start/Stopp (Datei muss entstehen), Kamerawechsel, Moduswechsel (Zeitraffer).
- Speichert **PNG-Screenshots**, ein **MP4-Screenrecord-Video**, UI-Hierarchie-Dumps und Logcat als Artifact `ui-evidence-bundle`.
- Allgemeiner Absturz-Check, für jeden PR derselbe Ablauf und ohne Dual-Kamera: kein Beweis für den Inhalt eines PRs. Den liefert der Gerätetest (Abschnitt 3).

## 3. Finale Hardware-Abnahme am Pixel 9 Pro (Mensch – bewusste Eskalation)

Was Unit-Tests und Emulator (CI-Smoke, Abnahme-Rundgang `scripts/acceptance/`) nicht beweisen. Aus dieser Liste füllt jeder App-PR den Abschnitt **„Nicht bewiesen“** der PR-Vorlage:

- **Physische Linsen & Zoom-Optik:** Ultraweitwinkel, Hauptlinse, 5× Tele, Makro; welches Objektiv bei welcher Zoom-Stufe wirklich aktiv ist (Emulator kennt kein Tele, das Pixel wechselt erst nach ~2 s und bleibt bei wenig Licht oft auf dem Hauptsensor).
- **Licht:** Auto-Nacht (Lichtsensor, Nacht-Extension), Blitz, Taschenlampe, Ultra HDR; Belichtung und Weißabgleich bei echtem Licht.
- **High-Speed & Dual-Kamera:** Zeitlupe 120/240 fps (tatsächliche Aufnahme-fps), Concurrent Camera.
- **Reale Bildqualität & Leistung:** Schärfe, Fokus-Verhalten, Rauschen, Speicher bei 50 MP / vollem Panorama-Schwenk, Wärme.
- **Bedienung am echten Display:** Haptik, Gesten, Dreh-/Schwenk-Führung, Lesbarkeit draußen.

Teile davon misst die Hardware-Matrix der großen Abnahme (`.agents/skills/test-camera-app.md` §5). Für den Handtest liefert jeder grüne PR die Debug-APK im Artifact `camera-app-v2-debug-apk` (Neubau) bzw. `camera-app-debug-apk` (Alt-App).
