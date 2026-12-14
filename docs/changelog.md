# Änderungsprotokoll (`camera-app` ab 2026-11-21)

> Kurzes Fakten-Protokoll ab Neustart/Architektur-Beschluss (≤ 10 Zeilen je Eintrag).
> Vollständige Open-Camera-Fork-Historie (2026-08-27 bis 2026-10-11, 872 Zeilen): [`docs/archive/changelog-opencamera-2026.md`](archive/changelog-opencamera-2026.md).

## Einträge

- **2026-12-14 (Editor: Fotos vor Videos laufen wieder flüssig, Refs #139):**
  Bei Fotos vor einem Video sprang der Playhead in 1-Sekunden-Schritten: media3 1.11.1 legt die Arbeitsschleife per Dynamic Scheduling 1 s schlafen, sobald das Foto fertig dekodiert ist und die Video-Renderer des nächsten Clips noch warten, und `player.currentPosition` bleibt solange stehen (`androidx/media` #3286). Der Vorschau-Player schaltet `experimentalSetDynamicSchedulingEnabled(false)` ab, damit er beim Abspielen im 10-ms-Takt bleibt (Pause und Scrubbing unverändert).

- **2026-12-13 (Eine Overlay-Farbe, Refs #110):**
  Zoom-Pille und Nacht-Pille hatten `#A6141414` (65 %), alle anderen Flächen über dem Sucher `surfaceContainer` mit 72 % (`#B81F1F1F`). Falk 2026-12-13: ein Wert. `CameraChromeColors.overlayContainer` ist jetzt `#B81F1F1F` und die einzige Quelle, `overlayContainer()` in `CameraScreen` liest sie. Zoom- und Nacht-Pille werden dadurch minimal dunkler und deckender.

- **2026-12-13 (Einfachheits-Aufräumen ohne sichtbare Änderung, Refs #110):**
  Gelöscht, was nichts las: 16 Farbfelder in `CameraChromeColors`, 18 Maße in `CameraUiMetrics`, 2 Stile in `CameraTextStyles`, `CameraScreenState.timerSeconds`, `ZoomFormatter.formatBadge`, `RotationPolicy.CARDINAL_ANGLES`, die Preview-Modi Panorama/Porträt; mit ihren Tests. `DESIGN-SYSTEM.md` §2.1 führt die entfernten Farben als Zielwerte ohne Code-Namen. Das Option-Composable steht nur noch in `ExportSheet.kt`: das Format-Blatt im Filmchen-Editor hat jetzt wie das Export-Blatt transparente Zeilen (der dunkle Kasten hinter den Zeilen fällt weg, einzige sichtbare Änderung). Der Snackbar-Helfer `message` ist einmal in `FilmchenListScreen.kt`.

- **2026-12-12 (Filmchen: Speicher anzeigen, Clips nach dem Export aufräumen, Refs #118):**
  Die Filmchen-Liste zeigt je Filmchen, was seine eigenen Clips belegen („1,2 GB“, MediaStore `SIZE`, Galerie-Medien zählen nicht), oben die Summe. Export-Blatt: Haken „Danach Clips löschen (der Film bleibt)“, Standard aus; erst nach gespeichertem Export und nur, wenn der Inhalt noch der des Exports ist, gehen die eigenen Clips in den System-Papierkorb (im Vordergrund inkl. System-Freigabe für Clips älterer Installationen, im Hintergrund ohne Blockieren mit „Clips jetzt löschen“-Knopf im Ergebnis-Blatt). Dasselbe im ⋮-Menü fertiger Filmchen: „Clips löschen, Film behalten“ (nur wenn der Film noch in der Galerie liegt). Neues Manifest-Feld `clipsTrashedAt` (analog `deletedAt`): Filmchen bleibt „Fertig · Clips gelöscht · 0 GB“, Editor, Export und Weiterfilmen gesperrt, „Clips wiederherstellen“ 30 Tage lang. Galerie-Medien werden nie angefasst.

- **2026-12-13 (Filmchen: Datenverlust-Befunde geschlossen, Refs #110):**
  Die Sicherung wird nur noch bei genug Platz überschrieben und bei Schreibfehler auf den alten Stand zurückgeschrieben (`overwriteKeepingOld`). Übernehmen meldet „fertig“ erst nach Speichern von Manifesten und Ziel (bei Fehler zurückgerollt) und nach dem Abgleich; die alte Sicherungsdatei wird erst nach den Marken gelöscht. Wiederherstellen scheitert, wenn ohne Leserecht Clips unsichtbar sind (sie blieben im System-Papierkorb). Ein fehlgeschlagener Editor-Speicherschritt lässt den Editor den Stand der Platte laden. `filmchen-exports-pending.json` wird gesperrt und atomar geschrieben (`writeAtomically`, auch vom `FilmchenStore` genutzt). Ein gelöschtes Filmchen wird nie Aufnahme-Ziel aus einer Sicherung.

- **2026-12-13 (Lebenszyklus-Fixes aus der Prüfung, Refs #110):**
  Linsenwechsel wartet, solange ein Foto läuft (bricht kein Nachtfoto mehr ab). Ohne Rückkamera startet die App auf der Frontkamera. Zeitlupe nur mit lesbarer Bildrate. Sicherungs-Einstellungen (Licht, Videoqualität) gehen auf Front oder vor dem Scan nicht mehr verloren (`RestoreSettings`). Nachtschätzung beim Auslösen und Vorschau-Bitmap bei leerer View fangen Ausnahmen ab. Nur am Pixel beweisbar: Bind ohne Rückkamera, Vorschau 0×0 im Split-Screen, schließende Nacht-Session beim Auslösen.

- **2026-12-12 (Editor: Fotos fürs Abspielen kleiner dekodiert, Refs #139):**
  Das Debug-Log vom Pixel zeigt: nach Play, Springen und bei jedem Foto wartet der Player 0,2 bis 0,9 s in BUFFERING, bis sein Bild-Renderer das Foto dekodiert hat (kein Bildverlust, keine Playlist-Neuaufbauten im Log). media3 dekodiert bis 2 x lange Display-Seite, ein 12-MP-Foto also ganz. Neu: `PreviewRenderersFactory` begrenzt auf 2 x kurze Display-Seite - 1 (`photoDecodeLimitPx`), das Foto deckt die Vorschau weiterhin. Test: `PreviewPlayerTest`. Ob es am Pixel reicht, zeigt erst ein Durchlauf (Abnahme in #139).

- **2026-12-12 (Filmchen-Editor: Tempo, Issue #129):**
  Neues Werkzeug „Tempo“ (nur Video-Stücke): Tippen schaltet 1x → 2x → 3x langsamer. Neues Feld `speed` am Stück (`FilmchenClip`, Standard 1, alte Manifeste lesen als 1). Der Bereich bleibt in Clip-Zeit, die Länge im Film ist `filmMs` = Bereich mal Tempo (Zeitleiste, Gesamtzeit, Export-Fortschritt). Vorschau: Player-Tempo 1/Faktor je Stück, Wechsel an der Stückgrenze. Export „Film“: `EditedMediaItem.setSpeed`; „Für Schnitt-Apps“ bleibt im Originaltempo. Beim Schritt von 1x auf 2x/3x geht der Ton automatisch aus (Ton-Knopf schaltet ihn wieder an), spätere Wechsel lassen ihn wie er ist. Die Tonhöhe bleibt dabei gleich, in Vorschau und Export (`SpeedParameters(…, shouldMaintainPitch = true)`). Der Export-Schlüssel nennt das Tempo nur, wo es gesetzt ist.

- **2026-12-12 (Helligkeit und Warm/Kalt bleiben, Refs #112):**
  Die Werte der Fokus-Regler sind ein globaler Wunsch (`CameraUiState.exposureEv` in EV, höchstens ±2, und `warmth`): sie bleiben über Tippen, Modus- und Kamerawechsel und den App-Neustart (`StoredSettings`). Die Kamera bekommt nur, was ihre Sitzung nimmt (Zeitlupe, Nacht, Dual: kein Warm/Kalt; im Dual-Modus regelt Helligkeit das große Bild). Neu: Verstellt-Hinweis `ADJUSTMENTS` oben links mit Reset-Pfeil (`ic_reset`, Tippen setzt zurück, `CameraAction.ResetAdjustments`), magnetische Null im Regler (`MagneticZero.kt`), beide Regler im Pixel-Kamera-Stil vertikal übereinander am linken Sucher-Rand (Helligkeit oben, Warm/Kalt unten mit Orange-Blau-Verlauf, Reset-Pfeil darüber, Symbol im runden weißen Daumen; rechts bleibt frei für die aufklappbare Leiste) und 5 s statt Dimmen. Warm/Kalt braucht einen ausgekonvergierten Weißabgleich und misst ihn beim Fokus-Tippen neu. Landkarte, DESIGN-SYSTEM §6.2, Datenmodell, SPEC und Test-Skill nachgezogen.

- **2026-12-12 (Weicher Sucher-Wechsel, Refs #142):**
  Das stehende letzte Bild beim Neuaufbau (Modus, Linse, Dual, Foto ↔ Nacht) ist jetzt 8 dp unscharf und blendet in 250 ms ins erste Bild der neuen Sitzung über, statt hart zu schneiden. Die 300-ms-Pause nach Nacht und Dual (#74-Sperre) bleibt.

- **2026-12-12 (Auto-Nacht misst hinten, neue Schwellen, Refs #142):**
  Für die Rückkamera misst Auto-Nacht mit dem Lichtsensor hinten am Pixel (`com.google.sensor.rear_light`), sonst wie bisher vorn. Messrunde am Pixel: abgedeckt 0,2 lx, Halbdunkel 1, Zimmerlicht 40, nah an der Lampe 400–1700. Mit 10/40 lag Zimmerlicht im Band, darum blieb es nach Halbdunkel oft Nacht. Jetzt dunkel unter 3 lx, hell über 15 lx, Haltezeit 2 s statt 5 s.

- **2026-12-12 (Modus Nacht und Mond im Auslöser, Refs #142):**
  Neuer Modus „Nacht“ in der Foto-Welt: Nacht-Extension immer, nicht nur im Dunkeln (`CameraUiState.nightMode`, `ScreenMode.NIGHT`, kein neuer `CaptureMode`, wie Dual), ohne Blitz, Dual und Warm/Kalt; endet mit jedem anderen Modus und auf einer Linse ohne Nacht. Der Leisten-Knopf heißt „Nacht automatisch“ (Mond mit „A“), ob Nacht läuft zeigt jetzt der Mond im Auslöser statt des gefüllten Knopfs. Der Ring um den Auslöser hat drei Teile wie die Pipeline (Belichten nach Uhr, Verrechnen nach den Prozenten der Kamera, Speichern nach fester Zeit von 2 s, `NightRingClock`), wird bei Verzug langsamer statt in den nächsten Teil zu laufen, gleitet zwischen den Werten und läuft nach dem Speichern schnell voll.

- **2026-12-12 (Debug-Logdatei, Refs #140):**
  Nur im Debug-Build kopiert ein `ContentProvider` (`app-v2/src/debug`) alles, was der App-Prozess in logcat schreibt, nach `files/logs/app.log` (zwei Teile à 5 MB, übersteht Neustart und vollen Ringpuffer), Absturz-Stacktraces direkt. Der Editor-Player hängt im Debug-Build ExoPlayers `EventLogger` an (Abspielen, Springen, abgelegte Bilder für #139). Release enthält nichts davon.

- **2026-11-21 (Architektur-Audit & Grundsatzbeschluss, PR #19, Refs #18):**
  Bestands-Scan des Open-Camera-Forks (`docs/ARCHITECTURE-AUDIT.md`) und Grundsatzbeschluss **Option C → B**: kurzer Hardware-Spike am Pixel 9 Pro, danach sauberer modularer Neubau als Hybrid-Stack (**Kotlin + Jetpack Compose + CameraX 1.6 + Media3** + **Rust-Stitching-Kern**). Neues strategisches Ziel **Public-Ready** (`minSdk = 31`, Capability-Discovery, 100 % eigener Code/Assets), Autonomie-Regel in `AGENTS.md` und Branding-Richtung (Salbei-Blenden-Icon, Arbeitsname „Falks Kamera“, Issue #16) verankert.

- **2026-11-21 (Hardware-Machbarkeits-Spike, PR #21, Refs #20):**
  Isoliertes Gradle-Modul `:spike` (`de.falkloewert.cameraapp.spike`, Kotlin + Compose + CameraX 1.6.2, `minSdk 31`, 0 Lint-Errors) gebaut und gemergt: dynamische Capability-Discovery, CameraX Extensions + Ultra HDR, `ConcurrentCamera` mit unabhängigem Zoom, `Camera2Interop` Pro-Kontrollen + 120/240 fps High-Speed sowie synthetischer Immich-360°-GPano-XMP-Export. Praxistest am Pixel 9 Pro steht noch aus.

- **2026-11-21 (Doku-Single-Source-of-Truth & Aufräumung, PR #24, Closes #22):**
  `docs/` auf 6 schlanke Wahrheits-Dateien konsolidiert (`SPEC.md`, `ARCHITECTURE.md`, `DESIGN-SYSTEM.md`, `ARCHITECTURE-AUDIT.md`, `testing-boundaries.md`, `changelog.md`) plus 4 Kern-Referenz-PNGs in `docs/design-reference/`. Alle 33 alten Kickoffs, Reviews, Council-Notizen, alte Einzel-Specs/App-Screenshots und die 872-Zeilen-Historie nach `docs/archive/` verschoben; 32 ungenutzte Open-Camera-Hilfedateien unter `_docs/` entfernt; Verweise in `AGENTS.md`, `CLAUDE.md`, `README.md` und `.graphifyignore` aktualisiert.

- **2026-11-21 (Offline Rust-Stitching-Kern, PR #25, Closes #23):**
  Eigenständige Apache-2.0-Crate `rust/panorama-stitcher/` (`rlib`/`cdylib`/`staticlib`) gebaut und gemergt: Disk-Streaming mit strikt begrenztem RAM-Budget (`FrameCache`) und 16-Zeilen-MCU-Streaming-JPEG-Encoder (PM-17), transverse Vertikal-Projektion bis 180° (PM-18), 360°-Loop-Closure (PM-16), mehrreihige 2:1-Photo-Sphere mit Immich-GPano-XMP sowie panic-sichere C-ABI-FFI (`include/panorama_stitcher.h`) inkl. Docker-Check-Skript (`scripts/check-rust.sh`) und GitHub-Actions-CI.

- **2026-11-23 (Rust-Stitcher: EXIF-Orientierung, Abbruch-Token & Doku-Sync, Refs #27):**
  EXIF-Orientierung (`1..=8`, Little-Endian `II` & Big-Endian `MM`) konsistent in `probe_descriptors()` (Header-only, post-orientation Maße) und `decode_frame()` ergänzt, damit Android-Hochkant-JPEGs (Orientation `6`) unverzerrt gestitcht werden. Thread-sicheres `CancellationToken` + C-FFI (`panorama_session_cancel`, `PanoramaCancelToken`, `PanoramaStatus::Cancelled = 7`, ohne Rust-Aliasing-UB) inkl. automatischem Entfernen partieller Ausgabe-JPEGs und Regressionstests ergänzt; `docs/SPEC.md` auf aktuellen Stand gebracht.

- **2026-11-23 (Spike: High-Speed-Fallback nach Pixel-Praxistest, Refs #20):**
  Praxistest am Pixel 9 Pro: Fotos, Dual-Kamera und Pro-Regler ok; High-Speed scheiterte mit `No available output size is found for VideoCaptureConfig` (CameraX schneidet Video-, Vorschau- und 240-fps-Größen, die zuerst gemeldete Qualität lag nicht in der Schnittmenge), dadurch blieb „SlowMo aufnehmen“ grau. Neu: `HighSpeedPlanner` probiert FHD → HD → Rest, je mit 16:9-Vorschau und ohne Vorschau, und meldet alle Fehlversuche im Report; bei Totalausfall kehrt der Tab zur normalen Vorschau zurück. 360°-Testbild ist in Immich korrekt als `EQUIRECTANGULAR` erkannt (DB geprüft).

- **2026-11-23 (Spike: echte 240-fps-Zeitlupe am Pixel 9 Pro, Refs #20):**
  Per WLAN-adb am Pixel getestet: CameraX 1.6.2 verwirft High-Speed mit Vorschau (`No available output size`, obwohl Video, Vorschau und Sensor 1920×1080 anbieten), `setResolutionSelector()` ist im High-Speed-Modus verboten, und ohne Vorschau hängt CameraX eine 640×480-Hilfsfläche an, sodass keine Bilder ankommen (`ERROR_NO_VALID_DATA`). `:spike` nutzt jetzt CameraX **1.7.0-alpha03**: Vorschau + 1080p @ [240, 240] bindet, Testclip 1983 Frames, 30-fps-Wiedergabe (8× Zeitlupe). Video-only-Fallback entfernt.

- **2026-11-23 (CI: wirklich gleicher Debug-Schlüssel für Telegram-APKs):**
  Jede CI-APK war mit einem frisch erzeugten Debug-Schlüssel signiert (Zertifikatsdatum = Build-Zeit), obwohl `ANDROID_DEBUG_KEYSTORE_B64` nach `~/.android/` geschrieben wurde. Folge: Updates aus Telegram scheiterten mit „App nicht installiert“. Jetzt setzt `build.gradle` die Debug-Signatur explizit aus `CAMERA_APP_DEBUG_KEYSTORE`; die CI exportiert den Pfad nur, wenn der Schlüssel mit dem Standard-Alias `androiddebugkey` öffnet (sonst Warnung, Build läuft weiter). Lokal unverändert.

- **2026-11-23 (Neues Modul `:core-camera`, MVP, Closes #36):**
  Kamera-Motor nach ARCHITECTURE §3.1 (`CameraEngine`, `CameraAction`, `CameraUiState`, CameraX 1.7.0-alpha03, `minSdk 31`, ohne Compose): Vorschau binden, Front/Rück, Zoom, Foto, Video, 240-fps-Zeitlupe (mit Vorschau, FHD/FPS-Wahl per `HighSpeedPlanner`), Speicherung per MediaStore (Album-Name per Parameter). `CameraXCapabilityScanner` entdeckt Zoom, Linsen, High-Speed, Ultra HDR, RAW zur Laufzeit; `FakeCameraEngine` für JVM-Tests der Features. Gleiche Reducer-Logik für echte und Fake-Engine, 77 JVM-Tests, Gerätetest unter `androidTest`. Nicht enthalten: `sensorTelemetry`, Extensions, ConcurrentCamera, Pro-Werte.

- **2026-11-23 (Erste eigene App `:app-v2`, Closes #39):**
  Neues Modul `:app-v2` (`de.falkloewert.cameraapp.v2`, „Falks Kamera“, Material 3): Rechte-Ablauf, Vollbild-Sucher mit Pinch-/Stufen-Zoom, Foto/Video/Zeitlupe, Aufnahme-Timer, Kamerawechsel, Vorschaubild öffnet die Galerie, Snackbars und Hinweiskarte für Fehler, Glyphen-Drehung bei gesperrtem Hochformat. `:core-ui` an M3 angeglichen: echtes `darkColorScheme` aus dem Salbei-Seed `#A8DAB5` (Tonwerte mit material-color-utilities berechnet), komplette M3-Typografie, Formen, Abstände, `ModeBar` als Segmented-Button, Ripple am Auslöser.
  59 JVM-Tests (`FakeCameraEngine`), 0 Lint-Errors. CI-Artefakt `camera-app-v2-debug-apk` und Telegram-Auslieferung. Pixel-Abnahme steht aus.

- **2026-11-30 (`:app-v2` Zeitlupen-Tempo, Refs #42):**
  Zeitlupe wahlweise 4× oder 8× langsamer (`CameraAction.SetSlowMotionRate`, `slowMotionFps` im State, Raten aus den High-Speed-Profilen per `HighSpeedPlanner.rates`, Bind mit passendem FPS-Bereich, sonst dem besten). Knöpfe `1/4×` / `1/8×` oben im Sucher, nur bei echter Wahl. Feature 8 (Doppeltippen) in SPEC als erledigt geführt, alter PR #12 und Issue #11 geschlossen. Pixel-Abnahme steht aus.

- **2026-11-23 (`:app-v2` Praxistest-Befunde, Refs #41):**
  Auslöse-Feedback: Foto blendet den Sucher 150 ms schwarz aus, spielt den System-Auslöseton (`MediaActionSound`) und tickt per Haptik; Video-Start und -Stopp haben Ton und Haptik. Signal ist `triggerSeq` im `CameraUiState` (Start der Aufnahme, nicht das Speicherergebnis). Tippen auf den Sucher fokussiert und misst (`CameraAction.FocusAt(MeteringPoint)` aus `PreviewView.meteringPointFactory`, AF+AE, 3 s Auto-Cancel) mit Fokus-Ring (64 dp, Signalgelb); Doppeltippen wechselt die Kamera (nicht während der Aufnahme), Pinch bleibt.
  Sucher zeigt das gespeicherte Bild: Foto 3:4, Video und Zeitlupe 9:16, oben unter der Statusleiste (FIT statt Zuschnitt), Vorschau und `ImageCapture` mit gleichem Seitenverhältnis (4:3 bzw. 16:9, Zeitlupe weiter ohne `ResolutionSelector`). Fotos mit `CAPTURE_MODE_MAXIMIZE_QUALITY` und Ultra HDR (JPEG_R), wenn die Linse es meldet; bei abgelehntem Bind Rückfall auf JPEG.
  Zoom: Frontkamera bekommt ihren weitesten Wert (0,896 gibt 0,9×) als erste Stufe; Zeitlupe kennt nichts unter 1× (Reducer und Stufen). Neue JVM-Tests für Reducer, `FakeCameraEngine`, `ZoomStops`, `ScreenState`, ViewModel.
  Nach Opus-UI-Bewertung und Review: M3-Häkchen im Modus-Umschalter, „Zeitlupe“ im Aufnahme-Timer, Kamerawechsel während der Aufnahme ausgeblendet, aktiver Zoom in `primary`; Ultra-HDR-Rückfall pro Linse auch nach Aufnahmefehler; Video startet stumm (`withAudioEnabled(initialMuted = true)`) und schaltet den Ton nach 1 s an, weil Startton und Haptik sonst im Clip landen (am Pixel gemessen). Am Pixel 9 Pro geprüft: 4:3-Sucher, Ultra HDR mit Gain Map, Fokus-Ring, Doppeltippen, 0,9× vorn, Zeitlupe 8×. Falks Abnahme steht aus (PR #43).

- **2026-11-30 (`:app-v2` Zeitraffer, Closes #53):**
  Neuer Modus „Zeitraffer“ neben Zeitlupe, wenn die Linse Video aufnimmt (`supportsTimeLapse` aus der Capability-Discovery). Stärke `5×/10×/30×/120×` (Vorgabe 5×) per Chip oben, Wahl im `CameraStateReducer` (`SetTimeLapseFactor`, während der Aufnahme gesperrt). CameraX 1.7 hat keinen Zeitraffer: ein `OverlayEffect` (camera-effects) lässt nur jedes n-te Bild zum Encoder (`FrameSelector`, festes Raster), die Aufnahme landet erst im Cache und wird ohne Neukodierung auf 30 fps umgeschrieben (`TimeLapseClip`, MediaExtractor/MediaMuxer), dann in MediaStore als `FK_TLP_…mp4`. Ton aus, Auflösung wie Video. Timer zeigt `02:30 → 00:30`.
  SPEC §2: Feature 5 (Kamera umdrehen während Video, PR #47) und Feature 7 als erledigt markiert.

- **2026-11-30 (Feature 10: Helligkeit und Warm/Kalt am Fokus-Ring, PR #56, Closes #55):**
  Nach dem Tippen auf den Sucher stehen neben dem Fokus-Ring zwei eigene vertikale Regler (Canvas, Google-Kamera-Stil; M3 1.4 hat `VerticalSlider` nur intern). Helligkeit über CameraX `ExposureState`/`setExposureCompensationIndex`, Bereich pro gebundener Session (`CameraEvent.Bound`), Regler auf höchstens ±2 EV begrenzt (Pixel meldet ±4, −4 ist schwarz). Warm/Kalt über Camera2-Interop: AWB aus, letzte Auto-Gains rot/blau um bis zu ±0,15 Blenden verschoben (am Pixel 9 Pro gemessen, 0,4 war viel zu stark) (`WarmthGains`), nur bei `MANUAL_POST_PROCESSING` und nicht in Zeitlupe oder Nacht. Werte gelten bis zum nächsten Tippen, Modus-/Kamerawechsel oder Neubinden (Reducer, JVM-Tests).

- **2026-11-30 (Foto/Video-Umschalter und Bedien-Landkarte):**
  Unter dem Auslöser ein Foto/Video-Umschalter (DESIGN-SYSTEM §6.5), die Modusleiste zeigt nur die Modi der gewählten Welt; Video merkt sich den letzten Untermodus. Neu `ControlMap` als einzige Wahrheit, welcher Modus zu welcher Welt gehört und welches Bedienelement wo erscheint; der Bildschirmzustand fragt sie vor jedem Element, `ControlMapTest` hält die Tabelle in DESIGN-SYSTEM §6.5a gleich. Regel in AGENTS.md: neue Bedienelemente zuerst in die Landkarte.

- **2026-11-30 (Branding: neutrale Schwarz-Weiß-Basis, PR #61, Closes #16):**
  Falks Entscheidung: erst schlichte Basis statt Marken-Look. M3-Schema `SchemeMonochrome` statt Salbei-Seed (`CameraBrandColors`, `cameraAccent` weiß; Aufnahme-Rot, Fokus-Gelb, Fehler bleiben farbig). Adaptive Icon: weiße 6-Lamellen-Blende auf Schwarz, Monochrom-Ebene aus derselben Geometrie. Alt-App: Shortcuts und BLE-Eintrag auf `de.falkloewert.cameraapp`, übersetzte „Open Camera“-Namen entfernt. App-Name bleibt „Falks Kamera v2“, Public-Name offen.

- **2026-12-01 (Große Abnahme und Zoom-Obergrenze, PR #62, Folgethemen #64):**
  Neuer Abnahme-Test `scripts/acceptance/`: UI-Rundgang per adb/uiautomator (Emulator auf docker01 und Pixel, Test-Tags = Namen der Bedien-Landkarte), Hardware-Matrix am Pixel (`AcceptanceMatrixDeviceTest`: jede Kamera × Modus × Tempo × Zoom-Stufe, misst Datei, Auflösung, fps, Länge, Helligkeit, Schärfe, aktives Objektiv), Bericht 🔴/🟡/🟢 (`report.py`). Ablauf in `.agents/skills/test-camera-app.md` §5.
  Befunde behoben: `LensClassifier` rechnet mit Sensorgröße und erkennt doppelt gemeldete Sensoren (Tele 4,5× statt 2,6×); Zoom endet 2× hinter dem längsten Objektiv, Zeitlupe und Pixel-Frontkamera bei 2× (vorher 10× rein digital). AGENTS.md: Gegenspieler vor jedem Feature, Testen in Stufen. Fokus-Ring und Regler mit dunkler Kontur; Zeitlupe 120 fps gegen die Google-Kamera geeicht (gleich scharf).

- **2026-12-01 (Einstellungs-Blatt Meilenstein 1):**
  Knopf links neben dem Foto/Video-Umschalter öffnet ein Blatt (M3-Standardteile, Optik folgt mit der Designsprache). Foto: Timer (Aus · 3 · 5 · 10 s, Countdown im Sucher, Auslöser bricht ab, Modus-/Kamerawechsel und App-Wechsel auch), Seitenverhältnis 4:3 · 16:9 (Sucher folgt dem Bildformat, das die Sitzung wirklich liefert), Blitz Aus · Auto · An. Video: Auflösung nach Kamera (ab FHD), Taschenlampe (auch während der Aufnahme, folgt dem Kamerawechsel). Blitz und Taschenlampe nur bei Linsen mit Blitz (`hasFlashUnit`), Nacht schlägt Blitz.
  Bewusste Vereinfachung gegenüber DESIGN-SYSTEM §6.6: Nacht bleibt in der Kopfzeile, Blitz eigene Zeile (statt gemeinsamer Zeile „Mehr Licht“). Timer, Verhältnis, Blitz und Auflösung überleben Neustarts (SharedPreferences, ein gesetzter Timer steht als Abzeichen am Knopf); die Taschenlampe nicht, Verlassen der App schaltet sie aus. Neue Einträge in der Bedien-Landkarte.

- **2026-12-01 (Mehr Licht: Nichts · Auto-Nacht · Blitz an):**
  Falks Entscheidung nach dem Vorbild der Google-Kamera: Nacht-Schalter und Blitz-Zeile werden eine Zeile „Mehr Licht“ im Einstellungs-Blatt (drei Symbole, Standard Auto-Nacht, wird gespeichert). „Nacht immer an“ und „Blitz Auto“ entfallen. Auto-Nacht misst das Umgebungslicht (Sensor vorn, dunkel unter 10 lx, hell über 40 lx, 1,5 s stabil, danach 5 s Haltezeit) und bindet den Foto-Sucher in die Nacht-Extension; die Kopfzeile zeigt dann „Nacht“ (Bedien-Landkarte: `NIGHT` ist jetzt Anzeige, `LIGHT` ersetzt `FLASH`). Der Wechsel wartet auf Countdown und laufendes Foto, beim Umschalten ist der Sucher kurz schwarz und Helligkeit/Warm-Kalt stehen wieder neutral. Eine Linse, deren Nacht-Sitzung scheitert, meldet das jetzt im Zustand (`nightRefused`) und wird nicht mehr neu gebunden. Kamera-Belichtung statt Lichtsensor geht nicht: in der Nacht-Sitzung liefert CameraX keine Aufnahme-Ergebnisse an die App.

- **2026-12-01 (Echtheits-Check und „Nicht bewiesen“ im PR):**
  Neuer Workflow `pr-scope.yml` mit `scripts/pr-scope.sh`: ein Kommentar pro PR (wird bei jedem Push aktualisiert) listet Produktionscode, Doku und getrennt die geänderten Prüf-Dateien (Tests, CI, Build, Prüf-Skripte, Lint, Prüfgrenzen). Blockiert nichts. PR-Vorlage: „Test am Pixel nötig?“ wird Pflichtabschnitt „Nicht bewiesen“, gespeist aus `docs/testing-boundaries.md` Stufe 3 (auf `app-v2` aktualisiert). Idee aus glass-factory Kit v1.7.0 (Integrity-Stufe, „Unproven Scope“), ohne dessen Web-Kit.

- **2026-12-01 (Feature 3 Dual-Kamera, PR #67, Closes #58):**
  Modus „Dual“ in Foto und Video (`ConcurrentCamera` + `CompositionSettings`, nur bei gemeldetem Front+Back-Paar). Blase als Kapsel, in alle Ecken ziehbar (live, auch beim Filmen), Doppeltippen tauscht, Zoom nur auf dem großen Bild (Falk). Dual-Foto = Vorschau-Schnappschuss. Zustand im Reducer (`dual`, `bubbleCorner`), `ControlMap` jetzt mit `ScreenMode`. Gerätebefund Pixel 9 Pro: CameraX dreht vor dem Zusammensetzen; beim Tausch erst die alte Bindung schließen, sonst meldet CameraX die Kameras sekundenlang als belegt.

- **2026-12-01 (Dual-Kamera: Fixes nach Falks Test, Refs #58):**
  Schnelle Wechsel überlagerten sich (Kamera hing); ein Dual-Wechsel wartet jetzt auf den vorigen. Blase unten lag unter den Bedienknöpfen und war nicht mehr greifbar, Touch-Fläche und Zeichnung liefen auseinander: Blase bleibt über den Knöpfen, Ruhelage kommt aus dem Zustand. Neu: Tauschen während der Aufnahme (nur Komposition, Clip läuft weiter, Zoom bis zum Stopp aus).

- **2026-12-01 (Dual: Hänger, Zoom nach Tausch, Blase ganz unten, PR #74, Refs #73):**
  Schneller Foto/Dual-Wechsel ließ CameraX 1.7.0 abstuerzen (Nacht-Sitzung vor dem ersten Bild geschlossen, NPE im Kamera-Thread, danach Pixel-HAL-Abbruch); ein Rebind wartet jetzt aufs erste Vorschaubild. Nach dem Tausch beim Filmen zoomt das große Bild per Ausschnitt (1x bis 3x). Untere Blasen-Ecken wieder ganz unten hinter den Knöpfen, die beim Ziehen durchsichtig werden (Falks Entscheidung).

- **2026-12-01 (Dual stabil bei schnellem Wechsel, PR #75, Refs #73):**
  Foto ↔ Dual im Dunkeln am Pixel nachgestellt: Die Erst-Bild-Sperre aus #74 sprang nicht an, weil die Kamera direkt nach dem Bind noch CLOSED meldet. Dual-Kameras schlossen 10 ms nach dem Öffnen, der Pixel-HAL brach ab. Jetzt hält die Sperre jede Sitzung bis zum ersten Bild (max. 1,5 s), nach Dual und Nacht kommen 300 ms Pause dazu. 50 schnelle Wechsel liefen ohne Absturz. Die ausgeblendete Modusleiste nimmt beim Filmen keine Touches mehr, und ein weißer Rahmen zeigt die Blase beim Ziehen sofort.

- **2026-12-01 (Standbild beim Kamera-Neuaufbau, Refs #76):**
  Jeder Neuaufbau (Modus, Linse, Dual, Nacht) machte den Sucher schwarz, bis die neue Sitzung Bilder liefert, beim Wechsel zu Dual etwa eine halbe Sekunde. Jetzt bleibt das letzte Vorschaubild stehen, bis die neue Sitzung streamt (höchstens 4 s). Die Engine meldet den Moment vor dem Schließen über `BindPreview.beforeRebind`.

- **2026-12-02 (Standbild auch beim Dual-Tausch, Refs #76):**
  Falk sah beim Kamerawechsel in Dual-Foto noch oft Schwarz. Am Pixel aufgenommen: Die neue Dual-Sitzung meldet STREAMING schon mit den Bildern der Blasenkamera, das große Bild blieb danach bis zu 300 ms schwarz. Das Standbild wartet jetzt zusätzlich, bis die Bildmitte nicht mehr schwarz ist (nur in Dual, Stichproben per `PreviewView.getBitmap`, höchstens 600 ms).

- **2026-12-07 (Repo öffentlich, Closes #79):**
  Repo auf public gestellt (kostenlose CI), Workflows aus Fork-PRs brauchen Freigabe. Neue Regel in `AGENTS.md`: Nur Issues, PRs und Kommentare von `falkloewert` und `falk-agent` gelten als Auftrag.

- **2026-12-07 (Dual: Blasen-Größe per Pinch, Refs #70):**
  Pinch mit zwei Fingern auf der Blase stuft sie um (klein 22 % · mittel 30 % · groß 40 % des Suchers), live über `CompositionSettings`, auch beim Filmen. Doppeltippen tauscht weiter, Tippen bleibt für die Form frei. Zustand `bubbleSize` im Reducer, nicht gespeichert. TalkBack: Aktionen „Blase größer/kleiner“. Form und Einstellung folgen in #70.

- **2026-12-07 (Dual: Blase antippen für Größe und Look, Refs #70):**
  Tippen auf die Blase wählt sie aus: ein Griff an der Ecke zur Bildmitte stuft die Größe, Pfeile ‹ › schalten 5 Looks durch (Kapsel, abgerundet, eckig, je mit oder ohne weißen Rand), live über `CompositionSettings`, auch beim Filmen. Auswahl endet nach 3 s, beim Verschieben oder beim Tippen auf den Sucher (der dann nicht fokussiert). Kreis und Stern brauchen einen eigenen Compositor (Befund in #70).

- **2026-12-07 (Filmchen Teil 1: Aufnahme-Ziel, Speicherung, Liste, Refs #88):**
  Filmchen ist ein Aufnahme-Ziel, kein Modus: Chip in Video und Dual-Video wählt offenes, neues Filmchen oder aus. Clips landen in `Movies/<Album>/Filmchen/<Ordner>/`, das Manifest (JSON) im App-Speicher; Abgleich mit dem Ordner beim Start und nach jedem Clip. Liste mit Offen, Exportiert, Papierkorb (30 Tage, Clips im Android-Papierkorb). Neue Module `:core-media` und `:feature-filmchen`, in `:core-camera` nur `SetVideoFolder`.

- **2026-12-08 (Filmchen Teil 1, Qualitätsloop 4 Runden, PR #92, Refs #88):**
  Stift im Chip-Blatt benennt direkt um, der Name ist markiert. Chip „an“ weiß gefüllt mit „· N Clips“, Aufnahme-Pille zeigt den Filmchen-Namen. Im Blatt steht „Aus“ oben, „Alle Filmchen“ in der Titelzeile. Der Name kommt aus dem Ordnerdatum (über Mitternacht stabil), Umbenennen verschiebt nicht. Im Papierkorb stellt nur das Menü wieder her. Ein kaputtes Manifest wird als `.broken` beiseitegelegt statt überschrieben.

- **2026-12-08 (Filmchen Teil 2: Mini-Editor, Closes #89):**
  Tipp auf ein Filmchen öffnet den Editor (Entwurf „A+“, Demo `~/vorschau/filmchen-editor/`), „Weiterfilmen“ wandert ins ⋮-Menü und als Kamera-Knopf in den Editor. Zeitleiste mit fester Abspiel-Linie, Zoom, Einzelbild-Schritt und Einrasten; Teilen, Trimmen per Griffe, Sortieren per Langdruck, Ton aus und „Ganz zeigen“ pro Stück, Format automatisch oder fest, Galerie-Videos per Photo Picker (nur verknüpft), Ablage „Entfernt“, Rückgängig/Wiederholen für alle Schritte. Vorschau mit Media3 ExoPlayer 1.11.1. Manifest abwärtskompatibel erweitert (`FilmchenClip` = Stück, `removed`, `format`); Löschen trifft nur eigene Aufnahmen. Gegenprüfung vor dem Bau (13 Einwände, alle übernommen außer CompositionPlayer: ExoPlayer ist stabil, der Export in #90 schneidet exakt).

- **2026-12-08 (Filmchen Teil 3: Export, Closes #90):**
  „Exportieren“ im Editor (oben rechts, Format-Chip zeigt nur noch „9:16“) und im ⋮-Menü der Liste, Blatt mit „Film“ (1080p-MP4 über Media3 Transformer, H.264, exakt stumme Stücke über `setRemoveAudio` mit erzwungenem Ton-Gleis) oder „Für Schnitt-Apps“ (`Schnitt-Apps/<Name>/01.mp4 …`). Fortschritt im Blatt, Abbrechen, Foreground-Service mit Benachrichtigung, danach Teilen/Ansehen. Neuer Export ersetzt den alten derselben Art (Papierkorb). Liste „Offen / Fertig / Papierkorb“: „Fertig“ ist aus einem Inhalts-Schlüssel abgeleitet (`ExportRecord` je Art statt `exportedAt`), jede Änderung führt zurück nach „Offen“. Gegenspieler vorab (Opus): Exporte aus `sameContent` raus, Ergebnis überlebt das ViewModel, sicheres Ersetzen, Namen ohne Pfad/Punkt.

- **2026-12-08 (Filmchen 4: Knopf, Zeitlupe/Zeitraffer, Stereo, „Beste“, Closes #95):**
  Filmchen-Knopf statt Chip: rund, rechts neben dem Foto/Video-Umschalter (`Place.DOCK_RIGHT`), in allen Video-Modi, an mit Clip-Zahl; die Kopfzeile bleibt Nacht, „Kein Ton“ und den Stärken. Zeitlupe und Zeitraffer gehen ins Filmchen (Ordner gilt für jede Aufnahme). Aufnahme in Stereo (`setTargetAudioChannelCount(2)`, Video und Dual), Film immer Stereo (`ChannelMixingAudioProcessor`, Mono auf beide Seiten) und jedes Stück endet mit seinem Bild (Ton-Überhang der CameraX-Clips, #90). Export-Blatt: „1080p · zum Teilen“ / „Beste · 4K“, wenn ein Stück schärfer ist und der Encoder das Format kann, Wahl gemerkt. Demo `~/vorschau/filmchen-fotos/`; Fotos folgen in #96.

- **2026-12-08 (Filmchen 5: Fotos im Filmchen, Closes #96):**
  Filmchen-Knopf auch in Foto und Dual-Foto (`ControlMap`); Fotos gehen in `Pictures/<Album>/Filmchen/<Ordner>/`, nicht ins normale Album. Kamera: `videoFolder` heißt `captureFolder` und gilt für alle Aufnahmen, `CameraResult.Saved.subfolder` meldet den tatsächlich benutzten Ordner. Foto-Stück mit Standzeit (3 s, als `endMs`), im Editor ‹ › in 0,1-s-Schritten mit Wiederholen beim Halten, rechter Griff, „Leichter Zoom“ pro Foto; Teilen und Ton am Foto gesperrt; Galerie-Import nimmt Fotos und Videos. Export: Foto als Standbild mit Stille im Film, als stummes MP4 seiner Standzeit für Schnitt-Apps. Nach dem Auslösen fliegt das Vorschaubild in den Filmchen-Knopf oder ins Galerie-Vorschaubild (`CaptureFlight`). „In Galerie“ später (#98).

- **2026-12-11 (Filmchen 6: „In Galerie“, Closes #98):**
  Neues Editor-Werkzeug „In Galerie“ am gewählten Stück (Foto und Video, nur bei eigener Aufnahme im Filmchen-Ordner): die Datei wandert per MediaStore `RELATIVE_PATH` ins normale Album (gleiche URI, keine Kopie, belegter Name: MediaStore hängt selbst „(1)“ an), das Stück bleibt im Film. Im Manifest gilt der Clip danach als `imported` (kein neues Feld, alte Manifeste unverändert lesbar), das Löschen des Filmchens lässt ihn stehen. Kein Editor-Schritt: der Editor lädt danach neu, Rückgängig beginnt von vorn.
  Nachbesserung (Review): Löschen schickt nur Clips in den Papierkorb, die noch im Ordner des Filmchens liegen (scheitert das Speichern nach dem Verschieben, bleibt die Datei im Album unangetastet, der Editor meldet den Fehler); Werkzeugleiste umbricht statt Beschriftungen zu kürzen (sieben Werkzeuge auf 412 dp); „In Galerie“ ohne gewähltes Stück gedimmt; eigene Namenslogik entfernt, MediaStore löst Namenskollisionen selbst.

- **2026-12-11 (Blase merken, Looks wählen, Randfarbe, Refs #70):**
  Größe und Look der Dual-Blase überstehen den App-Neustart (`CaptureSettings` → `StoredSettings`, unbekannte Werte fallen einzeln auf den Standard). Im Einstellungs-Blatt (nur Dual) wählt man, welche der 5 Looks die Pfeile durchschalten (mindestens einer bleibt, ein abgewählter aktueller Look springt weiter), und die Randfarbe (Weiß, Blau, Grün, Violett, nie Gelb oder Rot), live auch beim Filmen. Kreis/Stern bleiben offen.

- **2026-12-11 (Statusleiste aus, Zoom als eine Pille, PR #108, Refs #63):**
  Die Android-Statusleiste (Uhr, Akku, Meldungen) ist nur auf der Kamera-Seite ausgeblendet, ein Wisch vom oberen Rand holt sie kurz zurück; Filmchen-Seiten und Berechtigungsseite behalten sie, Einstellungs-, Filmchen-Blatt und Umbenennen blenden sie ebenfalls aus. Der Platz oben bleibt in Höhe der Leiste reserviert (`cameraTopInsets`), nichts springt. Zoom-Stufen als eine Kapsel (`ZoomPill`, DESIGN-SYSTEM §6.3), 48-dp-Zellen, aktive Stufe weißer Kreis; Stufen und Werte unverändert.

- **2026-12-11 (Umschalter ohne Neuzeichnen pro Bild, PR #109, Refs #81):**
  Foto/Video-Umschalter liest die Knopf-Animation in der Layout-Phase (`offset { }`), `SharedPreferences.edit { }` (KTX); Verhalten gleich, Lint-Warnungen app-v2 10 → 8.

- **2026-12-11 (Qualitätsloop über die Nacht-PRs #104–#109):**
  `FilmchenMedia.clipsIn` wirft bei einem `null`-Cursor statt eine leere Menge zu melden: vorher galt ein Wiederherstellen ohne MediaStore-Antwort als gelungen, die Clips blieben im System-Papierkorb und wären nach 30 Tagen gelöscht worden. Scheitert das Löschen eines Filmchens, wird das Aufnahme-Ziel auf Platte zurückgeschrieben. Der Umriss beim Ziehen der Dual-Blase hat die gewählte Randfarbe statt immer Weiß. Agenten-Regel: am Pixel nie deinstallieren oder `pm clear` ohne Datenprüfung (#111).

- **2026-12-11 (Filmchen: „Hinzufügen“ und „In Galerie speichern“ als Kopie, Closes #116):**
  Editor-Werkzeug „Galerie“ heißt „Hinzufügen“ und fragt: Aus der Galerie (Photo Picker) oder Mit der Kamera (Weiterfilmen in dieses Filmchen, bisheriger Weg über `FilmchenController.choose`). Der Kamera-Knopf oben im Editor weicht einem ⋮-Menü.
  „In Galerie“ (Verschieben, #98/#105) ist ersetzt durch „In Galerie speichern“: `FilmchenController.saveToGallery` kopiert per `FilmchenMedia.copyToAlbum` (ganzes Filmchen aus ⋮ in der Liste, ein Stück aus ⋮ im Editor) die Originale nach `Movies|Pictures/<Album>/<Name>/`; die Kopien hängen nicht am Filmchen. Entfernt: `moveToGallery`, `GalleryMove`, `Filmchen.inGallery`, `moveToAlbum`. Alte Manifeste mit verschobenen Clips (`imported`) bleiben lesbar. `ownClipsHere` bleibt: es schützt auch Clips, die den Ordner anders verlassen haben.
- **2026-12-11 (Filmchen überleben eine Neuinstallation, PR #120, Refs #111):**
  Filmchen-Sicherung `Documents/Falks Kamera/Filmchen-Sicherung.json` (Manifeste, Aufnahme-Ziel, Einstellungen), nach jeder Änderung geschrieben. Nach einer Neuinstallation holt die Karte „Filmchen von früher gefunden“ sie zurück (Medienberechtigung, Dateidialog, pro Ordner, schon neu Aufgenommenes wird angehängt). Auch nach gelöschten App-Daten. Alte Clips fragen beim Löschen und Wiederherstellen die Systembestätigung; ein Nein lässt den Schritt ganz scheitern.

- **2026-12-11 (In Galerie speichern ohne Unterordner, Refs #116):**
  Kopien landen direkt in `Movies|Pictures/Falks Kamera/` statt in einem Ordner je Filmchen-Name (Falk: sonst entsteht bei jedem Speichern und nach jedem Umbenennen ein neuer Ordner). `FilmchenMedia.copyToAlbum` ohne `subfolder`.
- **2026-12-11 (Filmchen-Editor: Steuerzeile wie Snapchat, Refs #128):**
  Zeile über der Zeitleiste liegt auf deren Sekunden-Band: links `0:03/0:33`, Mitte ‹ Play › (Play aus der Vorschau-Ecke hierher), rechts ↶ ↷. Zoom-Knöpfe −/+ weg (zwei Finger bleiben), Werkzeug „Hinzufügen“ wird zum „+“ am Ende der Zeitleiste, jedes Stück zeigt unten links seine Länge. Gesamthöhe von Zeile + Zeitleiste unverändert, die Vorschau bleibt gleich groß.
- **2026-12-11 (Filmchen-Editor: Name antippen zum Umbenennen, Refs #124):**
  Tipp auf den Namen in der Kopfzeile öffnet `RenameFilmchenDialog` aus der Liste. `FilmchenController.replace` übernimmt den aktuellen Namen: ein Umbenennen bei offenem Editor ist kein Konflikt, und Rückgängig stellt den alten Namen nicht wieder her (`FilmchenControllerTest`).
- **2026-12-11 (Filmchen-Karte: Schalter, Ziel, Pfeil in den Editor, Refs #127):**
  `FilmchenSheet`: Schalter an/aus statt der Zeilen „Neues Filmchen“/„Aus, normal speichern“; Einschalten wählt ein neues Filmchen (entsteht erst mit dem ersten Clip). An: „Aufnahmen speichern in“ mit Neu zuerst und den offenen. Neben dem Stift ein Pfeil, der den Editor direkt öffnet (`openFilmchenEditor(alone = true)`, Zurück führt zur Kamera).

- **2026-12-11 (Telegram-Anbindung entfernt):**
  Falk hat Telegram für die App nie genutzt, APKs installiert der Agent per adb. Entfernt: `pr-notify.yml`, Telegram-Ping in `quality-milestone.yml`, Bot (`telegram-bot.py`, Test, Dockerfile, Compose-Dienst) und `notify-telegram.sh`. Gemeinsamer Debug-Keystore bleibt. Sammelbot (loewert-lab-ops) hat einen eigenen Bot und ist nicht betroffen.

- **2026-12-11 (Schnell-Leiste oben rechts, Closes #125):**
  Neue Leiste oben rechts für Foto und Video (`Rail.kt`, `RailState`, `ControlMap`-Orte `RAIL`/`RAIL_MORE`): Licht (Blitz in Foto, Taschenlampe in den Video-Modi), Nacht (nur Foto, gefüllt, wenn Nacht läuft), Dual als Schalter, Filmchen (aus dem Dock rechts); hinter dem Pfeil Timer (Tippen schaltet durch) und neu Raster (gespeichert). Licht und Nacht bleiben ein Feld `CaptureSettings.light`. Modus-Zeile nur noch Aufnahme-Arten, Dual bleibt beim Foto/Video-Wechsel an; Nacht-Anzeige der Kopfzeile, `TORCH` und „Mehr Licht“ im Blatt entfallen, Zeitlupe hat kein Blatt mehr. Entscheid aus #63 („Nacht als Modus“) überholt.

- **2026-12-11 (Licht vorne und bei Dual, Closes #123):**
  Frontkamera (Foto und Video) und Dual: Ringlicht (Symbol Taschenlampe), die Flächen um den Sucher weiß, das Bild bleibt ganz, Helligkeit voll; bei Dual dazu die Taschenlampe, wenn die hintere Kamera das große Bild ist (jetzt auch in Dual-Foto). Sitzt sie in der Blase, bleibt nur das Ringlicht: CameraX steuert bei der Komposition nur die Kamera des großen Bilds (am Pixel gemessen, Falk wählte Ringlicht statt Umbau). Ein Bildschirm-Blitz (CameraX `FLASH_MODE_SCREEN`) war gebaut und flog nach Falks Test raus: er blendet, Dauerlicht ist besser. Kein neues Feld: `torch` (`CameraStateReducer.ringLightActive`). Mehr Log unter `CameraXEngine` (Zustandswechsel, Ereignisse, Ablehnungen, Kamera- und Bindefehler). Nacht bei Dual bleibt aus (Schnappschuss der Vorschau).

- **2026-12-11 (Kein Nacht-Video, Closes #126, PR #130 geschlossen):**
  Gebaut und am Pixel 9 Pro gemessen: Auto-Nacht im Video mit fester Bildrate 15 fps (`CONTROL_AE_TARGET_FPS_RANGE`, Pixel bietet mindestens 15) plus Rauschunterdrückung `HIGH_QUALITY`, Clip nachweislich 15 statt 30 fps. Falks Vergleich: kaum heller, der Bildverlust lohnt nicht. Darum verworfen; im Dunkeln hilft im Video nur die Taschenlampe (dazu Helligkeit am Fokus-Ring). Weitere Wege geprüft und verworfen: weniger als 15 fps bietet das Pixel nicht; Google „Nachtsicht-Video“ rechnet in der Cloud (Video Boost); CameraX-Night-Extension nur für Fotos; eigenes Mehrbild-Entrauschen (GPU-Effekt mit Bildausrichtung) wäre ein großes Eigenprojekt mit unsicherem Ergebnis. Code bleibt auf Branch `feat/126-nacht-video`, falls das Thema wiederkommt.
- **2026-12-11 (Nachbesserung nach Falks Durchsicht, Refs #128 #127):**
  Steuerzeile zeigt wieder die genaue Zeit (`0:03,27`, Gesamt klein darunter), damit ein Bildschritt sichtbar ist. Filmchen-Karte zeigt die Liste auch bei ausgeschaltetem Schalter: Auswahl ausgegraut (Tipp schaltet mit diesem Ziel ein), Stift und Editor-Pfeil bleiben bedienbar.
- **2026-12-11 (Zweite Durchsicht am Pixel, Refs #128 #127):**
  ‹ › springt genau ein Bild in der Bildrate des Clips (`ClipInfo.frameMs` aus `METADATA_KEY_VIDEO_FRAME_COUNT`, `frameStep` auf dem Bildraster, `FrameStepTest`). Sekunden-Marken unter den Stücken statt hinter den Knöpfen. Karte: Schalter fest oben, Liste höchstens 2,5 Zeilen mit Scroll-Leiste, „Alle Filmchen“ nur noch als letzte Zeile (sonst wären Papierkorb und Sicherung nach Neuinstallation unerreichbar, bis #117); Editor aus der Karte führt mit Zurück zur Filmchen-Liste.
- **2026-12-12 (Filmchen-Karte zieht beim Scrollen nicht mehr mit, Refs #127):**
  Die Liste behält Scrollen und Wischen über ihren Rand hinaus (`KeepScroll`), die Karte öffnet gleich ganz; sie bewegt sich nur, wenn man sie selbst zieht.
