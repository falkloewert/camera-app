---
name: test-camera-app
description: Bauen, Unit-Tests, Lint und Headless-Emulator-UI-Beweise für camera-app (de.falkloewert.cameraapp) ausführen und aktuell halten.
---

# Skill: `camera-app` bauen, testen & Beweise erzeugen

> **Selbstpflege-Pflicht:** Wenn du neue Screens, Buttons, Modi oder wichtige Prüf-Logik einbaust, aktualisiere diese Datei (und bei neuen Kern-UI-Flows `scripts/emulator-smoke.sh`) im selben PR.

## 1. Schneller Pflicht-Check (Build + Unit-Tests + Lint)

Ein einziger Befehl – erkennt automatisch lokales Android SDK (API 36) oder startet die reproduzierbare Docker-Sandbox (`camera-app-builder:local`, JDK 17 + Android SDK 36):

```bash
./scripts/check.sh
```

Schnell-Lauf nur für Kompilieren + JVM-Unit-Tests (~15–30 s mit warmem Cache):

```bash
./scripts/check.sh assembleDebug testDebugUnitTest
```

Docker-Image neu bauen (z. B. nach Änderungen an `docker/android-builder.Dockerfile`):

```bash
./scripts/check.sh --rebuild-image
```

### Erwartete Ausgaben
- **Debug-APKs:** `app/build/outputs/apk/debug/app-debug.apk` (und `spike/build/outputs/apk/debug/spike-debug.apk` für den Hardware-Spike `de.falkloewert.cameraapp.spike`)
- **Unit-Test-Ergebnisse:** `app/build/test-results/testDebugUnitTest/TEST-*.xml` und `spike/build/test-results/testDebugUnitTest/TEST-*.xml` (müssen `0 failed, 0 errors` sein)
- **Android Lint:** `app/build/reports/lint-results-debug.html` (keine neuen Errors) und `spike/build/reports/lint-results-debug.html` (**0 Errors**, `abortOnError true`)

## 2. Neue JVM-Unit-Tests schreiben

- Ablage:
  - Legacy-App: `app/src/test/java/net/sourceforge/opencamera/test/`
  - Kotlin/Compose Hardware-Spike: `spike/src/test/java/de/falkloewert/cameraapp/spike/` (`CapabilityModelsTest.kt`, `GpanoXmpInjectorTest.kt`)
- Vorhandene Suites:
  - `UnitTest.java` (Basis- & Kamera-Logik: Formatierung, Video/Panorama-Auflösungen, Hysterese, Weißabgleich, Zoom-Ratios)
  - `PanoramaLogicTest.java` (Panorama Sample-Size-Budget, GPano-XMP-Metadaten horizontal 360° & vertikal 180°)
- **Muster:** Hardware-unabhängige Berechnungen als `public static` (oder package-private static) Hilfsmethoden auslagern und ohne Android-Device-Abhängigkeit testen.
- **Achtung:** `MyDebug.LOG` muss `false` bleiben (Android `Log.d` ist in reinen JVM-Tests nicht gemockt).

## 2b. Rust-Stitching-Kern (`rust/panorama-stitcher/`)

Offline-Check für Formatierung, Clippy-Lints (`-D warnings`) sowie synthetische Panorama-/360°- und FFI-Tests (nutzt lokales `cargo` oder fällt automatisch auf die Docker-Sandbox `camera-app-rust-builder:local` zurück):

```bash
./scripts/check-rust.sh
```

- Läuft in GitHub Actions automatisch über `.github/workflows/rust-ci.yml` bei Änderungen unter `rust/**` oder `scripts/check-rust.sh`.
- Enthält u. a. Tests für horizontales 360°-Panorama mit Naht-Ausgleich, vertikales Panorama (hochkant/unverzerrt), mehrreihige 360°-Sphäre (2:1), Disk-Streaming mit engem RAM-Budget, GPano-XMP-JPEG-Roundtrip und die C-ABI-FFI-Schicht.

## 3. Visueller UI-Beweis (Emulator Smoke-Test)

Lokal (Emulator oder ADB-Gerät; bei mehreren Geräten `ANDROID_SERIAL=<serial>` setzen, auf docker01 z. B. `emulator-5560` aus `scripts/acceptance/emulator.sh start`) oder automatisch in GitHub Actions (`.github/workflows/ui-evidence.yml` bei PRs mit Änderungen unter `app-v2/**`, `core-camera/**`, `core-ui/**`):

```bash
./scripts/emulator-smoke.sh app-v2/build/outputs/apk/debug/app-v2-debug.apk build/ui-evidence
```

Der Lauf prüft **`de.falkloewert.cameraapp.v2`** (`:app-v2`). Knöpfe findet er über content-desc oder Text (Compose, Englisch oder Deutsch), nicht über Resource-IDs:
1. Installation mit automatisch erteilten Berechtigungen (`adb install -r -g`)
2. Absturzfreien Start und jeden Schritt (`pidof`; am Ende kein `FATAL EXCEPTION` mit `Process: de.falkloewert.cameraapp.v2` im `logcat`)
3. Interaktion & Screenshots:
   - `01-viewfinder.png` (Sucher, sobald „Take photo“ da ist)
   - `02-photo-taken.png` (Auslöser; neue Datei in `Pictures/Falks Kamera` ist Pflicht)
   - `03-video-recording.png` (Umschalter „Video“, „Start video recording“)
   - `04-video-stopped.png` („Stop video recording“; neue Datei in `Movies/Falks Kamera` ist Pflicht)
   - `05-camera-switched.png` („Switch camera“)
   - `06-time-lapse-mode.png` (Modus „Time lapse“)
4. Bildschirmvideo `camera-app-smoke.mp4` + UI-Hierarchie-Dumps, alles im Artefakt `ui-evidence-bundle`

Neue Kern-Knöpfe oder umbenannte Beschriftungen: Labels in `scripts/emulator-smoke.sh` mitziehen. Die Alt-App (`:app`) hat keinen Emulator-Lauf mehr.

## 3b. v2-App am Gerät testen (`:app-v2`)

- Package `de.falkloewert.cameraapp.v2`, Activity `.MainActivity` (läuft parallel zur alten App, nie mit `de.falkloewert.cameraapp` verwechseln). APK: `app-v2/build/outputs/apk/debug/app-v2-debug.apk` oder CI-Artefakt `camera-app-v2-debug-apk`.
- Pixel von docker01 aus erreichen: per Tailscale `adb connect 100.106.47.27:5555` (gilt nach einmaligem `adb tcpip 5555` bis zum Neustart des Handys, auch unterwegs). Sonst im Heim-WLAN den WLAN-Debugging-Port suchen (`adb mdns services` oder Portscan 30000–50000 auf die Handy-IP).
- Installieren und starten, Rechte vorab erteilen (überspringt den Dialog):
  ```bash
  adb install -r -g app-v2/build/outputs/apk/debug/app-v2-debug.apk
  adb shell am start -n de.falkloewert.cameraapp.v2/.MainActivity
  ```
- Rechte-Ablauf prüfen: `adb shell pm revoke de.falkloewert.cameraapp.v2 android.permission.CAMERA`, App neu starten (Dialog, dann Erklärseite, nach zweitem „Nicht erlauben“ der Link in die Einstellungen).
- Aufnahmen landen in `Pictures/Falks Kamera` und `Movies/Falks Kamera` (`adb shell ls /sdcard/Pictures/"Falks Kamera"`). Absturzfrei? `adb logcat -d | grep -c "FATAL EXCEPTION"` muss `0` sein.
- Prüfpfad: Foto, Video (Timer läuft, Pause links statt Vorschaubild: Timer steht, Punkt grau, Fortsetzen zählt weiter, Clip ohne Lücke; in der Pause Kamera wechseln, bleibt pausiert; Stopp in der Pause speichert den Clip; Stopp), Zeitlupe, Zeitraffer, Kamerawechsel, Pinch-Zoom und Zoom-Stufen, Vorschaubild tippen (Galerie öffnet), Gerät drehen (Glyphen drehen, Layout bleibt). Screenshot: `adb exec-out screencap -p > /tmp/v2.png`.
- Gesten und Sucher (Issue #41):
  - Statusleiste (Issue #63): auf der Kamera-Seite ausgeblendet (`dumpsys window | grep 'type=statusBars'` zeigt `visible=false`, Screenshot oben nur Schwarzband), Wisch vom oberen Rand (`adb shell input swipe 540 0 540 700 350`) zeigt sie kurz über dem Bild ohne dass Sucher oder Knöpfe wandern, danach wieder weg. Beim Kamerastart und mit Kamera in Benutzung blendet Android sie selbst kurz ein (Datenschutz-Punkt), kein Fehler. Einstellungs- und Filmchen-Blatt: Leiste bleibt aus. Filmchen-Liste und -Editor, Berechtigungs-Seite: Leiste sichtbar, zurück in der Kamera wieder weg. Vorsicht Emulator: `adb` ist auf docker01 eine Hülle, die immer das Pixel nimmt; für den Emulator immer `adb -s emulator-5560` (`ANDROID_SERIAL` wird ignoriert).
  - Zoom-Pille (Issue #63): eine halbtransparente Kapsel, je Stufe eine 48-dp-Zelle (Kennung `ZOOM`, Zellen `Zoom 1×` usw. je mit Rahmen mindestens 48 dp breit und hoch, im `uiautomator dump` prüfen, keine Überlappung), aktive Stufe weißer Kreis mit `×`, Tippen auf eine andere Stufe wechselt den Kreis. Der Emulator meldet nur eine Kamera mit zwei Stufen (`1×`, `2`), mehr Stufen nur am Pixel oder mit einem Demo-Build, der die Zoom-Spanne in `ZoomStops.chips` fest setzt.
  - Sucher-Form: Foto 3:4 oben unter dem (ausgeblendeten) Statusleisten-Platz, Bedienelemente darunter auf Schwarz; Video und Zeitlupe 9:16. Das Foto in der Galerie zeigt genau den Sucher-Ausschnitt (kein Mehr an den Rändern), das Video ebenso.
  - Antippen: Fokus-Ring (gelb, 64 dp) erscheint an der Tippstelle, pulst, verschwindet nach ca. 3 s; Fokus und Helligkeit folgen sichtbar. Der Ring kommt wegen der Doppeltipp-Erkennung ca. 0,3 s nach dem Tippen. Nach Pinch darf kein Ring erscheinen.
  - Helligkeit und Warm/Kalt (Feature 10, Issue #55): Nach dem Tippen stehen rechts vom Ring (am rechten Rand links davon) zwei gelbe Regler, Sonne und Thermometer. Hochziehen macht den Sucher heller bzw. wärmer, bei neutral tickt es. Mit verstellten Werten bleibt das Ganze gedimmt stehen; nächstes Tippen, Modus- oder Kamerawechsel setzt auf neutral. Fotos mit Helligkeit +/− und warm/kalt aufnehmen und mit einem neutralen Foto vergleichen (Bildmittelwert per `adb pull` + Python/PIL). Zeitlupe und Nacht: nur der Sonnen-Regler. Frontkamera: Thermometer nur, wenn sie `MANUAL_POST_PROCESSING` meldet.
  - Foto/Video-Umschalter (unter dem Auslöser): Knopf sitzt auf der aktiven Seite. Foto zeigt keine Modusleiste (Platz bleibt), Video zeigt `Video · Zeitlupe · Zeitraffer`. Zurück zu Video landet im zuletzt genutzten Video-Modus, auf der Frontkamera ohne Zeitlupe in Video. Während der Aufnahme ist der Umschalter unsichtbar.
  - Doppeltippen: wechselt Front/Rück, nicht während einer Aufnahme (dort passiert nichts, keine Meldung). Pinch-Zoom geht weiter, auch kurz nach einem Tippen.
  - Auslöse-Feedback (Ton an, Medienlautstärke hoch): Foto = Sucher blitzt kurz schwarz, Auslöseton, kurzer Haptik-Tick. Video Start und Stopp haben Ton und Haptik; im fertigen Clip darf weder Klick noch Brummen zu hören sein (sonst Stopp-Ton streichen).
  - Frontkamera: erste Zoom-Stufe ist `,9` (Pixel meldet 0,896), Stufe antippen zoomt aus. Zeitlupe: keine Stufe unter `1`; 0,5× vor dem Wechsel in Zeitlupe wird zu 1×.
  - Kamerawechsel während Video: Aufnahme starten, Flip-Knopf (oder Doppeltipp) wechselt vorne/hinten, Timer läuft weiter, am Ende genau ein Clip mit beiden Kameras und durchgehendem Ton. In Zeitlupe ist der Flip-Knopf während der Aufnahme ausgeblendet. Home-Taste während der Aufnahme beendet den Clip (Datei vollständig).
  - Nachtmodus (Auto-Nacht, Zeile `LIGHT` im Einstellungs-Blatt): Die App misst das Umgebungslicht (Sensor vorn; Messwerte im Logcat-Tag `SceneLight` nach `adb shell setprop log.tag.SceneLight DEBUG`). Unter 10 lx (1,5 s stabil) bindet der Sucher in die Nacht-Extension, oben erscheint der Chip „Nacht“ (Mond, primärfarben, Testkennung `NIGHT`, Tippen öffnet das Blatt); über 40 lx zurück, frühestens 5 s nach dem letzten Wechsel. Zum Testen das Handy mit dem Display nach unten legen bzw. wieder umdrehen. Während Countdown oder Speichern wartet der Wechsel. Beim Nacht-Foto kein Ton und kein Schwarzblitz beim Drücken; oben „Ruhig halten“ und ein Ring um den Auslöser, bis das Bild gespeichert ist, dann Ton und Blitz. Foto im Dunkeln mit und ohne vergleichen; in Video/Zeitlupe ist der Chip weg, die Wahl bleibt für die Rückkehr zu Foto erhalten.
  - Zeitlupen-Tempo: in Zeitlupe stehen oben `1/4×` und `1/8×` (nur Raten, die die Kamera meldet), `1/8×` ist vorgewählt, während der Aufnahme ausgeblendet. Prüfen per `ffprobe`: Clip 30 fps, Länge etwa 4× bzw. 8× der Aufnahmezeit.
  - Zeitraffer: Modus rechts neben Zeitlupe (vorn und hinten), oben `5×` `10×` `30×` `120×`, `5×` vorgewählt, während der Aufnahme ausgeblendet; der Timer zeigt `Aufnahmezeit → Cliplänge`. Kein Kamerawechsel während der Aufnahme. Nach dem Stopp `FK_TLP_*.mp4` in `Movies/Falks Kamera`, ohne Tonspur. Prüfen per `ffprobe`: 30 fps, Länge etwa Aufnahmezeit / Faktor, Auflösung wie normales Video. Bei `120×` erst nach mindestens 4 s stoppen (vorher ist kein Bild drin, die Aufnahme meldet einen Fehler).
  - Leiste oben rechts (#125, Testkennungen `LIGHT`, `NIGHT`, `DUAL`, `FILMCHEN`, aufgeklappt `TIMER`, `GRID`): in Foto und Video gleich, Modus-Zeile unten nur Aufnahme-Arten (kein „Dual“). Zugeklappt nur Symbole, Pfeil unten klappt auf, dann mit Namen. Foto hinten: Licht = Blitz, Nacht nur in Foto (Pixel-Frontkamera: weder Blitz noch Nacht). Blitz an, dann Nacht an: Blitz-Symbol geht aus, und umgekehrt. Video, Zeitlupe, Zeitraffer: Licht = Taschenlampe. Während der Aufnahme bleibt nur die Taschenlampe; während Countdown oder Nacht-Foto ist die Leiste leer. Im Dunkeln mit Nacht an ist der Nacht-Knopf farbig gefüllt (Nacht läuft).
  - Einstellungs-Blatt (Knopf links neben dem Foto/Video-Umschalter, Testkennung `SETTINGS`, Zeilen `PHOTO_ASPECT`, `VIDEO_QUALITY`, in Dual `BUBBLE_LOOKS`, `BUBBLE_BORDER`): Sucher bleibt hinter dem Blatt hell. Foto zeigt Seitenverhältnis; Video Auflösung (nur mit Wahl ab FHD); Zeitlupe und Video auf der Pixel-Frontkamera kein Knopf (nichts einzustellen, Platz bleibt). Während einer Aufnahme zeigt das Blatt in Dual nur die Blasen-Zeilen. `BUBBLE_BORDER` fehlt, solange kein angekreuzter Look einen Rand hat.
    - Timer: Leiste aufklappen, Timer tippen bis „3 s“ (Abzeichen am Knopf und zugeklappt am Pfeil); Auslöser zeigt 3, 2, 1 im Sucher, dann Foto. Zweiter Druck, Doppeltippen, Moduswechsel oder Home bricht ab (kein Foto). Raster: an, Drittel-Linien im Sucher, nicht im Foto.
    - Seitenverhältnis 16:9: Sucher 9:16, Foto in der Galerie 16:9 (`identify`). Auch mit Nacht prüfen; liefert die Sitzung 4:3, muss der Sucher 3:4 zeigen.
    - Blitz: Foto blitzt (EXIF Flash), auch im Dunkeln (keine Nacht-Sitzung); Auto-Nacht im Dunkeln blitzt nie.
    - Auflösung FHD vs 4K: `ffprobe` zeigt 1920×1080 bzw. 3840×2160, auch im Zeitraffer.
    - Taschenlampe (Licht-Knopf der Leiste): leuchtet in Video, Zeitlupe, Zeitraffer, aus in Foto; Kamerawechsel während der Aufnahme: vorne aus, hinten wieder an. Home schaltet sie aus, nach Rückkehr bleibt sie aus.
    - Neustart der App: Timer, Raster, Verhältnis, Licht/Nacht, Auflösung bleiben, Taschenlampe ist aus.
  - Dual-Kamera (Feature 3, Issue #58): Schalter `DUAL` in der Leiste (seit #125, vorher eigener Modus), nur wenn das Gerät Rück- und Frontkamera gleichzeitig kann. Großes Bild = gewählte Kamera, die andere als Blase oben links (seit #125, rechts sitzt die Leiste) (Start: weiß umrandete Kapsel) (Testkennung `DUAL_BUBBLE`). Prüfen:
    - Lage: Blase sitzt in der Ecke, in die sie gezogen wurde (alle vier Ecken), beim Ziehen folgt die Blase selbst dem Finger (Haptik-Tick, wenn eine andere Ecke die nächste wird), beim Loslassen federt sie in die nächste Ecke; auch während der Aufnahme, dann muss der Clip die Bewegung zeigen. Gesicht in der Blase nicht gestaucht.
    - Lage unten: die unteren Ecken liegen ganz unten hinter den Knöpfen, sichtbar bleibt der obere Teil der Blase, daran lässt sie sich wieder hochziehen. Beim Ziehen werden die Knöpfe durchsichtig, und ein weißer Rahmen zeigt sofort, wo die Blase ist (das Kamerabild folgt etwas später). Beim Filmen lässt sich die Blase auch dort greifen, wo sonst die Modusleiste steht. Im Clip sitzt die Blase richtig in der Ecke.
    - Größe (Issue #70): Pinch mit beiden Fingern auf der Blase stuft sie um (klein · mittel · groß, Start mittel, Haptik-Tick je Stufe, an den Enden kein Tick), auch beim Filmen ohne Unterbrechung; Clip und Dual-Foto zeigen die gewählte Größe. Der Sucher zoomt dabei nicht, ein Pinch auf dem Sucher ändert die Blase nicht. Die Größe bleibt nach Dual-Ende und übersteht den App-Neustart (`am force-stop de.falkloewert.cameraapp.v2`, neu starten, Dual: gleiche Größe).
    - Auswahl und Look (Issue #70): Einfaches Tippen auf die Blase (reagiert nach dem Doppeltipp-Fenster) zeigt einen weißen Griff an der Ecke zur Bildmitte und zwei Pfeile ‹ › auf der Seite zur Bildmitte (bei Blase unten: darüber; Griff und Pfeile liegen über den Knöpfen und lassen sich auch über den Zoom-Stufen greifen, kleine Blase unten in Dual-Video prüfen). Pfeile schalten im Kreis Kapsel mit Rand → Kapsel ohne → abgerundet mit → abgerundet ohne → eckig ohne; Griff nach innen ziehen macht die Blase größer, nach außen kleiner (Stufen mit Haptik, beim Filmen ohne; Griff sitzt auf der Rundung). Auch beim Filmen ohne Unterbrechung, Clip und Dual-Foto zeigen den Look. Griff und Pfeile verschwinden nach 3 s ohne Berührung (nicht, solange ein Finger darauf liegt), beim Doppeltipp, beim erneuten Tippen auf die Blase, beim Verschieben und beim Tippen auf den Sucher; dieser Tipp fokussiert nicht (kein Fokusring), der nächste schon. Doppeltipp auf Blase/Sucher und Pinch wirken wie vorher. Der Look übersteht ebenfalls den App-Neustart.
    - Looks und Randfarbe (Issue #70): Im Einstellungs-Blatt stehen in Dual-Foto und Dual-Video (nicht sonst) die Zeilen `BUBBLE_LOOKS` (fünf Chips, alle an) und `BUBBLE_BORDER` (Weiß · Blau · Grün · Violett). Look abwählen: die Pfeile überspringen ihn; ist es der gezeigte Look, springt die Blase sofort auf den nächsten angekreuzten; der letzte angekreuzte Chip ist gesperrt; bei nur einem Look entfallen die Pfeile an der Blase. Randfarbe wählen: Rand der Looks mit Rand ändert sich live in Sucher, Dual-Foto und Clip (auch beim Filmen, das Blatt bleibt dann mit Taschenlampe und diesen zwei Zeilen offen); Looks ohne Rand bleiben ohne. Nach `am force-stop` und Neustart sind Größe, Look, angekreuzte Looks und Farbe noch da, Timer und Seitenverhältnis ebenso.
    - Zoom: Pinch und Zoom-Stufen ändern nur das große Bild, die Blase bleibt weit. Doppeltippen (auch auf der Blase) und Flip-Knopf tauschen großes Bild und Blase; zehnmal schnell hintereinander darf nichts hängen (Wechsel wartet auf den vorigen, Knopf kurz gesperrt), ebenso 20× schnell Foto ↔ Dual im Dunkeln (Nacht aktiv; Log ohne `FATAL EXCEPTION` und ohne `camera.provider`-Absturz; `CameraXEngine: Rebind waited … ms` zeigt die Sperre, keine Kamera-Sitzung schließt unter ~150 ms). Während der Aufnahme tauscht es ohne Unterbrechung im Clip, danach Zoom-Stufen 1× und 2 (Ausschnitt, Pinch bis 3×), kein Fokus, keine Helligkeit bis zum Stopp (danach kurzer Neuaufbau).
    - Foto: Bild in `Pictures/Falks Kamera` zeigt genau den Sucher inkl. Blase (Bildschirmauflösung), auch quer gehalten aufrecht. Video: ein Clip mit Blase an derselben Stelle wie im Sucher, Ton dabei, `ffprobe` höchstens 1920×1080.
    - Neuaufbau: Beim Wechsel normal ↔ Dual, beim Tausch in Dual-Foto (Flip-Knopf) und bei Modus- und Linsenwechsel bleibt das letzte Bild stehen, bis das neue kommt, kein Schwarzbild dazwischen. Prüfen per `screenrecord` und Helligkeit je Frame (`ffmpeg … signalstats`, Sucherbereich ohne Ecken, YAVG nie nahe 0).
    - Umschalter: Foto/Video wechselt Dual-Foto ↔ Dual-Video, Dual bleibt an; Zeitlupe/Zeitraffer beenden Dual, Dual dort an springt in Dual-Video. Kein Nacht-, kein Licht-Knopf in Dual-Foto, kein Warm/Kalt-Regler in Dual.
  - Filmchen (Issue #88, seit #95 runder Knopf `FILMCHEN` rechts neben dem Foto/Video-Umschalter, seit #96 in allen Modi; Kopfzeile zeigt nur noch „Kein Ton“, Nacht, Stärken): aus ohne Fläche, an gefüllt mit Clip-Zahl als Badge; antippen öffnet das Blatt (Neues Filmchen, offene Filmchen, Aus, Alle Filmchen). „Neues Filmchen“ wählen, Knopf gefüllt ohne Zahl, Blatt nennt das Datum; zwei Clips aufnehmen (einer davon in Dual). Während der Aufnahme Film-Symbol neben der Uhr. Danach: Knopf mit Badge „2“, Beschreibung (uiautomator `content-desc`) „Clips kommen ins Filmchen „7. Dez.“, bisher 2 Clips“ (an: weiß gefüllt, aus: nur Symbol; Aufnahme-Pille zeigt den Namen), Clips in `/sdcard/Movies/Falks Kamera/Filmchen/2026-12-07/`, nicht im normalen Album. Vorschaubild tippen öffnet die Filmchen-Liste mit markiertem Filmchen. „Aus“ wählen: nächstes Video wieder in `Movies/Falks Kamera`. App beenden (`am force-stop`) und neu starten: Knopf steht wieder auf dem Filmchen. Zeitlupe/Zeitraffer (#95): Knopf da, Clips landen im Filmchen-Ordner und im Manifest. Stereo (#95): neues Video `ffprobe -show_streams` zeigt `channels=2`. Absturz-Abgleich: während einer Filmchen-Aufnahme `am force-stop`, Neustart, Clip (falls CameraX ihn fertigstellt) taucht im Filmchen auf. Umbenennen (Stift im Blatt oder Menü der Liste): Name ist markiert, Tippen ersetzt ihn. Liste: Umbenennen, Löschen (Nachfrage, danach unter Papierkorb „noch 30 Tage“, Dateien im System-Papierkorb, `adb shell content query --uri content://media/external/video/media --projection _display_name:is_trashed`), Wiederherstellen nur über das Menü (Antippen im Papierkorb tut nichts). Kaputtes Manifest (`run-as … files/filmchen/<ordner>.json` überschreiben, Kaltstart): Datei liegt als `<ordner>.json.<zeit>.broken` daneben, Filmchen kommt aus den Clips zurück, `W Filmchen` im logcat.
  - Filmchen-Editor (Issue #89): In „Alle Filmchen“ ein Filmchen antippen, der Editor öffnet (⋮-Menü der Liste hat „Weiterfilmen“). Vorschau spielt den ganzen Film; Zeitleiste wischen, Vorschau folgt der Linie in der Mitte; zwei Finger oder −/+ zoomen, ‹ › springt ein Bild. „Teilen“ an der Linie, ein Teil antippen, „Entfernen“: Stück weg, „Entfernt (1)“ erscheint, Pfeil ↶ holt es zurück, ↷ entfernt es wieder. Gewähltes Stück: weiße Griffe ziehen (Vorschau zeigt das Bild am Griff). Langdruck auf ein Stück: Kacheln, ziehen sortiert. „Ton aus“: Stück zeigt 🔇, Vorschau stumm. Format-Chip oben (Auto, 9:16, 16:9, 1:1), „Ganz zeigen“ mit Balken. „Hinzufügen › Aus der Galerie“ öffnet den Photo Picker, gewähltes Galerie-Video hängt hinten an. Editor schließen und neu öffnen: alles gespeichert, Verlauf leer. Filmchen löschen: nur eigene Aufnahmen im Papierkorb, Galerie-Video bleibt. Original in der Galerie löschen: Stück zeigt „Clip fehlt“, Vorschau überspringt es.
  - Filmchen-Fotos (Issue #96): In Foto und Dual-Foto ist der Knopf `FILMCHEN` da. Ziel wählen, Foto auslösen: das Vorschaubild fliegt in den Knopf, Badge zählt hoch; Ziel aus: es fliegt ins Galerie-Vorschaubild. Datei in `/sdcard/Pictures/Falks Kamera/Filmchen/<Ordner>/` (`content query --uri content://media/external/images/media --projection _display_name:relative_path:is_trashed`), nicht im normalen Album. Nachtfoto, während es rechnet das Ziel wechseln: Foto landet im alten Ziel. Editor: Foto-Stück 3,0 s; antippen, Zeile „Standzeit ‹ 3,0 s ›“, ‹ › in 0,1-s-Schritten, Halten läuft weiter; nur rechter Griff; „Teilen“ und „Ton“ grau, Tipp sagt warum; „Leichter Zoom“ an: Vorschau zoomt heran; „Ganz zeigen“ wirkt am Foto. „Hinzufügen › Aus der Galerie“ öffnet den Picker mit Fotos und Videos. Export „Film“: Foto steht seine Standzeit, Ton dort still (`volumedetect`), Zoom sichtbar, Hochkant-Foto aufrecht (EXIF); „Für Schnitt-Apps“: Foto als `0n.mp4` mit `duration` = Standzeit, kurze Seite 1080. Filmchen löschen: auch die Fotos `is_trashed=1`.
  - Hinzufügen und In Galerie speichern (Issue #116, ersetzt „In Galerie“ aus #98): im Editor „Hinzufügen“ öffnet ein Blatt „Aus der Galerie“ (Photo Picker wie bisher) / „Mit der Kamera“. Kamera: Kamera-Seite mit Filmchen-Knopf an und diesem Filmchen als Ziel (Blatt nennt seinen Namen), einen Clip filmen, über den Filmchen-Knopf › Alle Filmchen zurück: Clip ist im Filmchen. Ganzes Filmchen: ⋮ in der Liste › „In Galerie speichern“, Meldung „n Clips als Kopie in der Galerie gespeichert“. Prüfen: `adb shell content query --uri content://media/external/video/media --projection _id:relative_path:_display_name:is_trashed` (Fotos unter `…/images/media`): neue Zeilen mit `relative_path` `Movies/Falks Kamera/` bzw. `Pictures/Falks Kamera/` (kein Unterordner; in Google Fotos unter Sammlungen › Auf diesem Gerät › „Falks Kamera“), gleiche Dateinamen wie im Filmchen-Ordner, neue `_id`; die Originale bleiben im Filmchen-Ordner. Galerie-Stücke und Stücke in „Entfernt“ werden nicht kopiert. Einzelnes Stück: Stück antippen, ⋮ oben › „Dieses Stück in Galerie speichern“ (ohne gewähltes Stück „Erst ein Stück antippen“, bei einem Galerie-Stück „Dieses Stück liegt schon in der Galerie“). Danach Filmchen löschen: Kopien bleiben `is_trashed=0`, Originale `1`. Die Werkzeugleiste hat kein „In Galerie“ mehr. Feinschliff (#106): Filmchen mit zwei eigenen Clips löschen, im Ordner liegen sie als `.trashed-*` und fehlen in der normalen `content query`; Wiederherstellen holt beide zurück (`is_trashed=0`, Dateien wieder da), Galerie-Stücke bleiben unberührt. Nach frischer Aufnahme eines Filmchen-Videos zeigt die Filmchen-Liste die richtige Gesamtdauer (nicht 0:00, Regression aus der ersten #106-Fassung: `scan()` ermittelte keine Dauer mehr; `FilmchenMediaRowsTest`). Meldungen (nur per JVM-Test geprüft, am Gerät schwer auszulösen): Liste „Löschen ging nicht, bitte nochmal versuchen“ / „Wiederherstellen ging nicht …“
  - Filmchen-Sicherung (#111, nur Emulator oder mit Falks Okay am Pixel, siehe AGENTS.md „Falks Daten am Pixel schützen“): nach einer Änderung liegt `/sdcard/Documents/Falks Kamera/Filmchen-Sicherung.json` mit frischem Zeitstempel. Filmchen mit 3 Clips, einen davon gekürzt, Ziel darauf; `adb uninstall`, neu installieren, Kamera erlauben: Filmchen-Liste zeigt „Filmchen von früher gefunden“, „Holen“, „Alle erlauben“, Datei wählen. Danach: Filmchen mit Schnitt, Kürzung und Knopf-Ziel wieder da, Clips spielen; alte Datei weg, eine eigene neue (`Filmchen-Sicherung (1).json`) da. Löschen fragt einmal „Zulassen?“ (System), danach Papierkorb; Wiederherstellen fragt wieder. „Nicht holen“: Nachfrage, danach Filmchen aus den Ordnern ohne Schnitte.
  - Filmchen-Export (Issue #90): „Exportieren“ oben rechts im Editor oder ⋮ › Exportieren in der Liste. Blatt: „Film“ (Dauer · 1080p oder 4K · Format · Stereo; mit einem 4K-Stück darunter die Wahl „1080p · zum Teilen“ / „Beste · 4K“, gemerkt über einen Neustart; bei „Beste“ und 1080p-Stücken der Hinweis „weicher, Datei etwa 4× so groß“, Album „Falks Kamera“ · `<Name>.mp4`) oder „Für Schnitt-Apps“; fehlt ein Clip, steht „1 Stück fehlt …“ im Blatt. Exportieren: beim ersten Mal fragt Android nach Benachrichtigungen, dann Balken mit „Stück k von n“ und Prozent; Home drücken, die Benachrichtigung zeigt den Fortschritt; zurück, das Blatt läuft weiter (Zurück-Taste und Wischen schließen es nicht). Ergebnis prüfen: `adb shell content query --uri content://media/external/video/media --projection _display_name:relative_path:is_trashed --where "relative_path LIKE 'Movies/Falks Kamera/%'"`, dann die Datei holen und `ffprobe` (Transformer kodiert Hochformat quer mit Rotation 90: Breite/Höhe vertauscht plus `rotation`), Kanäle `channels=2` auch mit einem alten Mono-Clip vorn, Ton-Versatz hinter einem eigenen Clip unter 5 ms (synthetische Testclips: `ffmpeg` schwarzes Bild mit weißem Blitz und 1-kHz-Piep bei 1,0 s, mono; `adb push` nach `/sdcard/Movies/AgentTest/`, `am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE`, dann `content update … --bind owner_package_name:s:de.falkloewert.cameraapp.v2`, damit die App sie ohne Picker lesen darf; ins Manifest mit `imported:true`. Messen: Blitz per `signalstats` YAVG, Piep per `bandpass=f=1000,silencedetect`; der Abstand muss vor und hinter dem eigenen Clip gleich sein), Stille im stummen Stück mit `ffmpeg -ss <von> -t <dauer> -i film.mp4 -af volumedetect -f null -`. In der Liste: Filmchen unter „Fertig“ mit „✓ Exportiert …“; im Editor ein Stück ändern → zurück unter „Offen“ mit „Exportiert …, seitdem geändert“; ↶ → wieder „Fertig“. Nochmal exportieren: Blatt sagt „wird ersetzt“, alte Datei danach `is_trashed=1`. Abbrechen: kein neues Video, nichts im Papierkorb.
  - Fotoqualität: Foto in der Galerie öffnen, Ultra HDR zeigt „HDR“ bzw. hellere Lichter und die Datei ist spürbar größer als vorher. Ein Rückfall auf normales JPEG (Bind mit Ultra HDR abgelehnt) ist am Fehlen von HDR zu sehen, Absturz prüfen wie oben.
- JVM-Logik (ViewModel, Zoom-Stufen, Rechte, Meldungen) liegt in `app-v2/src/test/java/de/falkloewert/cameraapp/v2/` und braucht kein Gerät.

## 4. Wann ist ein Pixel-9-Pro-Hardware-Test nötig?

Siehe `docs/testing-boundaries.md`. Kurzregel:
- **Nein** bei reinen CI/Docker/Doku/Unit-Test-Änderungen oder reiner Logik mit voller Testabdeckung.
- **Ja** bei Änderungen an Kamera-HAL, Linsenwahl, Licht/Nacht/Blitz, High-Speed/Video, echtem Panorama-Schwenk, Fokus-Gesten oder Layout-Feintuning am echten Display.
- Im PR steht das im Abschnitt **„Nicht bewiesen“** der Vorlage: je Zeile eine Geräteeigenschaft aus Stufe 3 der Prüfgrenzen und ein Prüfschritt (max. 3). Nicht ausfüllen mit Floskeln, sondern konkret („Auto-Nacht schaltet unter 10 lx: im dunklen Raum Kopfzeile zeigt Nacht“).

## 5. Große Abnahme (nur nach größeren Themen, kostet Zeit)

Ein Aufruf, Ergebnis `report.md` mit 🔴/🟡/🟢 pro Zustand plus Bildschirmfotos:
```bash
scripts/acceptance/run-acceptance.sh 100.106.47.27:5555 <out-dir> <CI-APK app-v2-debug.apk>
```
- **Was läuft:** JVM-Checks → UI-Rundgang im Emulator auf docker01 (`scripts/acceptance/emulator.sh`, AVD `accept`, Android 15, virtuelle Szene als Kamera) → Hardware-Matrix am Pixel (`AcceptanceMatrixDeviceTest`: jede Kamera × Modus × Stärke × Zoom-Stufe, misst aktives physisches Objektiv, Datei, Auflösung, Länge, Aufnahme-fps, Helligkeit, Schärfe) → UI-Rundgang am Pixel → Bericht.
- **UI-Rundgang** (`ui-walk.py`): liest die Test-Kennungen (= Namen aus der Bedien-Landkarte, DESIGN-SYSTEM §6.5a) und prüft jeden Modus gegen die Tabelle; Bedienelement außerhalb der Landkarte = 🔴.
- **Danach:** Bildschirmfotos und `report.md` an einen unabhängigen Prüfer (Opus, `evaluator`) geben: Layout, Überlappungen, Lesbarkeit, ob die Bedienung pro Modus stimmig ist. Rote Punkte als Issues, beheben, Abnahme wiederholen.
- **Voraussetzungen:** Handy entsperrt und **aufrecht**, Rückkamera frei mit mindestens 2 m Sicht (sonst bleibt das Pixel bei 5× auf dem Hauptsensor, das Tele stellt nah nicht scharf; flach liegend ist die Rückkamera schwarz, der Bericht meldet den Lauf dann ungültig), kein anderer Thread nutzt das Handy, Kamera-App geschlossen (das Skript beendet sie), docker01-Benutzer in Gruppe `kvm`, Android-SDK in `~/android-sdk` (einmalig über `sdkmanager` aus dem Builder-Image: `emulator`, `platform-tools`, `system-images;android-35;google_apis;x86_64`).
- **Grenzen:** Emulator kennt kein Tele, keine Zeitlupe, keinen Nachtmodus und keinen manuellen Weißabgleich; das deckt nur die Hardware-Matrix am Pixel ab. Das Pixel wechselt das Objektiv erst nach etwa 2 s, und bei wenig Licht bleibt es oft auf dem Hauptsensor (dann 🟡, nicht 🔴).
