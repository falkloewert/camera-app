# Architektur & Modul-Landkarte (`camera-app`)

> **Verbindliche Architektur-Referenz für den Neubau (Option C → B, beschlossen 2026-11-21).**
> Ersetzt die veraltete Diagramm-Notiz (archiviert unter [`docs/archive/architecture-diagrams.md`](archive/architecture-diagrams.md)).
> Produktziele: [`docs/SPEC.md`](SPEC.md) · UI-System: [`docs/DESIGN-SYSTEM.md`](DESIGN-SYSTEM.md) · Audit: [`docs/ARCHITECTURE-AUDIT.md`](ARCHITECTURE-AUDIT.md).

---

## 1. Status Quo vs. Ziel-Architektur

| Phase | Module im Repo | Rolle |
|---|---|---|
| **Heute** | `:app-v2` (Kotlin/Compose, Issue #39) · `:spike` (Kotlin/Compose/CameraX, PR #21) · `:core-camera` (CameraX 1.7.0, speichert Fotos/Videos/Zeitraffer selbst per MediaStore) · `:core-ui` · `:core-media` (nur Filmchen-Datenmodell, Manifest, Papierkorb, Sicherung `FilmchenBackupFile`) · `:feature-filmchen` (Filmchen-Liste, Editor, Export) | `:app-v2` (`de.falkloewert.cameraapp.v2`, „Falks Kamera v2“, Material 3) ist die eigene Kamera-App auf `:core-camera`/`:core-ui` (Stand 2026-12-24, #262: `:app` ist entfernt, `:app-v2` und die Package-ID bleiben unverändert); `:spike` misst reale Pixel-9-Pro-Fähigkeiten (`de.falkloewert.cameraapp.spike`). |
| **Panorama (#244)** | `:feature-panorama360` · `rust/panorama-stitcher/` (Issue #23) | Eigenständiger, offline getesteter Rust-Stitching-Kern für Vollauflösungs-Panorama & 360°-Photo-Sphere. |
| **v2-Neubau (Ziel)** | `:app-v2`, `:feature-*`, `:core-*` + `rust/panorama-stitcher/` | **100 % eigener Code**, `minSdk = 31`, Public-Ready. Die Alt-App `:app` (Java, Open-Camera-Fork, GPLv3) ist seit #262 entfernt; ihr Stand liegt im Git-Tag `v1-opencamera-archive` und in der Git-Historie. |

---

## 2. Ziel-Modul-Landkarte (Gradle + Rust-Workspace)

Abhängigkeiten zeigen streng **von oben nach unten**. Feature-Module hängen **nie** voneinander ab — so können mehrere KI-Agenten konfliktfrei in parallelen Git-Worktrees arbeiten.

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│  :app-v2  (App-Hülle: Navigation, DI, Permissions, Branding/Icon #16)       │
└───────────┬──────────────────┬───────────────────┬──────────────────────────┘
            │                  │                   │
 ┌──────────▼────────┐ ┌───────▼─────────┐ ┌───────▼──────────┐ ┌────────────┐
 │ :feature-camera   │ │ :feature-       │ │ :feature-dualcam │ │ :feature-  │
 │ Foto, Video,      │ │  filmchen       │ │ Selfie-Bubble +  │ │ panorama360│
 │ Zeitlupe/Raffer,  │ │ Projekte, Trash,│ │ Zoom großes Bild │ │ Voll-Pano  │
 │ Pro-Panel, Fokus, │ │ Mini-Editor,    │ │ (ConcurrentCam)  │ │ + 360° +   │
 │ Doppeltippen (#11)│ │ Media3 / CapCut │ │                  │ │ Viewer     │
 └──────────┬────────┘ └───────┬─────────┘ └───────┬──────────┘ └──────┬─────┘
            │                  │                   │                   │
            ▼                  ▼                   ▼                   │
┌──────────────────────────────────────────────────────────────────┐   │
│  :core-ui  (Jetpack Compose Material 3 – reines UI, kein Kamera- │   │
│  zugriff! Shutter, ZoomWheel, ProPanel, SettingsSheet, Leveler,  │   │
│  Drehmodell, Schwarz-Weiß-Theme – Spec: docs/DESIGN-SYSTEM.md)         │   │
└───────────────────────────────┬──────────────────────────────────┘   │
                                │  Fester Vertrag:                     │ JNI /
                                │  CameraUiState + CameraAction        │ C-ABI
            ┌───────────────────┴───────────────────┐                  │
            ▼                                       ▼                  ▼
┌──────────────────────────────┐  ┌────────────────────────────┐  ┌──────────┐
│ :core-camera                 │  │ :core-media                │  │ rust/    │
│ CameraX 1.7 + Camera2Interop │  │ MediaStore, EXIF,          │  │ panorama-│
│ Extensions, Ultra HDR,       │  │ GPano-XMP, Media3          │  │ stitcher/│
│ HighSpeedVideoSessionConfig, │  │ Transformer/ExoPlayer,     │  │ (NDK .so)│
│ ConcurrentCamera, Sensors,   │  │ Filmchen-JSON-Persistenz   │  │ Disk-    │
│ Capability-Discovery         │  │ & 30-Tage-Papierkorb       │  │ Streaming│
└──────────────────────────────┘  └────────────────────────────┘  └──────────┘
```

### Modul-Verantwortlichkeiten

| Modul | Sprache / Stack | Verantwortung | Darf NICHT enthalten |
|---|---|---|---|
| `:app-v2` | Kotlin, Compose | `MainActivity`, Top-Level-Navigation, DI-Verdrahtung, Laufzeitrechte, Adaptive Icon & Branding (#16) | Kamera-Logik, Stitching, direkte Camera2-Aufrufe |
| `:core-camera` | Kotlin, CameraX 1.7.0, Camera2Interop | Kamera-Lifecycle, dynamische `CameraCapabilities`, Extensions (`AUTO`/`HDR`/`NIGHT`/`BOKEH`), Ultra HDR, `HighSpeedVideoSessionConfig` (Vorschau + 240 fps erst ab CameraX 1.7.0-alpha03, 1.6.2 verwirft die Kombination am Pixel 9 Pro), `ConcurrentCamera`, manuelle Pro-Werte, Gyro/Orientierung/Wasserwaage | Compose/Android-Views, Farben, UI-Strings |
| `:core-media` | Kotlin, Media3 | `MediaStore`-Speicherung, EXIF-Orientierung, GPano-XMP-Injektion, Video-Trimming/Muxing (Media3 Transformer), Clip-Manifest-Speicher & 30-Tage-Papierkorb | Kamera-Sessions, Compose-UI |
| `:core-ui` | Kotlin, Jetpack Compose (M3) | Design-System-Tokens, `ShutterButton`, `ZoomWheel`, `ModeBar`, `SettingsSheet`, `ProPanel`, `RulerSlider`, Sucher-Overlays, Pixel-Drehmodell | `CameraX`-/HAL-Aufrufe, Disk-I/O, Business-Logik |
| `:feature-camera` | Kotlin, Compose | Foto, Video, Zeitlupe, Zeitraffer, Pro-Steuerung, Fokus-Tippen-Regler (#10), Doppeltippen-Flip (#11) | Direkte Camera2-Hacks (läuft über `:core-camera`) |
| `:feature-filmchen` | Kotlin, Compose, Media3 | Multi-Projekt-Liste, Clip-Aufnahme, Mini-Editor (Sortieren/Trimmen), 30-Tage-Papierkorb, Final-MP4- & CapCut-Ordner-Export | Eingriffe in normale Foto-/Video-Modi |
| `:feature-dualcam` | Kotlin, Compose | Front+Back-Vorschau/Aufnahme, Selfie-Bubble, Zoom auf das große Bild (Blase bleibt weit, SPEC §4.3) | Hardcodierte Pixel-Auflösungen (nutzt `CameraCapabilities`) |
| `:feature-panorama360` | Kotlin, Compose, JNI | Schwenk-/Kugel-Führung (Bewegungssensor), Frame-Capture direkt auf Disk, Auftrags-Warteschlange mit Vordergrunddienst, JNI-Aufruf an Rust-Kern, interaktiver 360°-Viewer | Java-Heap-Stitching von Vollauflösungs-Bitmaps |
| `rust/panorama-stitcher/` | Rust (2021+, `cargo-ndk`) | Disk-gestützte Vollauflösungs-Stitching-Engine: Proxy-Alignment, horizontale (360° + Drift-Ausgleich), vertikale (180° hochkant) & sphärische (360°) Projektion, Kachel-Blending, GPano-XMP-APP1-Writer, C-ABI/JNI-Fassade | Android-UI-Abhängigkeiten, unbegrenztes RAM-Buffering |

---

## 3. Verbindliche Schnittstellen (Verträge)

### 3.1 Kamera-Vertrag (`:core-camera` ↔ `:feature-*` / `:core-ui`)

Alle Features konsumieren ausschließlich unveränderliche Zustände und senden typisierte Aktionen:

```kotlin
interface CameraEngine {
    val capabilities: StateFlow<CameraCapabilities>
    val state: StateFlow<CameraUiState>
    val sensorTelemetry: StateFlow<LevelerState>   // Ziel, noch nicht gebaut (CameraEngine.kt TODO)
    fun dispatch(action: CameraAction)
}
```

- **`CameraCapabilities` (Capability-Discovery statt Pixel-Hardcoding):** Ermittelt zur Laufzeit verfügbare physische Linsen (`WW`/`NO`/`TE` inkl. realem FOV-Verhältnis), Zoom-Grenzen pro Kamera, unterstützte `ExtensionMode`s, Ultra-HDR-Support, High-Speed-Profile (120/240 fps), RAW-Support und `ConcurrentCamera`-Paare samt maximalen Auflösungen.
- **Schwere Sitzungen (Dual, Nacht-Extension, jede künftige mit zwei Kameras oder Extension):** Am Pixel scheitert der Kameradienst, wenn so eine Sitzung abgebaut oder neu aufgebaut wird, bevor die vorige fertig ist (Fehler 3, Kamera ~10 s weg; #185, Dual braucht >1,5 s bis zum ersten Bild, Nacht 0,1–0,4 s). Darum: (1) Die Engine bindet nacheinander, wartet aufs erste Bild und lässt schwere Sitzungen vollständig schließen (`CameraXEngine.bind`; ein `BindPlan`-Schlüssel überspringt nur im Zustand BOUND doppelte Anfragen für dieselbe Sitzung (neuer Zustand, der die Sitzung ändert, gehört in `BindPlan`, sonst wird seine Änderung als Duplikat übersprungen), und das letzte Vorschaubild friert die Oberfläche über `PreviewView.bitmap` ein (der rohe SurfaceView-PixelCopy-Pfad aus #199 schlug am Pixel 9 Pro mit `ERROR_SOURCE_INVALID` fehl, #238); die Übergangslogik `ViewfinderTransition` (#238) gilt für jeden Rebind, hält das Bild bis zum ersten nicht-schwarzen Vorschaubild der neuen Sitzung und ist JVM-getestet, der Emulator-Smoke prüft Moduswechsel auf schwarze Frames). (2) Die Oberfläche wartet nie auf die Kamera (Falk 2026-12-23): Der Reducer nimmt jeden Tipp auch bei `binding == BINDING` sofort als Wunsch an, der Knopf springt um. Allein die Engine schützt die Sitzung, sie führt den laufenden Bind zu Ende und baut danach nur den letzten Wunsch auf. Beim Ein- und Ausschalten von Dual bleibt die Kamera bis zum ersten Vorschaubild in `BINDING`. Bei sofortigem Weiterschalten läuft die Dual-Vorschau vor dem Abbau mindestens 500 ms, damit die zweite Kamera ihren Start abschließt. Dafür nutzt nur Dual die TextureView (`COMPATIBLE`). Bleibt das Bild im Vordergrund 4 s aus, kehrt die App mit Hinweis über den regulären Abbau zur Einzelkamera zurück (#283). Nacht: 10 schnelle Wechsel Foto/Nacht liefen am Pixel ohne Fehler (2026-12-16), weil die Sitzung schnell ihr erstes Bild hat. (3) Ein neuer Modus dieser Art braucht einen Reducer-Test, dass schnelle Tipps sofort zählen (Vorbild `DualCameraTest.rapidDualTapsFlipEveryTimeAndTheLastOneCounts`), und einen Gerätetest: 10× schnell umschalten, Protokoll auf `error 3` und `timed out` prüfen.
- **Testbarkeit:** `:core-camera` liefert ein deterministisches `FakeCameraEngine` (oder Test-Double-Artifact), sodass `:feature-*` und `:core-ui` hunderte Zustands-, Modus- und Compose-UI-Tests in Sekunden per `./scripts/check.sh` ohne echtes Gerät prüfen können.

#### Camera2-Spike Langzeit (#135, Pixel 9 Pro, Android 17, 19.12.2026)

Statische HAL-Angaben per `adb shell dumpsys media.camera -v 2` für die logischen Kameras. Beide melden MANUAL_SENSOR, READ_SENSOR_SETTINGS, MANUAL_POST_PROCESSING, BURST_CAPTURE, RAW, LOGICAL_MULTI_CAMERA und AF 0–5 inklusive Aus.

| Kamera | SENSOR_INFO_EXPOSURE_TIME_RANGE (ns) | Max. Frame (ns) | ISO | AE |
|---|---|---|---|---|
| 0 hinten | 26 345 – 16 000 001 084 | 16 000 001 084 | 22–11277 | 0–3 |
| 1 vorn | 68 360 – 1 000 000 628 | 1 000 000 628 | 54–19393 | 0–1 |

Die Dev-App liest hinten ebenfalls 16 000 001 084 ns als Obergrenze. Gemessen per `CaptureResult` im Test am 19.12. wurden 999 971 248 ns bei ISO 94 für Sterne und Sternspuren sowie 249 992 812 ns bei ISO 376 und 2× für Lichtspuren. Die vollen 16 Sekunden sind als Einzelbelichtung nicht erprobt. Seit dem 21.12. gibt es für Licht- und Sternspuren einen gemeinsamen Modus. Aus der anfänglichen Belichtungsmessung berechnet er die Einzelzeit bis 1 s und den ISO-Wert. Er übernimmt die Schärfe bei bestätigtem Autofokus und nutzt sonst unendlich. Pro Pixel bleibt der hellste Wert stehen. Die Gesamtdauer bestimmt der Nutzer. Kein Grenzwert aus der Tabelle steht im Code. Für Mittelwert und Aufhellen im verarbeiteten Bild reicht YUV_420_888 wie bei Astro. RAW wäre für lineare Sensordaten interessant und würde einen eigenen Entwicklungsweg erfordern.

### 3.2 Rust-Stitching-Vertrag (`:feature-panorama360` ↔ `rust/panorama-stitcher/`)

- **Prinzip „Disk first, RAM bounded“:** Kotlin speichert aufgenommene Vollauflösungs-Frames direkt als Dateien in einem Session-Arbeitsordner (inkl. Orientierungs-/FOV-Metadaten) — **niemals** als Liste voller `Bitmap`-Objekte im Java-Heap.
- **Build (#244)** Gradle startet CMake 3.22.1 mit NDK 29.0.14206865. `cargo-ndk` erzeugt pro ABI eine optimierte statische Bibliothek. `bridge.c` bindet den bestehenden C-Vertrag aus `panorama_stitcher.h` in `libpanorama.so` ein. Die reguläre Kamera gibt die Vorschau frei, dann bindet `PanoramaCamera` in `:core-camera` Preview und ImageCapture mit maximaler verfügbarer 4:3-Auflösung und `MINIMIZE_LATENCY` (der Qualitätsmodus fokussiert vor jedem Foto neu). Autofokus-Zustand und Fokus-Entfernung liest sie aus den Vorschau-Ergebnissen. Die Ausgabegröße bleibt unbeschränkt bis zur JPEG-Formatgrenze.
- **Senkrecht in engen Räumen:** Beim Kippen hebt der Arm das Handy mit. Nahes wandert dann bis zu 17° weiter als der Sensor meldet. Der Rust-Kern sucht deshalb entlang der Schwenkachse bis 18°, vertraut dort dem Bild statt dem Sensor, schätzt strukturarme Paare (Decke, Boden) aus den übrigen und lässt die Leinwand über 180° hinauswachsen, von genau unten bis genau oben.
- **Hintergrund:** `PanoramaQueue` rechnet auf einem eigenen Thread mit leicht gesenkter Priorität, `PanoramaService` (`mediaProcessing`, vor Android 15 `dataSync`) hält den Prozess am Leben. Unterbrochene Aufträge laufen beim nächsten Öffnen weiter.
- **Bildkern:** Eckpunkte zwischen Nachbarbildern, RANSAC und Bündelausgleich korrigieren Drehungen und Brennweite, ein minimaler Schnitt legt die Nähte dorthin, wo beide Bilder gleich aussehen. Das Budget ist ein Viertel des freien RAM (192 bis 640 MB), damit jedes Foto nur einmal dekodiert wird.
- **FFI-/JNI-Grenze:**
  - **Eingabe:** `StitchRequest` (Pfad-Liste der Eingabe-Frames + Sensor-Pose/FOV, Modus `HORIZONTAL | VERTICAL | SPHERE`, Zielpfad, maximales RAM-Budget).
  - **Fortschritt/Abbruch:** Synchroner Fortschritts-Callback auf dem Worker. Abbruch signalisiert das atomare Session-Token. Nur Abbruch und Freigabe teilen eine Sperre.
  - **Ausgabe:** Vollauflösungs-JPEG auf Disk. Panoramen ohne Rand: `crop_to_covered` verkleinert vor dem Rendern die Leinwand auf das größte von Bildern gefüllte Rechteck. Volle Runden behalten 360°, Kugeln bleiben unbeschnitten. Kugel und horizontale Projektion erhalten **GPano-XMP** (`ProjectionType="equirectangular"`, `UsePanoramaViewer="True"`, exakte `FullPano*`/`CroppedArea*`-Dimensionen) aus dem Rust-Kern. Die transversale Vertikalprojektion bleibt ein gewöhnliches Hochformat. Die Diagnose enthält Breite, Höhe, Laufzeit, geschätzten Speicherbedarf, Paarzahl und Status des Nahtausgleichs.
- **Offline-Qualitätssicherung:** Der gesamte Rust-Kern wird über `cargo fmt --check`, `cargo clippy -- -D warnings` und `cargo test` mit synthetischen Testbildern (horizontal, vertikal, 360°-Sphäre, XMP-Roundtrip, RAM-Budget) getestet — ohne Android-Gerät.

### 3.3 Medien- & Filmchen-Vertrag (`:core-media`)

- **`MediaRepository`** (Ziel, nicht gebaut; heute speichert `:core-camera` selbst, `MediaNaming.kt`, `TimeLapseClip.kt`): Einheitliches Speichern in `MediaStore` (Fotos, Videos, Zeitlupe/Zeitraffer, Panoramen, 360°), Thumbnail-Quelle für die Galerie-Vorschau, EXIF-/GPano-Writer.
- **Stabilisierte Vorschau (#236):** `FilmchenExporter.renderPreview` schreibt je Stück eine kleine Hilfsdatei (dieselbe Korrektur wie im Film, bis 720p, Tempo 1×, mit Ton) nach `cacheDir/stabilized-3/` (die Zahl steigt mit jeder neuen Rechenweise, alte Ordner werden gelöscht), `StabilizedPreviews` verwaltet sie: eine nach der anderen, das gewählte Stück zuerst, Pause während eines Exports, ab 500 MB fallen die ältesten unbenutzten weg. Der Player spielt statt des Originals diese Datei; fehlt sie oder ist sie unlesbar, wieder das Original. Solange ein Stück mit fertiger Datei ausgewählt ist, bleibt der Player auf seinem Bild (Ton und Zeit), und das andere (Original oder beruhigt) liegt als stummer zweiter Player bildgenau darüber oder darunter (`CompareLayer.kt`, #291): An/Aus tauscht nur, was oben liegt. Nach dem Abwählen lädt der Player bei der nächsten Pause das gewählte Bild, so lange verdeckt ihn die Ebene. Eine Ebene kommt erst nach oben, wenn ihre Fläche wirklich ein Bild enthält. Reicht ein Decoder nicht, lädt der Player selbst um. Nach einem Trimmen zeigt er die längere Datei weiter, bis die passende fertig ist. Effekte direkt im Player wurden verworfen: Zeitzuordnung in einer Playlist mit Fotos und Schnitten ist dort nicht verlässlich.
- **Offline-Stabilisierung (#236)** in `:feature-filmchen` nutzt Android `MediaExtractor`/`MediaCodec` und das bereits eingebundene AndroidX Media3 (Apache-2.0). Eigener Kotlin-Code für Analyse und Korrektur, keine zusätzliche Bibliothek, kein Cloud-Dienst. Pro markiertem Abschnitt dekodiert `VideoAnalysis` bis zum Schnitt. `MotionTracker` misst Verschiebung, Drehung und Zoom zwischen zwei Bildern aus dem ganzen Bild: grobe Suche auf 72 × 40, dann Verfeinerung (Gauß-Newton, Ausreißer verlieren Gewicht) bis 288 × 160. Ein Schnitt zeigt sich an fehlender Ähnlichkeit in 24 Feldern. Der frühere Blockvergleich verlor an Falks geschüttelten Clips 40–45 % der Bilder, genau dort blieb es unruhig. `MotionPath` sucht den ruhigsten Weg, den der Rand erlaubt: kleinste Beschleunigung, Abweichung höchstens Rand, wo es nicht reicht, zieht der echte Weg stärker (iterativ, je Durchgang ein Bandgleichungssystem). Gleichmäßige Schwenks bleiben. `CorrectionTrack` wendet die Differenz zur geglätteten Bahn mit konstantem Beschnitt pro Stück über eine Media3-`MatrixTransformation` vor `Presentation` an. Dreh-Metadaten und Tempo werden berücksichtigt. Beruhigt wird Schwanken bis 2 s Dauer mit bis 8 % Rand je Seite, dazu Kippen und Näher/Weiter-Pumpen, der Rand deckt alles zusammen. Keine Gyro-Auswertung oder Entzerrung von Rolling Shutter. Bei nicht lesbarer Helligkeitsspur bricht der Export mit Hinweis ab.
- **Filmchen (`core.media.filmchen`, seit #88):** `FilmchenStore` schreibt Manifeste atomar (JSON, Temp-Datei + Rename) und das Aufnahme-Ziel; `FilmchenReconciler` gleicht Manifeste mit den MediaStore-Ordnern ab und räumt den 30-Tage-Papierkorb; `FilmchenMedia` (MediaStore) scannt `Movies/<Album>/Filmchen/` und (seit #96, Fotos) `Pictures/<Album>/Filmchen/` und setzt `IS_TRASHED`. Die Steuerung (`FilmchenController`) und die Oberfläche liegen in `:feature-filmchen`; `:core-camera` kennt nur `CameraAction.SetCaptureFolder`. Seit #89 tragen die Manifeste die Schnitte (Stücke mit Bereich, Ton, „Ganz zeigen“; Ablage `removed`; Format), die Bearbeitungen sind reine Funktionen in `FilmchenEdit`. Der Editor (`feature.filmchen.editor`) speichert jeden Schritt über `FilmchenController.replace` (Vergleich mit dem erwarteten Stand), hält Rückgängig/Wiederholen nur im Speicher, spielt die Vorschau mit Media3 ExoPlayer (Playlist aus geschnittenen `MediaItem`s, `PlayerView` mit TextureView für Zuschneiden/Balken) und liest Vorschaubilder per `MediaMetadataRetriever`. Seit #90 exportiert `feature.filmchen.export`: `ExportPlan` (rein, getestet) legt aus den Stücken fest, was geschrieben wird; `FilmchenExporter` (Prozess-Singleton) baut daraus eine Media3-`Composition` (Film: `EditedMediaItemSequence.withAudioAndVideoFrom`, `Presentation` je Stück) oder je Stück einen Transformer-Lauf (Clips für Schnitt-Apps, Trim-Optimierung), schreibt erst in den Cache, dann per MediaStore (pending, alte Dateien in den Papierkorb, dann Name), `ExportService` hält den Prozess dabei im Vordergrund. Das Ergebnis landet als `ExportRecord` im Manifest. Seit #96 Fotos: die Engine meldet den Ordner jeder Aufnahme in `CameraResult.Saved.subfolder`; Vorschau und Export nehmen ein Foto als Bild-`MediaItem` mit `setImageDurationMs` (MIME-Typ vom Provider), der Export mit 30 fps, Stille über die Sequenz, „Leichter Zoom“ als zeitabhängige `MatrixTransformation` nach der `Presentation`; `EditorMedia` liest Fotos per `BitmapFactory`/EXIF und `loadThumbnail` statt Retriever. Später: PC-Timeline.

---

## 4. Verbindliche Architektur-Leitplanken (Public-Ready)

1. **SDK & Zielplattform:** `minSdk = 31` (Android 12+), `compileSdk` / `targetSdk = 36+`. Keine Android-<12-Workarounds, kein gerätespezifisches `Build.MODEL`-Hardcoding.
2. **Lizenz- & Asset-Hygiene:** 100 % eigener Code; Abhängigkeiten nur unter kompatiblen Open-Source-Lizenzen (Apache-2.0, MIT, BSD, OFL für Roboto Flex). Keine GPLv3-Reste im v2-Neubau.
3. **Qualitäts-Gate ab Tag 1:** `./scripts/check.sh` prüft alle Android-Module (`assembleDebug`, `testDebugUnitTest`, `lintDebug`) mit **`abortOnError true`** und **0 Lint-Errors** in allen neuen Modulen (wie bereits in `:spike` aktiv). Für `rust/panorama-stitcher/` ergänzt `.github/workflows/rust-ci.yml` die Rust-Checks.
4. **Release-Tauglichkeit:** R8/ProGuard-Regeln pro Modul sauber pflegen; keine persönlichen Pfade, Namen oder Server-URLs im Code; App-Name und Branding zentral konfigurierbar.
5. **Keine Gott-Klassen:** Klare Datei- und Klassengrenzen, unidirektionaler Datenfluss (`StateFlow` → Compose → `Action`), keine kreuzweisen Activity-/Preview-Referenzen.
