# Architektur-Audit & Masterplan (`camera-app`)

> **Stand:** 2026-11-21 · **Zielgerät:** Google Pixel 9 Pro (Android 17 / API 37) · **Bezug:** Issue #18
> **Stand-Hinweis (2026-12-24):** Historisches Audit. Die Alt-App wurde mit #262 entfernt (Tag `v1-opencamera-archive`).
> **Zweck:** Ehrlicher Kassensturz der aktuellen Open-Camera-Codebasis (Commit `81685646`) und belastbare Entscheidungsgrundlage für den weiteren Ausbau mit der neuen Software-Factory.

---

## Executive Summary (Kurzfassung für Falk)

1. **Dein Bauchgefühl stimmt – aber aus einem etwas anderen Grund als gedacht:**
   - Die **768 Lint-Errors** sind **kein** Zeichen für kaputten Java-Code: **751 davon (97,8 %)** sind reine Übersetzungs-Altlasten aus 23 ungenutzten Open-Camera-Sprachpaketen. Im echten Code gibt es nur **17 Lint-Errors**.
   - **Das eigentliche Problem ist die Architektur:** Rund **60.000 Zeilen fremder Open-Camera-Altlast** und vier riesige **Gott-Klassen** (`Preview.java` 9.601 Zeilen, `CameraController2.java` 8.844 Zeilen, `MainActivity.java` 6.176 Zeilen, `MyApplicationInterface.java` 4.333 Zeilen) kleben so eng aneinander, dass parallele KI-Agenten sich ständig auf die Füße treten und große Features (Video-Flip, Dual-Kamera, Filmchen, Vollauflösungs-Panorama, 360°) gegen die Codebasis ankämpfen müssen.
2. **Keines deiner 4 großen Zukunfts-Features profitiert nennenswert von Open Camera:**
   - **Vollauflösungs-Panorama (PM-17) & 360°-Photo-Sphere:** Open Cameras Java-Stitcher ist auf 1D-Streifen begrenzt und bricht bei voller Auflösung mit `OutOfMemoryError` ab – muss ohnehin komplett neu (nativ in C++/NDK mit Disk-Streaming).
   - **Filmchen-Modus:** 0 % Vorhandenes in Open Camera – braucht Mehr-Screen-UI, Projekt-Datenbank, Mini-Editor und `Media3 Transformer`.
   - **Dual-Kamera (Selfie-Bubble mit eigenem Zoom):** Open Camera ist durchgängig auf **eine** Kamera-Session verdrahtet. Moderne `CameraX ConcurrentCamera` unterstützt Front+Back nativ.
   - **Fotoqualität auf dem Pixel 9 Pro:** Open Camera hat **kein** magisches HDR+; seine guten Nacht-/Porträt-Fotos kommen aus Googles **Camera2 Vendor Extensions** – exakt derselben Hardware-Schnittstelle, auf die auch **Jetpack CameraX Extensions** (+ Ultra HDR!) zugreifen.
3. **Klare Empfehlung: Option C → Option B (Hardware-Spike vor sauberem Neubau):**
   - **Nicht** blind losbauen und **nicht** weiter Monate in einen 74.500-Zeilen-Java-Monolithen investieren.
   - Stattdessen **zuerst 1 kurzer, isolierter Hardware-Spike (1–2 Tage Factory-Arbeit, 5 Min. Test am Pixel 9 Pro)**, der Fotoqualität (CameraX Extensions + Ultra HDR), Dual-Kamera (`ConcurrentCamera` + unabhängiger Zoom), Pro-Kontrollen (`Camera2Interop` + physische Linsen + 240 fps) und 1 Immich-360°-Testbild mit harten Fakten misst.
   - Besteht der Spike → **sauberer modularer Neubau (Kotlin + Jetpack Compose + CameraX 1.5/1.6 + Camera2Interop + Media3)** unter vollständiger Weiterverwendung der bestehenden Software-Factory (Docker, CI, Emulator-Beweise, Telegram-Bot) und aller bereits vermessenen UI-Design-Specs.

---

## 1. Vollständiger Bestands-Scan (Fakten aus dem Repo)

Alle Zahlen wurden am 2026-11-21 direkt auf Stand `master` (`81685646`) inklusive frischem `./scripts/check.sh`-Lauf erhoben.

### 1.1 Code-Umfang: Eigenentwicklung vs. Open-Camera-Altlast

| Kennzahl | Messwert | Einordnung |
|---|---:|---|
| Produktiv-Code (`app/src/main/java`) | **74.468 Zeilen** (89 Dateien) | 100 % Java, kein Kotlin, kein Compose |
| Gesamt-Java inkl. Tests (`main` + `test` + `androidTest`) | **103.970 Zeilen** | Davon 27.233 Zeilen in `androidTest` (alte Open-Camera-Gerätetests, nicht in CI aktiv) |
| Eigener Diff seit Fork (`f1667919`, 2026-08-27) | **37 Dateien** (+10.270 / −5.505 Zeilen) | Nur ~14 % der Codebasis sind tatsächlich eigene Entwicklung |
| Komplett neue eigene UI-Klassen | **10 Klassen, 5.954 Zeilen** | `SettingsSheet` (2.036L), `ProPanel` (1.828L), `ZoomWheel` (549L), `ZoomStepper` (434L), `RulerSlider` (331L), `ModeBar` (315L), `ShutterButton` (188L), `PhotoVideoSwitch` (186L), `SelfieLightView` (50L), `AppFont` (37L) |
| Ressourcen (`app/src/main/res`) | **476 Dateien (5,4 MB)** | 25 Sprachordner (`values-*`), **369 Drawables** (viele 5-fach-PNGs), `activity_main.xml` 1.225 Zeilen |
| `minSdkVersion` / `compileSdk` / `targetSdk` | **23** / 36 / 36 | App schleppt Android-6.0-Kompatibilität (2015!) mit, obwohl das einzige Zielgerät Android 17 ist |

**Konkrete Upstream-Altlast, die auf dem Pixel 9 Pro / Android 17 keinen Nutzen hat:**

- `CameraController1.java` + `CameraControllerManager1.java`: **2.080 Zeilen** (veraltete Android-4-Kamera-API, nie aktiv)
- `remotecontrol/*` (Kraken-Unterwassergehäuse / BLE-Fernbedienung): **1.409 Zeilen** (inkl. kaputtem `targetPackage` auf `net.sourceforge.opencamera`)
- `MyPreferenceFragment` + 11 `PreferenceSub*`-Klassen + **167 `PreferenceKeys`**: **2.707 Zeilen** (alte Open-Camera-Einstellungsbäume, teils inkonsistent zu neuen Blättern)
- `HDRProcessor` + `JavaImageFunctionsHDR`: **5.042 Zeilen** (alte Software-Belichtungsreihe in Java, unterlegen gegenüber Pixel-Hardware/Extensions)
- `PanoramaProcessor` + `JavaImageFunctionsPanorama`: **5.095 Zeilen** (1D-Streifen-Stitcher im Java-Heap, untauglich für Vollauflösung & 360°)
- `MyTileService*`, `MyWidgetProviderTakePhoto`, `TakePhoto`: **289 Zeilen** (mit deprecated Android-14+-Aufrufen)
- **172** `Build.VERSION` / `Build.MODEL` / `Build.MANUFACTURER`-Sonderfälle (davon **94** für Android < 11)
- **23 ungenutzte Sprachpakete** (`values-az`, `values-be`, `values-ca`, …) und **32 HTML/PNG-Hilfedateien** in `_docs/` (428 KB)

### 1.2 Kopplung & Gott-Klassen (der wahre Blocker für parallele KI-PRs)

Die größten Klassen sind nicht nur lang, sondern über direkte Objektreferenzen (`main_activity.getPreview().getCameraController()...`) und globale `SharedPreferences` kreuzweise miteinander verflochten:

| Datei | Zeilen | Direkte Kopplungs-Treffer (Auszug) | Architektur-Folge |
|---|---:|---|---|
| `preview/Preview.java` | **9.601** | 180× `CameraController`, 15× `MainActivity` | Mischt Vorschau, Gesten, Fokus, Zoom, Video-Recorder, Zeitraffer/Zeitlupe, Timer, Gesichtserkennung |
| `cameracontroller/CameraController2.java` | **8.844** | 69× `Preview`, 45× `Build.*`-Workarounds | Starre Single-Camera-State-Machine voller Fremdgeräte-Hacks |
| `MainActivity.java` | **6.176** | 95× `Preview`, 70× `sharedPreferences`, 35× `getCameraController()` | Activity, Klick-Handler, Sensoren, Linsen-Cache, Rechte & Lebenszyklus in einer Datei |
| `MyApplicationInterface.java` | **4.333** | **238× `main_activity`**, **103× `getPreview()`**, **135× `sharedPreferences`** | Gleichzeitig Einstellungs-Speicher, Panorama-State, Bild-Dispatcher & Callback-Brücke |
| `ui/DrawPreview.java` | **3.237** | 89× `Preview`, 57× `main_activity`, 29× `sharedPreferences` | Zeichnet Overlays direkt auf Canvas mit engem Zugriff auf Kamera-Interna |
| `ui/MainUI.java` | **3.062** | **325× `main_activity`**, 55× `getPreview()`, 31× `getApplicationInterface()` | 375 Zeilen prozedurales `ConstraintSet`-Layout in Java statt deklarativem UI |
| `ui/SettingsSheet.java` *(eigen)* | **2.036** | **107× `main_activity`**, 59× `CameraController`, 43× `Preview` | Baut Android-Views imperativ mit starren dp-Boxen (`TITLE_BOX = 32 dp`) |
| `ui/ProPanel.java` *(eigen)* | **1.828** | **140× `main_activity`**, 44× `Preview` | Hängt zur Laufzeit alte `SeekBar`-Views aus `activity_main.xml` um („Reparenting“) |

**Beweise direkt aus der bisherigen Projekt-Historie:**
1. **Parallele Worktrees gescheitert (`c5eff317`, 2026-09-22):** Mussten wieder zurückgebaut werden – Begründung damals wörtlich: *„die Features überschneiden sich in denselben Dateien“*.
2. **Selbst ein Mini-Feature berührt den Kern:** Pilot-PR #12 (nur Doppeltippen zum Kamerawechsel) musste bereits `Preview.java`, `MyApplicationInterface.java`, `ApplicationInterface.java` und `BasicApplicationInterface.java` ändern.
3. **Feature 5 gescheitert (`a99399d9`, 2026-10-11):** Der Versuch, Kamera-Flip während einer Videoaufnahme per eigener `MediaCodec`-Engine (627 Zeilen) in `Preview.java` einzupflanzen, war zu instabil und musste komplett verworfen werden.

### 1.3 Build-, Test- & Lint-Realität (inkl. Aufschlüsselung der 768 Lint-Errors)

Der frische Lauf von `./scripts/check.sh` in der Docker-Sandbox (`camera-app-builder:local`, JDK 17 + Android SDK 36) zeigt:

- **Build:** `BUILD SUCCESSFUL in 1m 40s`, Debug-APK **11 MB** (`de.falkloewert.cameraapp`).
- **JVM-Unit-Tests:** **34 Tests grün** (`UnitTest`: 27, `PanoramaLogicTest`: 7; plus 4 weitere im offenen Pilot-PR #12 = 38).
  - **Grenze der Testbarkeit:** Da nahezu alle Klassen direkt von `MainActivity`, `View`, `Preview` und `SharedPreferences` abhängen, sind nur explizit herausgezogene `public static`-Hilfsmethoden testbar – keine Modus-Zustandsmaschinen, keine Einstellungs-Interaktionen, keine UI-Zustände.
- **Android Lint:** **768 Errors, 279 Warnings** – genaue Aufschlüsselung aus `lint-results-debug.xml`:

| Lint-Typ | Anzahl | Herkunft | Bewertung |
|---|---:|---|---|
| `MissingTranslation` (Error) | **705** | `values/strings.xml` vs. 23 fremde Sprachordner | **Kein Code-Bug.** Entsteht, weil neue DE/EN-Strings nicht in Aserbaidschanisch, Katalanisch, Chinesisch usw. übersetzt sind. |
| `ExtraTranslation` (Fatal) | **46** | 23 Sprachordner (`preference_show_battery*`) | **Altlast.** In Schritt G im Default entfernt, in 23 Fremdsprachen verblieben. |
| `UseAppTint` (Error) | **10** | `activity_main.xml` (eigene Header-Chips Z. 107–268) | Echter kleiner Fix (`android:tint` → `app:tint`). |
| `StartActivityAndCollapseDeprecated` (Error) | **3** | `MyTileService*.java` (Upstream) | Veraltete Quick-Settings-Tile-API seit Android 14. |
| `NewApi` (Error) | **2** | `AppFont.java:35` (API 28), `themes.xml:15` (API 27) | Nur Error, weil `minSdkVersion` noch auf **23** statt 34+ steht. |
| `WrongThread` (Error) | **2** | `Preview.java:9060, 9072` (Upstream) | **Echter Threading-Bug** (`TextureView.getBitmap()` vom Worker-Thread). |
| `UnusedResources` (Warning) | **182** | Überwiegend tote Open-Camera-Icons | Reste nach Entfernung von alter Icon-Leiste & `PopupView.java`. |
| Sonstige Warnings | **97** | Davon nur 20 in neuen UI-Dateien | Kleinigkeiten (`DrawAllocation`, `ClickableViewAccessibility`, `Typos`). |

> **Wichtiges Fazit zu Lint:** `lintDebug` ist derzeit wegen `abortOnError false` faktisch blind, weil 751 Übersetzungs-Errors die 17 echten Fehler (wie die 2 `WrongThread`-Bugs!) komplett übertönen.

### 1.4 Tatsächlicher UI- & Feature-Stand (inkl. Emulator-Screenshots)

Auswertung von `docs/SPEC.md`, den aktuellen Emulator-Beweisen (`ui-evidence-bundle` aus Lauf `44857272647`: `01-viewfinder.png` bis `04-panorama-mode.png`) und dem Code:

- **Was heute gut funktioniert und von Falk abgenommen ist:**
  - **Material-3-UI (Schritte A–N, abgenommen 2026-10-06):** Die Emulator-Screenshots bestätigen das moderne, dunkle Pixel-Look-and-Feel mit Salbei-Akzenten, Kopfzeilen-Chips, Zoom-Pille + Feinjustier-Rad, Auslöser-Zeile mit Squircles, Modus-Karussell, Foto-/Video-Einstellungs-Blatt und Pro-Panel-Maßband.
  - **Zeitraffer & Zeitlupe (Feature 7, abgenommen 2026-09-21):** Funktioniert am Pixel 9 Pro inkl. 120/240 fps High-Speed-HAL und korrekter Playback-Rate in MP4/Immich.
  - **Panorama waagerecht & Selfie + Weitwinkel (Feature 4):** Linsenwahl 0,5×/1× und 360°-Runde funktionieren grundsätzlich – **aber mit zu geringer Auflösung**.
  - **Software-Factory (Stufen 1–4):** Docker-Build, CI, Headless-Emulator-Video, konsistenter Debug-Keystore, Telegram-APK-Versand und 5-PR-/3-Tage-Qualitäts-Trigger laufen sauber.

- **Was offen, fehlerhaft oder architektonisch blockiert ist:**
  - **Kleine sichtbare UI-Kanten (u. a. in den Emulator-Screenshots):**
    - In `02-settings-sheet.png` ist die Unterlänge des „g“ in *„Photo settings“* abgeschnitten (starre `TITLE_BOX = 32 dp`).
    - In `03-pro-panel.png` überlappt die `0`-Wertblase des Pro-Panels die `0°`-Wasserwaage im Sucher.
    - In `01-viewfinder.png` hat der inaktive Modus-Text (*„Panorama“*) auf hellem Sucher-Hintergrund schwachen Kontrast (ähnlich PM-Punkt 6: Ring/Squircles auf Schwarz).
    - Offen zudem: Branding/Logo & kaputte `net.sourceforge.opencamera`-Shortcuts (**Issue #16**), Tele-Verzögerung (PM-8), Countdown-Drehung (PM-11), Serienbild-Anzahl ohne UI (PM-13), Fokus-Tippen Helligkeit + Warm/Kalt (**Feature 10 / PM-19**).
  - **PM-Punkt 17 (Vollauflösungs-Panorama – harte Anforderung):** In Open Camera strukturell geblockt. `MyApplicationInterface.max_panorama_width_c = 2080` und `ImageSaver.computePanoramaSampleSize()` skalieren jeden Frame herunter, weil `PanoramaProcessor.expandBitmap()` bis zu **24 Byte pro Pixel gleichzeitig** im Java-Heap allokiert (~290 MB für ein einziges 12-MP-Bild → `OutOfMemoryError`).
  - **PM-Punkt 18 (Vertikales Panorama quer & gestreckt):** Trotz 90°-Drehung nach dem Stitching entsteht in Galerie/Betrachtern ein quer liegendes/verzerrtes Bild (Kombination aus EXIF-Übernahme/GPano-XMP-Projektion auf einen schmalen vertikalen Streifen).
  - **Die 3 großen Wunsch-Features – alle bei 0 %:**
    - **Filmchen-Modus (Feature 2):** 0 % gebaut.
    - **Dual-Kamera (Feature 3):** 0 % gebaut, Hardware-Verhalten am Pixel 9 Pro ungeprüft.
    - **360°-Photo-Sphere (Feature 1):** 0 % gebaut; Open Cameras XMP-Writer (`ImageSaver.buildPanoramaXmpXml`) setzt nicht einmal `GPano:UsePanoramaViewer="True"` für Immich.

### 1.5 Bestandsaufnahme Doku-Wildwuchs (`docs/` & `_docs/`)

| Ordner / Datei | Dateien | Größe | Zustand |
|---|---:|---:|---|
| `docs/design-reference/` | **19** | **14,1 MB** | 97 % der gesamten Doku-Größe! Enthält 12 große PNG/JPG-Referenzen (teils veraltete `unsere-app-*.png` von Sep. 2026) + 7 Detail-Specs (`ui-spezifikation.md` allein 70 KB) |
| `docs/kickoff/` | **33** | 165 KB | Alte Chat-Startprompts aus dem abgelösten manuellen Workflow (Sep./Okt. 2026) – nahezu alle erledigt oder überholt |
| `docs/SPEC.md` | 1 | 50 KB | 679 Zeilen; mischt aktuelle Produktziele mit erledigten Schritt-A–N-Protokollen und alten PM-Notizen |
| `docs/changelog.md` | 1 | 69 KB | 872 Zeilen Detail-Historie des Open-Camera-Forks |
| `docs/reviews/` & `docs/council/` | 3 | 21 KB | 2 Reviews (Sep. 2026) + 1 überholter Workflow-Beschluss |
| `docs/architecture-diagrams.md` | 1 | 1 KB | Verweist auf externes Claude-Artifact von Sep. 2026 |
| `docs/testing-boundaries.md` | 1 | 2 KB | **Aktuell & sauber** (Factory-Stand 2026-11-21) |
| `_docs/` *(Repo-Root)* | **32** | 428 KB | Komplett ungenutzte Open-Camera-Website/Hilfe-HTMLs |
| **Gesamt** | **91** | **~14,9 MB** | KI-Agenten verbrauchen unnötig Kontext oder finden veraltete Regeln |

---

## 2. Basis-Entscheidung: Option A vs. Option B vs. Option C

### 2.1 Ehrlicher Realitätscheck zu den 5 Wunsch-Features

| Wunsch-Feature | Auf Open Camera (Option A) | Auf sauberem Kotlin/Compose/CameraX-Neubau (Option B) |
|---|---|---|
| **1. Modernes Pixel-UI + Branding (#16)** | Optisch heute schon ~90 % da, aber als ~6.000 Zeilen imperative Java-Views + 1.225 Zeilen XML mit versteckten Legacy-Widgets. Jede UI-Erweiterung kämpft mit `MainUI`/`activity_main.xml`. | Muss neu in Compose gebaut werden (dank fertiger `ui-spezifikation.md` und gemessener dp-Werte aber in ~3–5 sauberen PRs machbar). Danach ~70 % weniger UI-Code, nativer Blur (`RenderEffect`), UI-Tests & einfache Erweiterung (z. B. Fokus-Regler). |
| **2. Vollauflösungs-Panorama + Vertikal-Fix (PM-17/18)** | **Sackgasse.** Open Cameras 5.095-Zeilen-Java-Stitcher kann architektonisch keine volle Auflösung ohne OOM und kein 360°. Muss sowieso komplett neu gebaut werden. | Gleiche neue Engine wie 360°: Frames direkt auf Disk, Alignment auf kleinen Proxies, finales Warping/Blending nativ in **C++/NDK** (OpenCV/eigener Kachel-Warper) im isolierten Modul `:feature-panorama360`. |
| **3. Filmchen-Modus** | **0 % Nutzen durch Open Camera.** Mehr-Screen-Navigation, Projekt-DB, 30-Tage-Papierkorb, Mini-Editor und Media3-Export in eine 6.176-Zeilen-Java-Activity einzubauen wäre extrem fehleranfällig. | **Ideal-Szenario für Neubau:** Eigenes Gradle-Modul `:feature-filmchen` mit Compose-Navigation, Room/JSON-Persistenz, ExoPlayer-Vorschau und **AndroidX Media3 Transformer** (hardware-beschleunigtes Trimmen + Zusammenfügen + CapCut-Ordner-Export). |
| **4. Dual-Kamera (Selfie-Bubble + eigener Zoom)** | **Sehr hohes Risiko.** `Preview` + `CameraController2` sind reine Single-Camera-Monolithen; ein Umbau droht wie Feature 5 zu scheitern. | **CameraX 1.5/1.6 `ConcurrentCamera` + `CompositionSettings`** unterstützt gleichzeitige Front-/Rückkamera samt PiP-Compositing nativ. **Aber:** Auf dem Pixel 9 Pro gelten Hardware-Grenzen (Rückkamera meist auf Hauptlinse fixiert → Digital-Zoom statt 0,5×/5×-Sprung, begrenzte Dual-Auflösung) – **muss per Spike gemessen werden!** |
| **5. 360°-Photo-Sphere + Immich** | **0 % Nutzen durch Open Camera.** Kein mehrreihiges Kugel-Stitching, kein 360°-Viewer, unvollständiges GPano-XMP. | Eigenes Modul `:feature-panorama360`: Rotation-Vector-Kugelführung in Compose, native C++/NDK-Spherical-Stitching-Pipeline, vollständiges **GPano-XMP** (`ProjectionType=equirectangular` + `UsePanoramaViewer=True`), interaktiver 360°-Viewer. |

### 2.2 Ehrliche Bewertung: Fotoqualität auf dem Google Pixel 9 Pro

Ein häufiger Irrtum lautet: *„Wenn wir Open Camera aufgeben, verlieren wir gute Fotoqualität.“* **Das stimmt auf dem Pixel 9 Pro nicht – aber es gibt wichtige Details:**

- Googles proprietäres **HDR+ / Super Res Zoom** steckt ausschließlich in der Google Pixel Camera App, **nicht** in Open Camera.
- Open Camera nutzt auf dem Pixel 9 Pro für Nacht und Porträt bereits Googles **Camera2 Vendor Extensions** (`CameraExtensionSession`: `EXTENSION_NIGHT`, `EXTENSION_BOKEH`, `EXTENSION_HDR`, `EXTENSION_AUTOMATIC`).
- **Jetpack CameraX Extensions** (`ExtensionsManager` + `ExtensionMode.NIGHT / HDR / BOKEH / AUTO`) greifen auf **exakt dieselbe Google-HAL-Schicht** zu – und CameraX 1.4/1.5/1.6 bietet zusätzlich natives **Ultra HDR (Gainmap-JPEG)**, **10-Bit-HLG-HDR-Video**, **Feature Groups** (keine stillen Abstürze bei 60fps+HDR+Stabilisierung) und **`HighSpeedVideoSessionConfig`** (120/240 fps Zeitlupe ohne 8.844-Zeilen-Eigenbau).
- **Die ehrliche Einschränkung von CameraX:**
  - Für manuelle Pro-Werte (ISO, Verschlusszeit, manueller Fokus, Weißabgleich in Kelvin) und direktes Pinnen physischer Linsen (`WW / NO / TE`) braucht CameraX **`Camera2Interop`**.
  - Vendor Extensions (wie Nacht/Bokeh) schränken je nach Pixel-Firmware gleichzeitiges `ImageAnalysis`, Weitwinkel-Linsen oder manuelle Regler ein (das ist bereits heute in Open Camera so – siehe SPEC 4.5: Nacht nur auf Hauptlinse).
  - **Deshalb ist ein kurzer Real-Hardware-Spike am Pixel 9 Pro Gold wert**, bevor man blind annimmt, dass CameraX allein alle Pro-Fälle perfekt abdeckt.

### 2.3 Die 3 Optionen im direkten Vergleich

| Kriterium | Option A: Open Camera behalten & aufräumen | Option B: Sofortiger Neubau (Kotlin + Compose + CameraX) | Option C: Erst 1 Hardware-Spike → dann gezielter Neubau *(Empfohlen)* |
|---|---|---|---|
| **Zeit bis erste sichtbare Änderung** | Sehr kurz (Tage) | Mittel (1–2 Wochen bis Basis-Parität) | **Sehr kurz für Fakten (1–2 Tage)**, dann sauberer Bau |
| **Parallele KI-Agenten (Software-Factory)** | Schlecht – ständige Konflikte in 4 Gott-Klassen | **Exzellent** – isolierte Gradle-Module & klare Interfaces | **Exzellent** – mit abgesicherter Engine-Wahl |
| **Tauglichkeit für Filmchen / Dual / 360° / Voll-Pano** | Ungenügend (Altcode bremst, 0 % Synergie) | Sehr hoch – moderner Stack (Compose, Media3, ConcurrentCamera, NDK) | **Am höchsten** – Hardware-Risiken vorher eliminiert |
| **Risiko von Fehl-Investition** | **Hoch** (Monate Flickarbeit an einem Java-Monolithen) | Mittel (falls CameraX-Detail am Pixel 9 Pro klemmt) | **Minimal** (5 Min. Real-Gerätetest klärt alle Unbekannten) |
| **Fotoqualität-Risiko (Pixel 9 Pro)** | Bekannt (Camera2 Extensions) | Muss auf Gerät verifiziert werden | **Direkt im Spike im Blindvergleich gemessen** |
| **Weiterverwendung Software-Factory** | 100 % | 100 % (sogar bessere Unit- & Compose-UI-Tests!) | 100 % |

> **Profi-Urteil:** **Option C als gezieltes Tor zu Option B.**
> Open Camera war als Lern- und Prototypen-Startpunkt genau richtig – du hast dadurch eine fertige UI-Spezifikation, verifizierte Pixel-Design-Maße und eine funktionierende Software-Factory gewonnen. Für die nächste Ausbaustufe (Filmchen, Dual-Kamera, Vollauflösungs-Panorama, 360° + parallele KI-PRs) ist der 74.500-Zeilen-Java-Fork aber ein Bremsklotz. Ein einziger 1–2-tägiger Hardware-Spike räumt die letzten technischen Fragezeichen auf deinem Pixel 9 Pro aus dem Weg, bevor wir den Neubau sauber hochziehen.

---

## 3. So baut man eine Kamera-App professionell auf (Erklärung für Nicht-Entwickler)

Stell dir die App wie ein modernes **Auto** vor:

- **Heute (Open Camera):** Motor, Lenkrad, Radio, Tacho und Klimaanlage sind alle mit demselben Kabelbaum direkt verlötet. Wenn ein KI-Agent eine neue Sitzheizung (Filmchen-Modus) einbaut, muss er im Motorraum löten – und der zweite Agent, der am Tacho (Branding) arbeitet, produziert Kurzschlüsse.
- **Professionelle Architektur (erst „Motor/Backend“, dann „Armaturenbrett/Frontend“, dazwischen feste Stecker):**

```text
┌─────────────────────────────────────────────────────────────────────────┐
│  APP-HÜLLE (:app) – Navigation, Branding/Logo (#16), Start & DI         │
└──────────────┬──────────────┬───────────────────┬───────────────────────┘
               │              │                   │
   ┌───────────▼───────┐ ┌────▼─────────────┐ ┌───▼──────────────────────┐
   │ :feature-camera   │ │ :feature-filmchen│ │ :feature-dualcam         │
   │ Foto, Video,      │ │ Projekte, Trash, │ │ Selfie-Bubble +          │
   │ Zeitlupe/Raffer,  │ │ Mini-Editor,     │ │ unabhängiger Zoom        │
   │ Pro-Panel, Fokus  │ │ Media3/CapCut    │ │ (ConcurrentCamera)       │
   └───────────┬───────┘ └────┬─────────────┘ └───┬──────────────────────┘
               │              │                   │     ┌────────────────┐
               │              │                   │     │ :feature-      │
               │              │                   │     │  panorama360   │
               │              │                   │     │ Voll-Pano +    │
               │              │                   │     │ 360° + Immich  │
               │              │                   │     │ (C++ / NDK)    │
               │              │                   │     └───────┬────────┘
               ▼              ▼                   ▼             ▼
┌─────────────────────────────────────────────────────────────────────────┐
│  GEMEINSAME UI-BAUSTEINE (:core-ui) – Jetpack Compose Material 3        │
│  Auslöser, Zoom-Rad, Pro-Maßband, Settings-Sheet, Drehmodell, Theme     │
│  (Zeichnet nur Zustand – enthält KEINE Kamera-Logik!)                   │
└───────────────────────────────────┬─────────────────────────────────────┘
                                    │  Feste Schnittstelle (Vertrag):
                                    │  CameraState (Daten) + CameraActions
┌───────────────────────────────────▼─────────────────────────────────────┐
│  KAMERA- & MEDIEN-ENGINE (:core-camera, :core-media) – Das „Backend“    │
│  CameraX 1.5/1.6 + Camera2Interop, Extensions, Ultra HDR, High-Speed,   │
│  Sensoren (Gyro/Wasserwaage), MediaStore/EXIF/GPano-XMP, Media3         │
│  (Kennt KEINEN Button und KEINE Farbe!)                                 │
└─────────────────────────────────────────────────────────────────────────┘
```

**Warum diese Reihenfolge (Engine → Schnittstelle → UI → Feature-Module) so stark ist:**

1. **Parallele KI-Agenten ohne Konflikte:** Agent 1 baut `:feature-filmchen`, Agent 2 baut `:feature-dualcam`, Agent 3 baut `:feature-panorama360` – sie fassen **keine gemeinsamen Dateien** an.
2. **Echte automatische Tests statt Raten:** Weil `:core-ui` und alle Features nur über die klare Schnittstelle (`CameraState` / `CameraActions`) mit der Kamera sprechen, können KI-Agenten für Tests einen **Fake-Kamera-Motor** anstecken. So lassen sich hunderte Abläufe (Moduswechsel, Filmchen-Projekt-Speicherung, 30-Tage-Papierkorb, Pro-Regler, Zoom-Grenzen) in Sekunden per `./scripts/check.sh` ohne Handy testen!
3. **Austauschbarer Motor:** Falls der Spike z. B. zeigt, dass für ein Pro-Detail statt CameraX direkt Camera2 besser ist, tauschen wir nur etwas im Modul `:core-camera` aus – das gesamte UI und alle Features bleiben unberührt.
4. **Deine Vorarbeit bleibt wertvoll:** Alle Maße, Farben, Gesten und Entscheidungen aus `docs/design-reference/ui-spezifikation.md` wandern 1:1 in `:core-ui` – nur sauber und modern statt als 6.000 Zeilen Java-Flickwerk.

---

## 4. Konkreter Aufräumplan für Repo & `docs/`

Aktuell liegen **59 Dateien (14,5 MB)** in `docs/` und **32 Altdateien** in `_docs/`. Nach deiner Basis-Entscheidung schlage ich eine klare Trennung in **Single Source of Truth (max. 6 Dateien)** und **Archiv** vor:

### Zielstruktur `docs/`

```text
docs/
├── SPEC.md                 # Schlanke, aktuelle Produkt-Spec & Roadmap (ohne Alt-Protokolle A–N)
├── ARCHITECTURE.md         # Verbindliche Modul- & Schnittstellen-Karte (ersetzt architecture-diagrams.md)
├── DESIGN-SYSTEM.md        # Konsolidierte UI-Spec: Farben, dp-Maße, Drehmodell, Roboto Flex
├── ARCHITECTURE-AUDIT.md   # Dieses Audit (Entscheidungsgrundlage)
├── testing-boundaries.md   # Bleibt (bereits sauber & aktuell)
├── changelog.md            # Schlankes Änderungsprotokoll ab Neustart/Entscheidung
├── design-reference/       # Nur 3–4 echte Pixel-Referenzbilder (komprimiert, ~0,5 MB statt 14 MB)
└── archive/
    ├── kickoff/            # Alle 33 alten Chat-Prompts aus docs/kickoff/
    ├── reviews/            # Historische Reviews (2026-09-18, 2026-09-24) + council/
    ├── design-reference/   # Alte Einzelbeschreibungen & alte App-Screenshots von Sep. 2026
    └── changelog-opencamera-2026.md  # Bisherige 872-Zeilen-Historie
```

**Zusätzlich im Repo-Root:**
- `_docs/` (32 Open-Camera-Hilfedateien) und `opencamera_source.txt` / `makesrcarchive.bat` entfernen (im Neubau sowieso weg; die komplette Open-Camera-Phase bleibt als Git-Tag `v1-opencamera-archive` jederzeit wiederherstellbar!).
- Bei **Option B/C-Neubau:** Alte `app/` sauber ersetzen (vorher als Git-Tag `v1-opencamera-archive` sichern), **`minSdk = 31`** (Android 12+ für spätere Public-Release-Kompatibilität statt `35`, mit Capability-Discovery statt Pixel-Hardcoding), Deutsch/Englisch als gepflegte Basissprachen → **0 Lint-Errors ab Tag 1**, und `abortOnError true` in `lint {}` aktivieren, damit Lint künftig wirklich schützt!

---

## 5. Konkrete nächste 3 Schritte (beschlossen 2026-11-21)

### Schritt 1: Hardware-Machbarkeits-Spike am Pixel 9 Pro (Option C — 1 kurzer PR)
- Eine winzige, isolierte **Kotlin + Compose + CameraX 1.5/1.6 Spike-App** unter eigener Package-ID `de.falkloewert.cameraapp.spike` (parallel installierbar, direkt über CI + Telegram auf dein Pixel 9 Pro; alter `Falks Kamera`-Stand bleibt unberührt).
- Du machst einmalig **5 Minuten Praxistest am Pixel 9 Pro** und wir erhalten harte Antworten + echte Vergleichsfotos zu:
  1. **Fotoqualität:** CameraX `AUTO` / `HDR` / `NIGHT` / `BOKEH` + **Ultra HDR** vs. Google Pixel Camera & aktuelle `Falks Kamera`.
  2. **Dual-Kamera (`ConcurrentCamera`):** Live-Vorschau + Aufnahme Front & Back gleichzeitig, maximale Auflösung/fps, **unabhängiger Zoom** pro Kamera (inkl. Test, ob Zoomen stabil bleibt und ob optischer Linsenwechsel gesperrt ist).
  3. **Pro-Steuerung & Video:** `Camera2Interop` (manuelles ISO, Verschlusszeit, Fokus, Weißabgleich, physische Linsen `WW/NO/TE`) + 120/240 fps Zeitlupe (`HighSpeedVideoSessionConfig`).
  4. **Immich-360°-Check:** 1 fertiges Test-Equirectangular-JPEG mit komplettem GPano-XMP (`ProjectionType=equirectangular` + `UsePanoramaViewer=True`) in dein Immich hochladen → sofort klären, ob Immich es als interaktive Kugel anzeigt.

### Schritt 2: Fundament & Repo-Aufräumung (nach grünem Spike-Ergebnis)
- Aktuellen Open-Camera-Stand als Git-Tag `v1-opencamera-archive` einfrieren (nichts geht verloren!).
- `docs/` nach dem Plan aus Abschnitt 4 entschlacken und `docs/ARCHITECTURE.md` festschreiben.
- Neues Multi-Modul-Fundament (`:core-camera`, `:core-media`, `:core-ui`, `:app`) mit **Kotlin, Jetpack Compose, Material 3, `minSdk 31` + Capability-Discovery (Public-Ready!), 100 % eigenem Code ohne GPLv3-Altlast, 0 Lint-Errors (`abortOnError true`), eigenem Branding/Logo (Issue #16)** und voll grüner Software-Factory (`./scripts/check.sh`, CI, Emulator-Screenshots, Telegram-APK) aufsetzen.

### Schritt 3: Gestaffelter Aufbau & parallele Feature-Pipeline
- **Meilenstein 1 (Alltags-Kamera-Parität, ~3–4 fokussierte PRs):**
  - Foto + Video + Zeitlupe/Zeitraffer + Doppeltippen (#11) + Fokus-Tippen Helligkeit/Warm-Kalt (Feature 10) + Pixel-Design (`ZoomWheel`, `ProPanel`, `SettingsSheet`, Wasserwaage, Drehmodell) → kurze Abnahme am Pixel 9 Pro als neue tägliche Kamera.
- **Meilenstein 2 (Parallel in getrennten Worktrees!):**
  - **PR-Strang A (`:feature-filmchen`):** Projekt-Liste, Persistenz, 30-Tage-Papierkorb, Clip-Aufnahme, Mini-Editor (Sortieren + Trimmen), Media3-Final-Export & CapCut-Ordner-Export.
  - **PR-Strang B (`:feature-dualcam`):** Selfie-Bubble mit unabhängigem Zoom auf Basis der gemessenen Spike-Parameter.
- **Meilenstein 3 (Gemeinsame native Rust-Stitching-Engine):**
  - **`:feature-panorama360`:** Disk-gestützte **Rust-Stitching-Engine (Android NDK)** löst **PM-17 (Vollauflösungs-Panorama), PM-18 (vertikales Panorama) und Feature 1 (360°-Photo-Sphere + Immich-Viewer)** aus einem Guss — außerhalb des Java-Heaps, speichersicher und per `cargo test` prüfbar.

---

## 6. Getroffene Grundsatzentscheidungen (Falk, 2026-11-21)

1. **Basis-Weg beschlossen: Option C → Option B (Hybrid Kotlin + Rust-Kern).** Wir starten sofort mit dem kurzen Pixel-9-Pro-Hardware-Spike und ziehen bei grünem Ergebnis den sauberen modularen Neubau komplett ohne Open Camera durch:
   - **Kamera-Engine, Dual-Cam, Filmchen/Media3 & UI:** **Kotlin + Jetpack Compose + CameraX + Media3** (nativ auf Android, voller Zugriff auf Pixel Vendor Extensions & Ultra HDR).
   - **Schwere Bildberechnung (Voll-Panorama & 360°-Stitching):** **Rust-Kern (Android NDK)** statt Java oder C++ (speichersicher, ohne Java-Heap-OOM, per `cargo test` testbar).
2. **Neues Entscheidungsmodell (verankert in `AGENTS.md`):** Alle technischen/Backend-/Architektur-Entscheidungen (Frameworks, Package-IDs für Spikes, Modulstruktur, Refactorings, Aufräumen) treffen die Agenten autonom. Falk entscheidet ausschließlich bei Produkt-/Feature-Wünschen, sichtbarem Branding/Design und der kurzen Praxis-Abnahme am Pixel 9 Pro.
3. **Neues strategisches Ziel — „Public-Ready“:** Die App soll perspektivisch so sauber und reif aufgebaut werden, dass sie später öffentlich geteilt/veröffentlicht werden kann. Konkrete Architektur-Folgen ab Tag 1:
   - **100 % eigener Code & eigene Assets:** Neubau befreit das Projekt sauber von Open Cameras GPLv3-Altlast und fremden Ressourcen.
   - **Breite Android-Kompatibilität:** `minSdk = 31` (Android 12+) + dynamische CameraX-Capability-Erkennung statt Pixel-9-Pro-Hardcoding.
   - **Saubere Release-Grundlagen:** R8/ProGuard-Fähigkeit, kein privater Ballast im Code, eigener Release-Keystore bei Veröffentlichung.
4. **Branding & Name (Issue #16):**
   - **Icon-Richtung bestätigt:** Minimalistisches Material-3-Blenden-/Linsen-Icon in Salbei-Grün auf Dunkel.
   - **App-Name:** Bleibt während der privaten Bauphase vorläufig **„Falks Kamera“**; für ein späteres Public Release wird ein neutraler, eigenständiger Markenname gewählt.
   - **Übergang am Handy:** Spike läuft parallel unter `de.falkloewert.cameraapp.spike`, damit nichts Bestehendes überschrieben wird.
