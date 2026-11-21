# Prüf- & Beweis-Schichten (`camera-app`)

Damit Änderungen zuverlässig und kontingentschonend geprüft werden, trennt die Factory klar in **drei Stufen**:

## 1. Schnelle Deterministik (Docker & GitHub Actions CI, ~1 Min., 0 KI-Tokens)

Ausführung: `./scripts/check.sh` (lokal im Docker-Container) sowie `.github/workflows/ci.yml` bei jedem Pull Request.

- **Compile & Packaging:** `./gradlew assembleDebug` (erzeugt direkt die installierbare Debug-APK)
- **JVM-Unit-Tests:** `./gradlew testDebugUnitTest`
  - Hardware-unabhängige Logik: Auflösungs- & Video-Auswahl, Fokus-Bracketing, Weißabgleich-Umrechnung, Speicherpfade, Panorama-Sample-Size & GPano-XMP-Metadaten (`UnitTest.java`, `PanoramaLogicTest.java`)
- **Android Lint:** `./gradlew lintDebug` (Baseline und Trend-Beobachtung)

## 2. Visuelle UI-Beweise im Headless-Emulator (GitHub Actions, ~3–5 Min., 0 KI-Tokens)

Ausführung: `.github/workflows/ui-evidence.yml` + `scripts/emulator-smoke.sh` (mit emulierter Front-/Rückkamera).

- Installiert `de.falkloewert.cameraapp` mit automatisch erteilten Laufzeitrechten.
- Prüft absturzfreien Start (`pidof` + `logcat` ohne `FATAL EXCEPTION`).
- Öffnet Kern-UI-Elemente (Sucher, Einstellungs-Blatt, Pro-Panel, Panorama-Modus).
- Speichert **PNG-Screenshots**, ein **MP4-Screenrecord-Video**, UI-Hierarchie-Dumps und Logcat als Artifact `ui-evidence-bundle`.

## 3. Finale Hardware-Abnahme am Pixel 9 Pro (Mensch – bewusste Eskalation)

Was kein Emulator zuverlässig abbildet, bleibt als kurzer, gebündelter Test am echten Gerät:

- Echte Kamera-HAL & physische Linsen (Ultraweitwinkel, Hauptlinse, 5× Tele, Makro)
- High-Speed-Video (120/240 fps Zeitlupe) & Concurrent Camera (Dual-Kamera)
- Reale Bildqualität, Fokus-Verhalten, Speicherverbrauch bei 50 MP / vollem Panorama-Schwenk
- Haptik, Gesten und tatsächliche Dreh-/Schwenk-Führung

Für diesen Test liefert jeder grüne PR automatisch die fertige Debug-APK im GitHub-Actions-Artifact `camera-app-debug-apk`.
