# Prüf- & Beweis-Schichten (`camera-app`)

Damit Änderungen zuverlässig und kontingentschonend geprüft werden, trennt die Factory klar in **drei Stufen**:

## 1. Schnelle Deterministik (Docker & GitHub Actions CI, ~1 Min., 0 KI-Tokens)

Ausführung: `./scripts/pc-check.sh <branch>` auf dem Zorin-PC (führt dort `scripts/check.sh` aus; nie auf docker01) sowie `.github/workflows/ci.yml` bei jedem Pull Request (reine Doku-PRs überspringen den Build).

- **Compile & Packaging:** `./gradlew assembleDebug` (erzeugt direkt die installierbare Debug-APK)
- **JVM-Unit-Tests:** `./gradlew testDebugUnitTest`
  - Hardware-unabhängige Logik je Modul (`<Modul>/src/test/`), z. B. Bedien-Landkarte, Kamera-Zustand, Filmchen-Modell und GPano-XMP
- **Android Lint:** `./gradlew lintDebug` (0 Errors, `abortOnError true`)

## 2. Emulator-Rundgang im Headless-Emulator (GitHub Actions, ~3–5 Min., 0 KI-Tokens)

Ausführung: `.github/workflows/ui-evidence.yml` + `scripts/emulator-smoke.sh` (mit emulierter Front-/Rückkamera).

- Installiert `:app-v2` als Debug-Build (`de.falkloewert.cameraapp.v2.debug`) mit automatisch erteilten Laufzeitrechten, läuft bei PRs mit Änderungen unter `app-v2/**`, `core-*/**`, `feature-*/**`, `rust/panorama-stitcher/**`, am Smoke-Skript oder am Workflow.
- Prüft absturzfreien Ablauf (`pidof` nach jedem Schritt + `logcat` ohne `FATAL EXCEPTION` der App).
- Bedient die Kern-Knöpfe über content-desc: Foto (Datei muss entstehen), Video Start/Stopp (Datei muss entstehen), Kamerawechsel, Moduswechsel (Zeitraffer).
- Speichert **PNG-Screenshots**, ein **MP4-Screenrecord-Video**, UI-Hierarchie-Dumps und Logcat als Artifact `ui-evidence-bundle`.
- Allgemeiner Absturz-Check, für jeden PR derselbe Ablauf und ohne Dual-Kamera: kein Beweis für den Inhalt eines PRs. Den liefert der Gerätetest (Abschnitt 3).

## 3. Finale Hardware-Abnahme am Pixel 9 Pro (Mensch – bewusste Eskalation)

Der [Forschungsbericht zur Live-Zoom-Übersicht am Pixel 9 Pro](forschung/zoom-uebersicht.md) zeigt an einem vollständigen Beispiel, welche Unterschiede erst am Gerät sichtbar werden. Er enthält Messdaten und eine Anleitung zur Wiederholung.

Was Unit-Tests und Emulator (CI-Smoke, Abnahme-Rundgang `scripts/acceptance/`) nicht beweisen. Aus dieser Liste füllt jeder App-PR den Abschnitt **„Nicht bewiesen“** der PR-Vorlage:

- **Physische Linsen & Zoom-Optik:** Ultraweitwinkel, Hauptlinse, 5× Tele, Makro; welches Objektiv bei welcher Zoom-Stufe wirklich aktiv ist (Emulator kennt kein Tele, das Pixel wechselt erst nach ~2 s und bleibt bei wenig Licht oft auf dem Hauptsensor).
- **Licht:** Auto-Nacht (Lichtsensor, Nacht-Extension), Blitz, Taschenlampe, Ultra HDR; Belichtung und Weißabgleich bei echtem Licht.
- **High-Speed & Dual-Kamera:** Zeitlupe 120/240 fps (tatsächliche Aufnahme-fps), Concurrent Camera.
- **Reale Bildqualität & Leistung:** Schärfe, Fokus-Verhalten, Rauschen, Speicher bei 50 MP / vollem Panorama-Schwenk, Wärme.
- **Bedienung am echten Display:** Haptik, Gesten, Dreh-/Schwenk-Führung, Lesbarkeit draußen.
- **Dual-Foto im Abnahme-Rundgang:** `ui-walk.py` tippt nur die Moduswahl, schaltet Dual nie ein; der graue Nacht-Knopf in Dual-Foto (`NIGHT_LOCKED`, #160) wird dort nicht gemessen, nur am Gerät.

## 4. Was je nach Gerät oder fremder App anders läuft

Android ist eines, aber Hersteller und fremde Apps verhalten sich verschieden. Regel: kein Code pro Gerät oder App, sondern ein Weg, der überall trägt (wie Capability-Discovery statt Pixel-Listen). Neue Funktionen an diesen Stellen gegen diese Liste prüfen:

- **Galerie-Apps löschen und holen Dateien auf eigene Art:** Aves und Google Fotos löschen den MediaStore-Eintrag ganz (eigener Ordner `.trash-storage`) statt `IS_TRASHED`, beim Wiederherstellen gibt es einen neuen Eintrag mit neuer URI (gemessen am Pixel 14.12.2026). Darum findet der Abgleich eigene Clips über Ordner und Aufnahmezeit im Dateinamen wieder (`FilmchenReconciler.relinked`, #113), nicht über die URI allein. Benennt eine App beim Wiederherstellen um (anderer Zeitstempel) oder legt sie woanders ab, bleibt der Clip „Clip fehlt“.
- **Medien-Leserechte:** ab Android 14 „nur ausgewählte Fotos“: Clips scheinen zu fehlen, obwohl sie da sind (`MissingClipCause.NEEDS_PERMISSION`).
- **Video-Codecs beim Export:** Media3 nutzt die Hardware-Encoder des Geräts, andere Hersteller haben andere; nur am Pixel geprüft.
- **Akku-Sparen der Hersteller (Samsung, Xiaomi):** beenden Hintergrund-Exporte eher als das Pixel; nicht geprüft.
- **Kamera-Fähigkeiten:** über Capability-Discovery gelöst (`minSdk 31`).

Teile davon misst die Hardware-Matrix der großen Abnahme (`.agents/skills/test-camera-app.md` §5). Für den Handtest liefert jeder grüne PR die Debug-APK im Artifact `camera-app-v2-debug-apk`.
