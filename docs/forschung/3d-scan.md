# 3D-Scan mit dem Pixel 9 Pro

## Kurzfassung

Ziel von [#411](https://github.com/falkloewert/camera-app/issues/411) ist eine ruhige räumliche Aufnahmehilfe. Der Prototyp verwendet ARCore 1.58.0 und die aufbereitete Tiefenkarte. Ein Pixel der Tiefenkarte gibt den Abstand entlang der optischen Achse an. Für die Projektion gelten die Achsen der Kameratextur, für den Sucher zusätzlich die Displaydrehung.

> **Seit #445 (30.12.2026)** steckt der Scan als Modus „3D scan“ in der Kamera-App (`:feature-scan`). Entwickelt wird nur am PC, Falks Entscheidung wegen Akku und Dateigröße (58 MB Bibliothek). Die Abschnitte zum Entwickeln am Handy, zur damaligen Rust-Bibliothek, „Quick preview“ und zur früheren Downloads-Ablage sind Geschichte.

## Kamerawechsel zwischen CameraX und ARCore (30.12., #445)

`ScanCameraTest` am Pixel 9 Pro, 20 Runden im selben Prozess, auf beiden Seiten je ein echtes Bild, kein Fehler. Vom Öffnen der Sitzung bis nach dem Schließen braucht ARCore 0,72 bis 0,77 s, CameraX vom Anmelden bis zur bestätigten Freigabe rund 0,35 s (Runden 18 bis 20). Bedingung ist das Warten auf `awaitClosed` nach dem Abmelden. ARCore ohne diese Bestätigung zu starten wurde nicht versucht. Der Test enthält nicht die Oberfläche der App und keine langen Scans. In der App einzeln geprüft: Start und Zurück, Zurück 0,3 s nach dem Auslöser, Home 0,5 s nach dem Auslöser, danach Foto und Video. Nach Home hielt niemand mehr die Kamera.

**Per adb kopierte Dateien** unter `Android/data/<App>` liest die App nur über eine ACL. `mktemp -d` und `tar` legen Ordner nur für den Besitzer an und sperren sie damit aus, der Import scheiterte dann. `scripts/import-scans` setzt deshalb die Gruppenrechte.

## Versuche und Messwerte

- Früher Hardwareversuch [#248](https://github.com/falkloewert/camera-app/issues/248), Pixel 9 Pro. Beim Rundgang 1.253 Tiefenkarten mit 160 × 90 Pixeln. Schon bei 46 cm maximalem Abstand vom Start war das Limit von 12.000 Punkten erreicht. Roh-Tiefe blieb im damaligen Versuch leer.
- Erste Scan-App, Stand dbd802e2e. Auswertung ab 6 cm Bewegung, Bestätigung ab 8 cm Abstand, 22 cm Raster. Falks Ergebnis zeigte 769 Punkte. Sein Eindruck war gute Ortsfestigkeit beim Hin- und Hergehen, aber zu wenige und zu späte Punkte. Dauer und Fläche wurden nicht gemessen. Der Hinweis auf weiterwachsende Punktzahlen im Stand stammt aus einem früheren Versuch.
- Zweite Stufe. Die Prüfung trennt Bewegung, neue Fläche und Darstellung. 4,5 cm Abstand zwischen Messungen, mindestens 2,5 cm Versatz innerhalb von 600 ms gegen langsame Drift. Zunächst 10 cm Raster, eine Bestätigung aus versetzter Position, Abstand zu Nachbarn und Ausschluss dichter Umgebung. Ab 18.000 Punkten wird gröber gerastert. Der Zähler zeigt aufbewahrte Punkte, keine Vollständigkeit.
- Für jeden neuen Punkt wird die Farbe aus dem aktuellen Kamerabild abgetastet. Weiße Ersatzfarbe bei fehlendem Bild. Die PLY-Datei enthält Positionen in Metern und RGB, keine Fotos und keine Kameraposen. Für einen fotorealistischen Gaussian Splat braucht es einen eigenen Aufnahmeversuch mit Bildern.

## Grenzen und nächster Versuch

Die Schwellen sind Versuchsparameter. Die JVM-Tests trennen langsame Drift, Rückkehr und neue Fläche. Ein Positionssprung oder eine ungenaue Tiefenkarte kann trotzdem eine bereits erfasste Wand versetzen. Am Pixel dieselbe Ecke erneut scannen, stillhalten, den Weg wiederholen und erst dann eine weitere Wand erfassen. Punktzahl und Ortstreue vergleichen, auch auf einer kahlen Wand. In der gespeicherten Ansicht Farben an klaren Kanten prüfen.

## Schwenken und Orientierung

Beim überwiegenden Drehen im Stand blieben in zwei Versuchen 75 beziehungsweise 151 Punkte. Beim anschließenden Versuch mit seitlicher Bewegung waren es rund 5.850 in etwa einer halben Minute. Die damaligen PLY-Dateien enthalten keinen Weg. Das ist ein Hinweis auf den Einfluss der Bewegung, kein kontrollierter Vergleich.

Die Draufsicht bleibt auf die erste horizontale Blickrichtung ausgerichtet. Der Ring beschreibt 24 Blickrichtungen am aktuellen Standort. Grau bedeutet angesehen, Weiß mindestens drei Treffer auf bestätigten Punkten nahe der Bildmitte, Gelb zeigt die nächste ungesehene Richtung. Der Ring ist keine Aussage über Vollständigkeit. Nach rund einem Meter wechselt die App den Standort. Weg und Ring bleiben nur während der Aufnahme sichtbar.

Ab etwa 5° Drehung darf eine frische Tiefenkarte Kandidaten liefern. Bei einem Bogen mit 2,5 bis 4,5 cm Versatz müssen Messungen auf 5 cm übereinstimmen. Reine Drehung bestätigt keine neuen Punkte. Für die Bewegungsprüfung zählen jetzt auch Kamerabilder zwischen Tiefenkarten. Die letzten 20 Kurzprotokolle unter `files/scan-reports` enthalten Dauer, maximale Entfernung vom Start, Bild- und Messzähler, erste Bestätigung und Abschlussgrund. Ohne Bilder oder Weg. Ältere Protokolle werden automatisch entfernt, bei Deinstallation der Test-App alle.

## Lokaler Versuch mit Gaussian Splatting

Der letzte reine Punktversuch lieferte 8.755 Punkte in knapp 45 Sekunden, 5.009 davon bei als Schwenk eingestuften Messungen. Der Median des nächsten Nachbarabstands lag bei rund 9 cm. Das reicht für die Orientierung. Die gespeicherten Farben einzelner Punkte enthalten zu wenig Bildinformation für ein nachträgliches Training.

Für eine Zimmerecke nutzt der Prototyp zusätzlich 5 bis 24 zeitlich passende RGB- und Tiefenansichten im Arbeitsspeicher. Das Kamerabild wird in die Achsen der Tiefenkarte umgerechnet. Zwischen zwei angenommenen Blickwinkeln liegen mindestens 9 cm Ortswechsel oder rund 9° Drehung. Ein einfacher Kontrast- und Helligkeitstest verwirft ungeeignete Ansichten. Erst ein zweiter Tiefentreffer aus mindestens 5,5 cm Entfernung bestätigt einen Kandidaten. Die dichte Initialisierung verwendet die Tiefenkarten direkt. Die 10-cm-Karte bleibt als Vorschau erhalten.

Das Training läuft nach Stopp auf der CPU. Es optimiert Farbe, Deckkraft und isotrope Größe von bis zu 40.000 Gaussians über drei Durchgänge durch die Trainingsbilder. Zentren bleiben fest. Keine blickabhängigen Farben. Eine Ansicht wird von Initialisierung und Training ausgeschlossen. Auf ihren gültigen Tiefenpixeln müssen nachher mindestens 25 % mit Deckkraft über 40 % dargestellt sein, der mittlere quadratische RGB-Fehler darf gegenüber der Initialisierung um höchstens 5 % steigen. Das ist eine grobe Plausibilitätskontrolle. Dünne Objekte, kleine Details und Kanten können unscharf oder doppelt erscheinen.

Der Betrachter beginnt an einer Aufnahmeposition und zeichnet mit OpenGL ES in Tiefenreihenfolge. Das eigene PLY v2 enthält die ursprüngliche Punktwolke, eine Startposition mit Blickachse und die Gaußparameter. Fremde Splat-Programme erwarten oft andere Felder. Ein einzelner Dateieintrag lässt sich als Ganzes löschen. Weder Bilder noch Kamerapfad werden dauerhaft gespeichert. Die Szene selbst kann private Details zeigen. Bei Abbruch, Pause, zu wenig Überschneidung oder Zeitlimit (60 Sekunden, Prüfung zwischen Schritten) bleibt die Punktwolke im bisherigen Format. Der Bericht enthält Ansichtsanzahl, Rechenzeit, Prüffehler und Abdeckung.

Geräteprobe mit `SceneTest`, Stand 24cda9eea. Zwölf synthetische Ansichten einer ebenen, gemusterten Wand mit fehlerfreien Tiefen und Posen ergaben 21.395 Splats. Auf dem Pixel 9 Pro dauerte die Berechnung 4,41 s. Der RGB-Fehler der ausgelassenen Ansicht sank von 0,005175 auf 0,001520 (quadratisches Mittel der Differenzen bei Kanalwerten von 0 bis 1, ohne Wurzel). Dateirundlauf bestanden. Über reale Tiefenfehler, Erwärmung und längere Scans sagt diese Einzelmessung wenig aus.

## Erster realer v2-Komplettscan (2026-12-29, Stand 17f885bf2)

**Gerät & Build:** Google Pixel 9 Pro (Tensor G4, Arm Mali-G715), Test-App `de.falkloewert.cameraapp.v2.debug.pr412`.

**Gemessenes (Bericht & lokale PLY-Auswertung):**
- **Aufnahme:** 72,7 s Dauer, erste Punkte nach 2,58 s, 12.198 Vorschaupunkte über ~5,8 × 7,9 × 3,9 m, max. 1,62 m vom Start, 24/24 Blickrichtungen gesehen und bestätigt. Tracking stabil (2.116 tracked, 14 untracked, 0 noDepth).
- **Training:** `captureAttempts=26`, `aligned=26`, `accepted=24`, `fit=trained`, `trainMs=7381`, 40.000 Gaussians (Limit erreicht). Prüfansicht: RGB-MSE 0,01773 → 0,00838, `coverage=0,995` (gilt nur für gültige Tiefenpixel dieser einen Prüfansicht, nicht für den ganzen Scan).
- **Räumliche Abdeckung im Splat vs. Vorschau:**
  - Vorschaupunkte decken alle zwölf 30°-Sektoren rund um die Mitte des Scans gleichmäßig ab (678–1.453 Punkte je Sektor).
  - Die 40.000 Gaussians konzentrieren sich auf einen Sektor (~120°–150°, 7 Sektoren haben 0 Splats). Bezogen auf 20-cm-Zellen deckt der Splat nur **27,2 % der Grundfläche** bzw. **23,4 % des 3D-Volumens** ab.
- **Splat-Parameter:** `sigma` Median 1,60 cm (P10 1,23 cm, P90 1,83 cm; entspricht ~0,98° FWHM bzw. ~18 Pixel Breite am Display). `opacity` Median 0,720 (P10 0,701, P90 0,734; kaum Bewegung vom Startwert 0,72).

**Falks Eindruck:**
- Die Umgebung wurde vollständig mit allen Ecken gescannt, im Ergebnis wurde aber nur ein Teil berechnet und die Ansicht wirkte sehr unscharf. Zielqualität ist ein fotorealistisches, hochauflösendes 3D-Modell (z. B. auch große Innenräume wie eine Kirche im Urlaub), das wie Urlaubsfotos betrachtbar ist; mehrere Minuten Hintergrund-Rechenzeit in der Galerie sind dafür ausdrücklich akzeptabel.

**Ursachen (im Code bestätigt):**
1. **Harte 24-Bilder-Obergrenze ohne Verteilung im Scan:** `Keyframes.wants()` (`Keyframes.kt`) stoppt ab `MAX_VIEWS = 24`. Bei einem 73-s-Scan sind die 24 Ansichten in den ersten ~10–15 s an der ersten Wand voll; die Vorschaukarte wächst weiter, für den Splat kommen keine weiteren Ansichten hinzu.
2. **Zu geringe Trainingsauflösung:** Keyframes werden auf 288 px Breite herunterskaliert (`ScanRenderer.kt`), die zugrundeliegende ARCore-Tiefe ist noch gröber und an Kanten verwaschen.
3. **Isotrope Kugeln mit festen Zentren & 40k-Limit:** Kugelförmige Splats ohne Rotation/Streckung, ohne Positions-Optimierung und ohne Densification (Split/Clone) erzeugen einen weichen Aquarell-Look; 40.000 Splats reichen nicht für einen ganzen Scan.
4. **Minimales CPU-Training:** 3 Durchläufe in Kotlin auf der CPU ändern Deckkraft und Größe kaum; leichte ARCore-Posenfehler über den Scan bleiben unkorrigiert.

**Schlussfolgerung:** Der Kotlin-CPU-Prototyp hat den Ende-zu-Ende-Pfad bewiesen, skaliert aber prinzipiell nicht auf fotorealistische 3D-Qualität. Eine Erhöhung der 24-Bilder-Grenze allein würde nur den ganzen Scan gleich unscharf zeigen.

## Ziel-Architektur & 4-Stufen-Plan (GPU-3DGS lokal auf Android)

**Ziel:** Hochqualitative, lokal auf dem Pixel 9 Pro berechnete 3D-Scans ohne Cloud. Geometrie als stabiles Gerüst (Tiefe nah + Foto-Abgleich fern) kombiniert mit echtem, anisotropem GPU-Gaussian-Splatting darüber. Rechenzeit von mehreren Minuten als Hintergrund-Warteschlange in der Galerie ist für Falk in Ordnung.

**Engine- und Lizenzprüfung (2026-12-29):**
- **Brush (`ArthurBrussee/brush`, Apache-2.0, Rust + Burn/CubeCL + `wgpu`/Vulkan):** Vollwertiges anisotropes 3DGS mit MCMC-Training, unterstützt Android `arm64-v8a` und hat eine schlanke Headless-CLI (`brush-cli`). Passt lizenz- und toolchain-seitig zu unserem bestehenden Rust-Setup. Hauptrisiko: Vulkan-Compute-Stabilität auf der Arm-Mali-G715-GPU des Pixel 9 Pro.
- **Referenz-Architektur `opensplat-android` (Apache-2.0):** Zeigt Ende-zu-Ende-Kombination aus ARCore-Capture, lokalem Feature-Matching/SfM (XFeat + Ceres) und Brush-Vulkan-Training auf Android.
- **Ausgeschlossen:** `Cross3DGS` steht unter **AGPL-3.0-or-later** und kommt wegen unserer Public-Ready-Lizenzregel (kein GPL/AGPL) nicht in Frage.

**Wichtige Grenze für große Motive (z. B. Kirchen):** ARCore Depth endet bei ca. 4–6 m. Für weit entfernte Wände/Gewölbe und gegen Posen-Drift über große Flächen reicht reine Tiefenkarte nicht; dafür braucht Stufe 3 lokalen Foto-Abgleich (Feature-Matching + Bundle Adjustment) mit ARCore-Posen als Startwert und metrischem Maßstab.

### Stufenplan & Status

| Stufe | Inhalt | Erfolgskriterium | Status |
|---|---|---|---|
| **1. GPU-Machbarkeit (Brush/Vulkan)** | `brush-cli` für `aarch64-linux-android` auf dem PC bauen, direkt auf dem Pixel 9 Pro (Mali-G715) mit synthetischem/offenem Testdatensatz laufen lassen. | Läuft ohne Vulkan-Treiberabsturz; gemessene Laufzeit, RAM, Erwärmung und visuelle Schärfe (PSNR + gerenderte Prüfansichten). | **Bestanden** (2026-12-29) |
| **2. Hochqualitäts-Capture-Paket** | Statt 24 × 288 px: 60–150 scharfe Fotos (höhere Auflösung, Verwacklungsfilter, über alle Richtungen/Bereiche verteilt) + ARCore-Posen + Tiefenkarten als lokales Scan-Paket speichern. | Vollständige 360°-Abdeckung; derselbe Scan lokal wiederholt trainier- und vergleichbar. | **Bestanden** (2026-12-29) |
| **3. Posen-Feinjustierung & Fernpunkte (SfM)** | Lokales Feature-Matching + Posen-Verfeinerung (Bundle Adjustment) auf Basis der ARCore-Startposen; 3D-Startpunkte auch für > 5 m Entfernung. | Keine Doppelkanten durch Drift; Decken/Wände > 5 m erhalten 3D-Geometrie. | **Bestanden** (2026-12-29) |
| **4. App-Integration („Entwickeln“ & GPU-Viewer)** | Native JNI-Anbindung (`scan-sfm` + Brush) als explizit vom Nutzer gestartetes „Entwickeln“ (mit Lastwarnung wegen spürbarem UI-Lag bei GPU-Last); echter anisotroper GPU-Splat-Viewer mit freier Bewegung im Scan. | Stabile lokale Entwicklung aus Roh-Scan-Paket, flüssige 3D-Ansicht, Falk-Abnahme am Pixel. | **Gebaut**, wartet auf Falks Abnahme (2026-12-29) |

### Ergebnis Stufe 1: Brush (Rust + Vulkan) auf dem Pixel 9 Pro (2026-12-29)

**Aufbau:**
- **Engine:** `ArthurBrussee/brush` (Commit `f0c682c`, Apache-2.0), Headless-Binary `brush-cli` auf dem Zorin-PC mit `rustc 1.97.1`, `cargo-ndk 4.1.2` und Android NDK `27.1.12297006` für `arm64-v8a` (API 31, Release) gebaut.
- **Zwei kleine Upstream-Stolpersteine beim Cross-Compile (für spätere Integration wichtig):**
  1. `crates/rrfd/src/android.rs` (UI-Dateiauswahl der Demo-App) kompiliert aktuell nicht gegen `jni 0.22`; für unseren Headless-/JNI-Einsatz brauchen wir `rrfd` nicht (Stub genügte).
  2. `crates/brush-process/src/train_stream.rs:452` nutzt das noch instabile `.map_or_default(...)` (`rustc 1.97.1` benötigt `.map_or(Default::default(), ...)`).
  3. Für Android-Integration existiert bereits das schlanke C-FFI-Crate `apps/brush-c` (`cdylib`, `TrainOptions` + `ProgressCallback`).
- **Benchmark-Datensatz (synthetisch, reproduzierbar):** 360°-Innenraum (6,0 × 7,0 × 3,6 m, vier Wände mit Mauerwerk, gerahmten Mustern, Buntglasfenster, Tür, 4 Säulen, Tisch, Kachelboden, Balkendecke), 40 Ansichten (640 × 480 px, 36 Training + 4 zurückgehaltene Prüfansichten über `--eval-split-every 10`), 16.000 Startpunkte (`points3d.ply`), `--sh-degree 2`, `--max-scene-batch-cache-size 512MiB`.

**Gemessenes direkt auf dem Pixel 9 Pro (`wgpu-wgsl-vulkan`, Arm Mali-G715):**
- **Lauf 1 (Smoke, 500 Schritte, max. 150k Splats, ohne beschreibbares `HOME`):**
  - Exit 0, keine Vulkan-Fehler. Dauer 85 s (davon ~48 s erstmaliges CubeCL-Kernel-Autotuning, danach ~7,7–8,0 Schritte/s).
  - Ergebnis nach 500 Schritten: 24.757 Splats (3,76 MB PLY), **PSNR 24,44 dB / SSIM 0,816** auf 4 ungesehenen Ansichten. Akku-Temperatur: 37,0 °C → 37,1 °C.
- **Lauf 2 (Qualität, 2.500 Schritte, max. 200k Splats, `--refine-every 100`, mit beschreibbarem `HOME`/`XDG_CACHE_HOME`):**
  - Exit 0, keine Vulkan-Fehler, CubeCL-Autotune-Cache sauber angelegt (~3,0 MB).
  - **Zwischenstand bei 1.250 Schritten (~3 min 34 s):** ~140k Splats, **PSNR 29,04 dB / SSIM 0,916**.
  - **Endstand bei 2.500 Schritten (497 s = 8 min 17 s):** 200.000 Splats (29 MB unkomprimierte PLY), **PSNR 29,08 dB / SSIM 0,922**. Im Dauerbetrieb bei 200k Splats liefen 100 Schritte konstant in ~23 s (~4,3 Schritte/s).
  - **Erwärmung:** Akku-Temperatur 36,7 °C → 37,3 °C (+0,6 °C über >8 min Dauerlast, kein spürbares Throttling-Problem).
- **Visuelle Prüfung (ungesehene Prüfansichten):** Alle vier Wände scharf rekonstruiert; feine Bleiglas-Linien, Mauerfugen, Türspalt und schräge Muster sind sauber und scharf dargestellt (kein Wattebällchen-Effekt mehr).

**Was Stufe 1 beweist — und was noch offen ist:**
- **Bewiesen:** Echtes, anisotropes 3DGS-GPU-Training (Brush/Burn/CubeCL/Vulkan) läuft stabil, thermisch gutmütig und mit hoher Schärfe direkt auf der Arm-Mali-G715-GPU des Pixel 9 Pro. ~1.250–1.500 Schritte (~3–4 min) erreichten im Synthetiktest bereits fast die volle Endschärfe.
- **Noch nicht bewiesen:** Verhalten auf **realen** Handykamera-Fotos mit echtem ARCore-Posenrauschen, wechselnder Belichtung, Bewegungsunschärfe und großen Distanzen (> 5 m). Genau das wird in **Stufe 2** (echtes Capture-Paket) und **Stufe 3** (Posen-Feinjustierung / SfM, z. B. XFeat + LiteRT + Ceres Solver, alle Apache-2.0/BSD-3) getestet.

### Umsetzung Stufe 2: Capture-Paket für einen kompletten Scan (2026-12-29)

- **Hohe Kamera-Auflösung:** `ScanActivity` wählt vor `session.configure()` die höchste unterstützte ARCore-Rückkamera-`CameraConfig` bis 2,5 MP (z. B. 1920 × 1080 bei 30 fps) statt des Standard-640×480-Streams.
- **Auswahl für einen kompletten Scan (`CaptureSet.kt`):** Bis zu 150 Ansichten (`MAX_CAPTURE_FRAMES = 150`), Mindestabstand 14 cm oder 11° Drehung, Geschwindigkeitsfilter (> 0,55 m/s oder > 32°/s verworfen), schneller Laplacian-Schärfe-/Helligkeitsfilter und Schärfe-Ersatz (+25 % schärfer am selben Ort). Ist das 150er-Budget voll, wird für neue Bereiche das redundanteste Paar ausgedünnt — kein Abbruch mehr nach der ersten Ecke. Aufnahmen laufen auch bei fehlender Tiefe (z. B. hohe Decken > 5 m).
- **Speicherformat (`CaptureRecorder.kt`):** Asynchrone JPEG-Kompression (Qualität 92) auf Hintergrund-Thread mit begrenztem Puffer (kein Bitmap-Stau im RAM). Nach Stopp entsteht in `files/captures/Scan-<Zeitstempel>/` ein direkt Brush-kompatibles Nerfstudio-Paket (`images/frame_XXXX.jpg`, `transforms.json` mit OpenGL-c2w-Posen und `camera.imageIntrinsics`, `points3d.ply`, `meta.json`). Maximal die letzten 5 Pakete bleiben privat im App-Speicher; die Punktwolke liegt heute ebenfalls privat in der App (früher in Downloads).
- **Offener Test:** Echter Komplett-Rundgang am Pixel 9 Pro → danach direkter Brush-Vulkan-Lauf auf diesem realen Capture-Paket, um echte Schärfe und den Bedarf an Posen-Feinjustierung (Stufe 3) zu messen.

### Ergebnis Stufe 2: Erster realer 1080p-Capture + Brush-GPU-Lauf auf dem Pixel 9 Pro (2026-12-29)

**Stolperstein & Fix beim Schärfefilter:**
- Im ersten Lauf (Commit `cf2dffd64`) lehnte der 1-Pixel-Laplacian-Filter bei 1920 × 1080 px alle 2.278 Versuche als „zu glatt“ ab (`MIN_SHARPNESS = 2.5`), weil die Pixel-ISP-Entrauschung den 1-Pixel-Gradienten auf glatten Innenwänden stark dämpft.
- Nach Umstellung auf auflösungsnormierten Abstand `delta = max(1, width / 320)` und `MIN_SHARPNESS = 1.0` (Commit `da5d40c4f`) lief die Erfassung auf Anhieb sauber.

**Gemessenes am Pixel 9 Pro (Scan 2, Stand `da5d40c4f`, 47 s Rundgang):**
- **Capture-Paket:** 46 scharfe Full-HD-Fotos (**1920 × 1080 px**, FOV 68,3° × 42,1°, nur 6,7 MB gesamt), Schärfe Median 8,08 (Min 1,43, Max 22,29), 19 Ansichten automatisch durch schärfere Bilder ersetzt, 10 von 12 Richtungssektoren rundum abgedeckt, 4.971 farbige Startpunkte (`points3d.ply`).
- **Koordinaten- & Farbprüfung:** Projektion der Startpunkte über Brushs `opengl_c2w_to_pose` traf die echten JPEGs direkt (mittlere RGB-Abweichung 26,4 vs. 35,8 bei R/B-Tausch und > 53 bei Achsenspiegelung) — OpenGL-Pose, `imageIntrinsics` und NV21-Farbkanäle stimmen exakt.
- **Brush-Vulkan-Training direkt auf dem Pixel 9 Pro (`--max-resolution 960`, 40 Trainings- / 6 ungesehene Prüfansichten, SH-Grad 2, 2.000 Schritte):**
  - Exit 0, keine Vulkan-Fehler. Dauer 518 s (8 min 38 s inkl. erstmaligem 960×540-Autotuning), Akku 39,6 °C → 41,8 °C (+2,2 °C).
  - **Iter 1.000:** 34.026 Splats, **PSNR 21,06 dB / SSIM 0,840**.
  - **Iter 2.000:** 70.781 Splats (10 MB unkomprimierte PLY), **PSNR 21,97 dB / SSIM 0,848**.
- **Visuelle Auswertung (ungesehene Prüfansichten):** Deutlicher Sprung gegenüber dem v2-CPU-Splat — echte Strukturen, Kanten und mehrere Bereiche sauber erkennbar, keine Wattebällchen mehr. Sichtbare Rest-Unschärfen an feinen Details und Randbereichen haben drei klare Ursachen:
  1. **Geringe Ansichten-Überlappung** (40 Trainingsbilder für einen ganzen Scan sind dünn; Ziel für einen Komplettscan: 80–150 Bilder mit höherer Überlappung).
  2. **Rohe ARCore-Posen ohne Feinjustierung:** Leichtes Positions-/Winkelrauschen (1–3 cm / ~0,5°–1°) zwischen Schwenks zwingt Brush zum Weichzeichnen feiner Kanten — genau das bestätigt den hohen Wert von **Stufe 3 (lokales Feature-Matching + Bundle Adjustment)**.
  3. **Splat-Wachstum bei 70k / 2.000 Schritten noch nicht ausgereizt** (PSNR stieg noch weiter an).

**Bewertung Kamera & Schwenk-Verhalten (Falks Fragen):**
- **1× vs. Ultrawide (0,5×):** Bei 1× bleiben (ARCore nutzt ohnehin 1×; optisch lichtstärker, weniger Rauschen und Randverzerrung).
- **Schwenken vs. seitliche Bewegung:** Weiße Tiefenpunkte brauchen physikalisch seitlichen Versatz (Stereo-Baseline); die Stufe-2-Fotoaufnahme sammelt dagegen auch beim ruhigen Schwenken alle ~11° weiter. Im ersten Fehlversuch verlor ARCore an einer strukturlosen weißen Wand für ~11 s das Tracking (`untracked=336`).
- **Systemlast beim GPU-Training (Falks Beobachtung):** Während Brush auf dem Pixel 9 Pro trainierte, ruckelte das Handy auch bei normaler Bedienung deutlich. Konsequenz für Stufe 4 / spätere App-UX (auch in Issue #411 vermerkt): Scans zuerst als Roh-Paket sichern und **„Entwickeln“** erst bewusst vom Nutzer auslösen lassen (mit Last-/Wärmehinweis), statt unbemerkt im Hintergrund zu trainieren.

### Ergebnis Stufe 3: Eigener Rust-SfM-Kern `scan-sfm` + Vorher/Nachher am Pixel 9 Pro (2026-12-29)

**Umsetzung (`rust/scan-sfm`, Apache-2.0, reines Rust, 1,9 MB `arm64-v8a`-Binary):**
- Mehrskalige DoG-Keypoints + 128-dim RootSIFT-Deskriptoren (räumlich in 16×10 Zellen verteilt, parallel via `rayon`), Posen-geführte Paarwahl, gegenseitiger Lowe-Ratio-Test + 8-Punkt-RANSAC-Essential-Matrix, Union-Find-Tracks, lineare + Gauß-Newton-Triangulation (bis 45 m Reichweite für hohe Decken/Kirchen), zweistufiges **Schur-Komplement-Levenberg-Marquardt Bundle Adjustment** mit Huber-Loss und weichem ARCore-Metrik-/Schwerkraft-Prior.
- Keine GPL/AGPL-Abhängigkeiten, kein OpenCV/Ceres/TFLite-Overhead; kompiliert für `arm64-v8a` in ~3–9 s.

**Gemessenes direkt auf dem Pixel 9 Pro am selben 46-Foto-Realscan (Scan 2):**
- **Laufzeit `scan-sfm` nativ auf dem Pixel:** **5,14 s** (2,58 s Features für 15.425 Keypoints, 2,24 s Matching für 120 verifizierte Paare / 7.903 Inlier, 0,18 s Bundle Adjustment).
- **Reprojektionsfehler (Kameraposen-Genauigkeit):** Vor BA (rohes ARCore) **Median 2,79 px / Mittel 4,24 px** → nach BA **Median 0,68 px / Mittel 0,78 px** (Sub-Pixel!).
- **Gemessene ARCore-Drift korrigiert:** Position **Median 1,65 cm** (max. **8,15 cm**), Rotation **Median 0,42°** (max. **2,32°**).
- **3D-Punkte:** 1.869 präzise SfM-Landmarks (max. Tiefe 5,49 m, davon 4 Punkte > 5 m; im Unit-Test mit 18-m-Gewölbe zuverlässig > 15 m trianguliert) + 4.971 mit-transformierte ARCore-Punkte = 6.840 Startpunkte.
- **Direkter Brush-Vorher/Nachher-Vergleich am Pixel 9 Pro (identische Parameter: 960 px, 2.000 Schritte, 40 Train / 6 ungesehene Eval):**
  - **Stufe 2 (rohes ARCore):** 70.781 Splats, **SSIM 0,848**, PSNR 21,97 dB (518 s).
  - **Stufe 3 (+5,14 s `scan-sfm`):** 90.248 Splats, **SSIM 0,871 (+0,023!)**, PSNR 21,91 dB gesamt (507 s, Akku 37,5 °C → 38,4 °C).
  - **Per-Ansicht-PSNR auf den 6 ungesehenen Ansichten:** Strukturierte Ansichten sprangen um **+1,28 dB (auf 26,01 dB)**, **+1,75 dB** und **+1,90 dB** nach oben; visuell wurden feine Details, dünne Strukturen und Lichtpunkte scharf statt verwaschen. Auf 2 weitgehend strukturlosen, kaum überlappten Wand-/Deckenansichten fiel der PSNR leicht (-2,2 dB), was bestätigt, dass für makellose Vollräume 80–150 gut überlappte Fotos nötig sind.

### Ergebnis Stufe 3.5: Qualitäts-Optimierung (`scan-sfm` v3.5 + Brush High-Quality-Presets, 2026-12-29)

**Erweiterungen an `rust/scan-sfm` (3 Unit-Tests grün, `clippy -D warnings` ohne Befund):**
1. **Belichtungs- & Weißabgleich-Normalisierung (`exposure.rs`):** Misst 5×5-Patch-Helligkeiten im linearen Licht an allen verifizierten Feature-Matches und löst ein globales Log-Gain-System (Mittelwert 0, sanfte Highlight-Kompression ab 0,85, paralleler JPEG-Export Qualität 94). Auf dem realen 46-Foto-Scan glich dies reale Auto-Exposure-Sprünge um den Faktor **2,4×** (`gain` 0,65 bis 1,55) aus und entfernte die grauen Nebelwolken vor glatten weißen Wänden/Decken sichtbar.
2. **Gemeinsame Brennweiten- & Linsenverzeichnungs-Optimierung (`ba.rs`, `io_fmt.rs`):** Pass 2 optimiert zusätzlich globale `(focal_scale, k1, k2)` mit sanftem Prior und exportiert `camera_model: "OPENCV"` direkt für Brush. Am Realscan: `focal = -0,31 %`, `k1 = +0,0255`, `k2 = -0,0368`; Reprojektionsfehler sank weiter auf **Median 0,67 px / Mittel 0,77 px** (1.872 Landmarks, 5.316 Beobachtungen, 6 Punkte > 5 m).

**Kontrollierte Brush-Ablation auf denselben 46 echten Fotos (40 Train / 6 ungesehene Eval, gemessen auf Zorin-PC AMD Vulkan GPU zur schnellen Abstimmung):**

| Lauf | Parameter | Splats | PSNR (Eval) | SSIM (Eval) | PC-Zeit | Befund |
|---|---|---:|---:|---:|---:|---|
| Stufe 2 (Pixel) | Rohes ARCore, 960 px, 2.000 Schr., SH2 | 70.781 | 21,97 dB | 0,848 | (518 s Pixel) | Deutlich unscharf an Kanten/Details |
| Stufe 3 (Pixel) | `scan-sfm` (nur Posen), 960 px, 2.000 Schr., SH2 | 90.248 | 21,91 dB | 0,871 | (507 s Pixel) | Feine Details scharf, aber Nebel auf weißer Decke |
| **3.5 A** | `scan-sfm` v3.5 (Belichtung + `k1/k2`), 960 px, 2.000 Schr., SH2 | 90.787 | 21,22 dB | 0,870 | 17 s | Basis-Referenz für v3.5 |
| **3.5 B (Sieger)** | `scan-sfm` v3.5 + **`--render-mode mip`, 1280 px, 4.500 Schr., `growth-stop 3400`, max 250k Splats, SH3, `ssim-weight 0.25`** | ~250k (57 MB PLY) | **23,54 dB** | **0,897** | 29 s | **Klarer Sieger:** fotonahe Schärfe, sauber weiße Decke ohne Nebel, beste Generalisierung auf ungesehene Winkel |
| **3.5 C** | `scan-sfm` v3.5 + `mip`, 1600 px, 7.000 Schr., max 400k Splats, SH3 | 346.789 (79 MB PLY) | 21,55 dB | 0,892 | 59 s | Overfitting bei nur 40 Trainingsfotos (schlechter auf ungesehenen Winkeln als B) |

**Empfohlene Standard-Einstellung („Sieger-Preset B“) für Stufe 4:**
- Vorverarbeitung: `scan-sfm` v3.5 (Belichtungs-Abgleich + Posen + `OPENCV` `k1, k2` + gemergte Start-Punktwolke).
- Brush-Parameter: `--render-mode mip --max-resolution 1280 --total-train-iters 4500 --growth-stop-iter 3400 --max-splats 250000 --refine-every 100 --sh-degree 3 --ssim-weight 0.25 --max-scene-batch-cache-size 512MiB`.
- **Pixel-9-Pro-Kompatibilitätsprobe (2026-12-29):** `scan-sfm` v3.5 lief nativ auf dem Pixel in **5,28 s** (inkl. parallelem JPEG-Belichtungs-Export); Brush mit Sieger-Preset B (`--render-mode mip`, `OPENCV`, `SH3`, 1280 px) lief im 100-Schritte-Smoke auf Mali-G715 fehlerfrei (37 s inkl. Shader-Kompilierung, Exit 0).
- Optionale Capture-Nachschärfung in Stufe 4: Abstand in `CaptureSet.kt` leicht enger (z. B. `0,11 m` / `8,5°` statt `0,14 m` / `11°`), damit ein 1-Minuten-Rundgang ~80–130 Fotos mit voller Überlappung liefert.
- Produkt-Hinweis für Stufe 4: Immer in voller 1080p-Qualität roh aufnehmen (keine verwirrenden Qualitäts-Schalter in der Kamera); beim bewussten „Entwickeln“ in der Galerie standardmäßig das Sieger-Preset nutzen (mit Last-/Wärmehinweis; optional „Schnelle Vorschau“ ~1–2 Min zum Lücken-Check).

### Umsetzung Stufe 4: Entwickeln und 3D-Ansicht in der App (2026-12-29)

**Native Bibliothek (`rust/scan-develop`):**
- Eine JNI-Bibliothek `libscan_develop.so` (nur `arm64-v8a`): `scan-sfm`, dann Brush, dann Datei fertigstellen.
- **Nicht über `brush-c`:** Dessen `TrainOptions` kennen weder `render-mode` noch `growth-stop-iter`, `max-splats`, SH-Grad oder `ssim-weight` und verschlucken Warnungen und Fehler. Preset B wäre damit nicht einstellbar. Deshalb ruft das Crate `brush-process` direkt mit denselben Optionen wie die Kommandozeile auf.
- **Die zwei Build-Hinweise aus Stufe 1:** `rrfd` ist durch einen lokalen Platzhalter ersetzt (`[patch]` in `Cargo.toml`). `map_or_default` braucht keine Änderung mehr, weil `rust-toolchain.toml` Rust 1.100.0 festlegt, die Version aus Brushs eigener CI. `Cargo.lock` stammt von Brush, sonst passen die Vorabversionen von Burn nicht zusammen.
- Gradle baut die Bibliothek auf dem PC mit (erstes Mal 3,5 min, danach Sekunden). In der GitHub-CI ist sie abgeschaltet, dort zeigt die App „This build cannot develop rooms“. Die APK wächst auf rund 90 MB.

**Roh speichern, bewusst entwickeln:**
- Jeder Scan behält alle 1080p-Fotos, bis er gelöscht wird. Die frühere Grenze von fünf Paketen ist weg, auch Pause und Tracking-Fehler verwerfen nichts mehr.
- „Develop“ fragt nach (Wärme, Dauer, Ladekabel) und bietet daneben „Quick preview“ an, solange es noch keinen vollen Scan gibt. Kein Training ohne Tippen.
- Das Entwickeln läuft als Vordergrunddienst in einem eigenen Prozess. Abbrechen beendet den Prozess, damit wirkt es sofort und gibt den Grafikspeicher frei. Stürzt der Grafiktreiber ab, bleibt die App stehen.
- Ergebnis: `Scan-<Zeit>-3d.ply` (früher `-preview.ply`) in der privaten Ablage bzw. im Export, das übliche Gaussian-Splat-Format, auch in anderen Programmen lesbar. Der CPU-Trainer und sein Betrachter sind entfernt. Alte v2-Dateien öffnen weiter, aber nur als Punktwolke.

**3D-Ansicht (`SplatRenderer.kt`, OpenGL ES 3):**
- Flache, gedrehte Ellipsen mit blickabhängigen Farben bis SH3, von hinten nach vorn gemischt, mit derselben Mip-Formel wie Brush im Training.
- **Oben ist oben:** ARCore liefert Y nach oben (Schwerkraft). Brush schätzt die Achse aus den Fotos und liegt bei Hochkant falsch, deshalb schreibt `scan-develop` `0 1 0` und den Startblick selbst in die Datei.
- **Stolperstein:** Lädt man SH-Werte als 32-Bit-Float in eine 16-Bit-Textur, bleiben sie im Emulator ohne Fehlermeldung null, der Scan wird grau. Jetzt rechnet die App selbst in Halb-Floats um.
- Umsehen mit einem Finger, gehen mit Joystick, ↑/↓ für die Höhe, zwei Finger zum Ziehen, Reset. Solange sich das Bild bewegt, zeichnet die App gröber, im Stand wieder scharf.

**Aufnahme:** Abstand 0,11 m / 8,5°, weiter höchstens 150 Fotos. Im JVM-Modell eines einminütigen Rundgangs entstehen 80 bis 130 Fotos. Am Pixel noch nicht nachgemessen.

**Gemessen am Pixel 9 Pro (46-Foto-Realscan aus Stufe 2):**

| Lauf | Dauer | Splats | Akku-Temperatur | Datei |
|---|---:|---:|---|---:|
| Quick preview (500 Schritte, 640 px, SH0) | 93 s, mit einmaliger GPU-Einrichtung | 27.628 | bis 36,4 °C | rund 2 MB (errechnet) |
| Develop (Preset B, 4.500 Schritte) | 2.163 s (36 min), App im Hintergrund | 250.000 | 35,9 bis 38,4 °C | 59 MB |

- `scan-sfm` braucht davon 8,4 s und senkt den Reprojektionsfehler von 2,77 auf 0,67 px.
- Tempo: anfangs rund 200 Schritte pro Minute, ab 250.000 Splats konstant 105. Kein Einbruch durch Wärme.
- **Akku:** Das Kabel war während des Laufs 12,5 min abgezogen (21:48 bis 22:00 Uhr). In dieser Zeit sank die Ladung um rund 183 mAh, das sind etwa 880 mA im Schnitt. Hochgerechnet auf 36 min rund 530 mAh oder **etwa 12 %** des Akkus (4.290 mAh gelernte Kapazität), Display teils an. Die Schnellvorschau zog ohne Kabel rund 17 mAh, unter 1 %. Ein kompletter Lauf ohne Kabel ist nicht gemessen.
- Dieselbe Rechnung dauert auf dem PC 29 s.
- Quick preview des 27-Foto-Scans lief bei ausgeschaltetem Bildschirm und ohne Ladekabel bis zum Ende. Ein volles Develop mit ausgeschaltetem Bildschirm ist nicht geprüft.
- Abbrechen nach 35 Schritten: Prozess sofort weg, keine Reste, alle 46 Fotos noch da.
- 3D-Ansicht, 250.000 Splats, 900 × 1760, ohne Fenster gemessen, vier Blickrichtungen: 11 bis 53 ms pro Bild im Stand, **8 bis 20 ms in Bewegung**. Laden der Datei 2,7 s.
- Sichtprüfung: Pflanze, Lichterkette, Lampe und Türrahmen vom Startpunkt aus fast wie ein Foto. Richtungen mit wenigen Fotos und Stellen weit weg vom Laufweg sind Nebel. Mehr Rechenzeit hilft dort nicht, nur mehr Fotos.

**Offen:** PSNR/SSIM der App-Läufe (sie nutzen alle Fotos, es bleibt keine Prüfansicht übrig), neue Aufnahmedichte an einem echten Rundgang, Dauer mit 80 bis 150 Fotos, Motive größer als ein Zimmer. Die Rohfotos liegen im App-Speicher und gehen beim Entfernen der Test-App verloren, die fertigen 3D-Dateien nicht. Falk will sie behalten: vor `scripts/testapp aufraeumen` sichern (Befehl in `.agents/skills/test-camera-app.md`, „Separater Scan-Test“). Die GitHub-CI prüft `scan-sfm` und `scan-companion`; `scan-develop` (Brush) baut sie nicht.

### Zweiter Scan & Blickwinkel-Messung (2026-12-30, Stand PR #412 `2ca9f13f2`)

**Neuer Scan (`Scan-20261230-130137-240`, anderes Motiv als am 29.12., kein direkter Vergleich):**
- **Aufnahme:** 36,5 s, **47 Fotos** (1920 × 1080, 15 durch schärfere ersetzt, 157 wegen Geschwindigkeit verworfen), 1.928 Punkte, Laufweg 3,34 m in kleinem Bewegungsfeld (0,53 × 0,51 × 0,56 m, max. 59 cm vom Start, 7 von 24 Richtungssektoren).
- **Develop am Pixel 9 Pro (Preset B, 4.500 Schritte):** **2.281 s (38 min 1 s)**, **239.978 Splats**, 56,6 MB PLY, Akku-Temperatur ~37,2 °C (ohne Kabel). `scan-sfm` lief 6,0 s (251 verifizierte Paare, 958 Landmarks, Reprojektionsfehler **4,35 → 0,80 px**, Posenkorrektur Median 1,42 cm, `k1 = +0,0222`).
- **Speicherbedarf gemessen am Pixel:** Alltags-App `:app-v2` Release 29 MB; ARCore + Scan-UI + 3D-Viewer zusammen < 1 MB; allein der lokale Trainer `libscan_develop.so` braucht **58,5 MB im APK (113 MB entpackt)**.

**Blickwinkel-Schwelle gegen Nebel (gemessen an allen drei gesicherten Scans und beiden fertigen 3D-Scans):**
Für jeden Oberflächenpunkt (`points3d.ply`) wurden zwei Kennzahlen gegen die fertigen 3D-Splats im 20-cm-Umkreis verglichen: reine Fotozahl vs. **verschiedene Blickwinkel mit ≥ 8° Parallaxe** (Winkel zwischen den Sichtstrahlen Kamera → Punkt; reines Drehen auf der Stelle zählt immer als 1). Nebelanteil = Anteil aufgeblähter Splats (> 8 cm) an `(scharfe Splats < 4 cm mit Opazität > 0,2 + aufgeblähte Splats)`.

| Blickwinkel (≥ 8° Parallaxe) | 46-Foto-Scan (29.12.): scharfe Opazität / Nebelanteil / Lücken (<1) | 47-Foto-Scan (30.12.): scharfe Opazität / Nebelanteil / Lücken (<1) |
|---|---|---|
| **0 (fehlt)** | 20,2 / 2,1 % / 0 % (n=58, Rand) | 1,7 / **40,8 %** / **41,9 %** (n=31) |
| **1 (auch bei 6–9 Rohfotos!)** | 16,2 / 3,7 % / 8,3 % (n=2.021) | 11,6 / **40,3 %** / 12,6 % (n=1.096) |
| **2** | 21,9 / 3,0 % / 9,6 % (n=2.049) | 27,9 / 6,4 % / 6,0 % (n=662) |
| **3 (genug)** | **67,5** / 2,5 % / 4,5 % (n=691) | **169,7** / **0,3 %** / **0,8 %** (n=129) |
| **4+** | **131,0** / **1,1 %** / **1,3 %** (n=152) | **555,7** / **0,1 %** / **0,0 %** (n=10) |

- **Befund:** Reine Fotozahl trennt scharf und neblig kaum (im 47-Foto-Scan hatten die Sektoren 0°–60° im Median 6–9 Rohfotos aus fast derselben Position, blieben aber bei 1 Blickwinkel und 50–74 % Nebelanteil). Ab **3 verschiedenen Blickwinkeln mit ≥ 8° Parallaxe** springt die scharfe Splat-Dichte in beiden unabhängigen Scans um das **3- bis 6-Fache** und der Nebel verschwindet (0,3–2,5 %). Im 27-Foto-Scan erreichten nur 3,8 % der Punkte ≥ 3 Blickwinkel, im 46-Foto-Scan 17,0 %, im 47-Foto-Scan 7,2 %.
- **Festgelegte Schwelle für #416:** `fehlt` = 0, `wenig` = 1–2, `genug` = **≥ 3 Blickwinkel mit ≥ 8° Parallaxe** (inkl. Verdeckungsprüfung über 32×18-Mini-Tiefenkarte je Foto). In der synthetischen 4×5-m-Szene bleibt Drehen im Stand bei 0 % „genug“, während ein normaler Rundgang 76–96 % der anvisierten Wände auf „genug“ bringt.

### Live-Abdeckung im Scan (#416, 2026-12-30)

Im ersten Geräteversuch (#419) bewegten sich Abdunklung und Schraffur mit den Schwankungen der Tiefenkarte. Falk wählte Konzept C. Die Karte hält jetzt für jeden bestätigten Punkt Ort, Kamerafarbe und Flächennormale am Scananker fest. Die Normale entsteht aus vier benachbarten Tiefenmessungen. OpenGL ES 3 zeichnet kleine ausgerichtete Flächen und an jeder behaltenen Kamerapose einen 10 cm breiten Rahmen. Beim Durchgehen blendet der Rahmen zwischen 65 und 25 cm Abstand aus. Die aktuelle Tiefe verdeckt Geometrie ab 18 cm Vorsprung. Ohne Tracking verschwinden Flächen und Rahmen. Das Kamerabild startet bei halber Helligkeit und geht mit den ersten Kacheln auf 18 % zurück. Der Schwarzbildtest misst weiter die volle Helligkeit.

- **Sichtbarkeit.** Erst ein erfolgreich geschriebenes JPEG zählt. Ein Foto ohne Tiefe bleibt zum Entwickeln erhalten, belegt aber keine Fläche. Foto und Tiefenkarte haben eigene Brennweiten und Bildmitten. Die Prüfung lässt 5 % Bildrand frei und verwirft streifende oder rückseitige Blicke. Pro 32 × 18 Tiefenraster zählt der nächste gültige Wert je Zelle, mit 18 cm Toleranz. An Kanten kann daher auch eine sichtbare Wand noch blass bleiben.
- **Blickwinkel.** Jede Marke speichert ihre sichtbaren Fotos als Bitmenge. Eine Fläche wird farbig, sobald es ein Trio mit paarweise mindestens 8° gibt. Für die Suche werden ausreichend getrennte Strahlen verbunden und auf einen gemeinsamen dritten Nachbarn geprüft. Auch spät bestätigte Punkte sehen alle bisherigen Fotos. Vor jedem Austausch muss für jede fertige Marke ein Trio ohne den Kandidaten übrig bleiben. Diese Prüfung wiederholt sich nach dem JPEG-Schreiben, weil inzwischen neue Marken hinzukommen können.
- **Grenzen.** Dunkel bedeutet unbestätigt. Auch Glas, ferne Decken und fehlende Tiefe können dunkel bleiben. Der Ring betrachtet nur Punkte bis 1,1 m über oder unter der Starthöhe. Weiß ab drei Punkten im Sektor und mindestens drei Fünfteln mit genügend Blickwinkeln. Leere Sektoren bleiben offen. Die Schätzung betrifft die beobachteten Flächen, eine Garantie gegen Nebel gibt es nicht. In der privaten Datei `coverage.bin` stehen Kennung und Version, Punktzahl und eine Stufe je Punkt in PLY-Reihenfolge. Der PC erhält diese Datei nicht.
- **Budget.** 18.000 Marken und 150 Rahmen in einem Zeichenaufruf. Je 48 Byte pro Instanz ergeben maximal 871.200 Byte je Puffer auf CPU und GPU. Tiefenkopien der Fotos belegen roh höchstens 172.800 Byte, Sichtbits 432.000 Byte zuzüglich Objektverwaltung. Ein wiederverwendeter NV21-Puffer belegt bei 1080p rund 3,1 MB. Die App wählt bei gleicher Fotoauflösung die schnellste angebotene Konfiguration. Ziel sind 60 Renderbilder/s (16,7 ms). Ein neues Kamerabild kann seltener eintreffen. `renderFrames` und `tracked` im lokalen Bericht getrennt beurteilen. Flüssigkeit, Wärme und Ortstreue am Pixel bleiben zu prüfen.

**Grafikmessung auf dem Pixel 9 Pro** (Stand `ee0764648`, Test-App #421). Der fensterlose GLES3-Test zeichnete einen künstlichen Rundgang bei 1080 × 2160 mit 8.532 Flächen, 150 Rahmen und einer Tiefentextur von 160 × 90. Nach 20 Aufwärmbildern folgten 120 Einzelmessungen einschließlich `glFinish`. Median 1,84 ms, 95. Perzentil 3,92 ms. Das ist der Aufwand für die bereits aufgebaute Geometrie. Kamerabild, Tracking, Kartenaufbau, Abdeckungsberechnung, JPEG-Schreiben und Anzeige auf dem Display fehlen in dieser Messung.

### Den Scan aus der Dunkelheit hervorholen (#416, Nacharbeit am 30.12.)

Die erste Geräteprobe zeigte schon bei neun Fotos viele überlappende, schräg stehende Platten. Die Ränder jeder einzelnen Fläche konkurrierten mit den echten Fotorahmen. Auch die gespeicherte Einzelpunktfarbe verdeckte Details. Falk möchte das echte Kamerabild dort sehen, wo die Abdeckung wächst.

Der Sucher zeigt jetzt durchgehend das Kamerabild in voller Auflösung. Die Geometrie am Scananker steuert ausschließlich die Helligkeit. Ein Tiefendurchgang begrenzt die Beiträge auf die vordere Fläche mit 12 cm Spielraum. Weich auslaufende Flächen bilden zwei getrennte Masken für erfasste und ausreichend abgedeckte Stellen. Pro Kanal zählt das Maximum. Überlappungen hellen dadurch eine Wand nicht mehrfach auf. Lediglich die Masken laufen mit einem Drittel der Breite und Höhe. Bei 1080 × 2160 benötigen sie samt Tiefenpuffer rund 1 MB.

Bei laufendem Scan bleiben unbestätigte Stellen bei 18 % des Kamerasignals, teilweise erfasste bei 56 %, vollständig erfasste bei 100 %. Nur dünne Linien zwischen nahen, ähnlich ausgerichteten Messpunkten und die tatsächlichen Foto-Rahmen werden darüber gezeichnet. Über größere Tiefensprünge gibt es keine Verbindung. Die PLY behält weiterhin die gemessenen Punktfarben. Der Test mit künstlichem Kamerabild prüft ausdrücklich, dass die Aufnahmefarbe durchscheint, selbst wenn die hinterlegte Punktfarbe völlig anders ist.

**Wiederholung der Grafikmessung am Pixel 9 Pro**, Stand `77770f664`. Gleiche künstliche Szene und gleiche Auflösung wie oben, jetzt mit Helligkeitsmaske und Netzlinien. Median 2,595 ms und 95. Perzentil 4,432 ms über 120 Bilder. Die Bildtests für gleichmäßige Helligkeit, Farbe, Linien, Lücken, Verdeckung und Rahmen liefen auf dem Pixel und im Emulator erfolgreich. Die Beurteilung im echten Motiv steht noch aus.

### Ein Netz, das auf den Gegenständen liegt (#416, zweite Nacharbeit am 30.12.)

**Falks Befund:** Blasen um Gegenstände und frei im Scan, das Netz liegt nicht auf den Dingen, der Moment eines Fotos ist kaum zu merken. Die Fotorahmen im Scan braucht er nicht.

**Messung an seinem Scan** (150 Fotos, 12.823 Live-Punkte). Vergleichsmaß war der daraus entwickelte 3D-Scan, dessen Tiefe zwischen verschiedenen Fotos im Median auf 3,4 cm übereinstimmt.

- Die Live-Punkte lagen im Median 12 cm daneben, jeder zehnte über 37 cm. Das gilt auch mitten auf glatten Wänden, nicht nur an Kanten.
- Ursache: Ein Punkt entstand aus zwei Tiefenbildern und blieb dann für immer so stehen. Ein einzelnes geglättetes ARCore-Tiefenbild ist so ungenau, aber aus jedem Blickwinkel anders. Mittelt man 12 oder mehr Punkte derselben Stelle, sinkt der Fehler von 13 auf 4 bis 5 cm.
- Die sichtbaren Blasen waren die runden Flächen je Punkt (bis 23 cm Radius) an falschen Orten, dazu die verrauschte Live-Tiefe als Verdeckungsprüfung.

**Neuer Aufbau** (`ScanFusion`, `FusionWorker`, `LiveMesh`): Alle Tiefenbilder fließen in ein Volumen aus 4-cm-Würfeln (TSDF), daraus entsteht mit Surface Nets eine geschlossene Fläche. Tiefenkanten zählen nicht, lose Stücke unter etwa 0,1 m² bleiben unsichtbar, leer gemessene Stellen verschwinden wieder. Im Stand wird nicht gemittelt, sonst verfestigt sich derselbe Fehler. Das Netz verdeckt sich selbst, die Live-Tiefe wird zum Zeichnen nicht mehr gebraucht. Die Helligkeit kommt aus Abdeckungsproben alle 16 cm (`Mark`), weich dazwischen. Schmale Säume um Gegenstände schließt eine Unschärfe der Maske. Eine Probe mit genügend Blickwinkeln bleibt fertig, auch wenn die Fläche noch etwas wandert, denn ihre Ersatzfotos können schon verworfen sein.

**Wichtigster Kniff:** Zu kurz gemessene Tiefe muss die Wand genauso weit nach vorn ziehen wie zu lang gemessene nach hinten. Mit dem üblichen Abschneiden hinter der Fläche wanderten Wände 11 cm nach hinten und nur 68 % der Flächen schlossen sich. Mit doppelter Reichweite dahinter: keine Verschiebung, 95 %, Fehler im Median 6 statt 11 cm.

**Woher diese Zahlen stammen:** aus einer Simulation. Kameraweg und Tiefe kommen aus Falks entwickeltem Scan, darauf liegt künstlicher, räumlich und zeitlich zusammenhängender Fehler, etwas stärker als am echten Scan gemessen. Echte ARCore-Tiefe war bis dahin nie gespeichert worden. Debug-Builds legen sie jetzt als `depth.bin.gz` neben die Fotos, sie geht nicht an den PC und verschwindet mit dem Scan.

**Offen:** Fensterglas bleibt lückenhaft. Rohe Tiefe und 18-cm-Prüfung klärt der nächste Abschnitt.

**Pixel 9 Pro**, Debug-Build, künstliche Szene 6 × 6 × 2,8 m, 80.180 Ecken: ein Tiefenbild einrechnen 18 ms (95 %: 23 ms), neues Netz 54 ms (85 ms), beides neben der Kamera auf eigenem Thread. Zeichnen bei 1080 × 2160 3,0 ms (6,4 ms). Der Grafiktreiber des Pixels lehnte einen Shader ab, den der Emulator annahm (Variable mit dem Namen der eingebauten Funktion `step`).

### Echte Tiefe ausgewertet, Pause, 300 Fotos (#416, dritte Nacharbeit am 30.12.)

**Falks Befund:** viel besser. Das Limit von 150 Fotos war zu niedrig (nach dem Limit gab es im 93-s-Scan noch 16 Tauschaktionen, die jedes Mal aufleuchteten), das Netz soll durchsichtiger sein, und er sieht nicht, wo noch Lücken sind, ohne überall hinzuzeigen.

**Echte ARCore-Tiefe** (302 Bilder aus Falks Scan). Maß sind 8.287 Punkte, die direkt aus Fotopaaren trianguliert wurden:

| Quelle | Fehler (Median) | zu weit weg (Median) | deckt ab |
|---|---:|---:|---:|
| geglättet | 4,8 cm | 2,8 cm | 99 % |
| roh, Vertrauen ab 128 | 3,5 cm | 1,8 cm | 39 % |
| Netz nur aus geglätteter Tiefe | 4,1 cm (jeder zehnte über 20 cm) | 3,1 cm | 98,6 % |
| **Netz, rohe Tiefe vierfach gewichtet** | **3,6 cm** (über 17 cm) | 2,6 cm | 98,6 % |

- **Falle:** Gegen den entwickelten Scan gemessen lag die Tiefe scheinbar 7 cm zu weit weg. Das Splat-Volumen selbst liegt aber 2 bis 3 cm zu nah. Für Tiefenfehler nie das Splat-Volumen als Maß nehmen.
- **18-cm-Prüfung bleibt.** Das Handy stuft 35 % der Flächen als „genug“ ein, mit perfekter Tiefe wären es 36 %, je rund 6 % sind in beide Richtungen falsch. Zwei Drittel der Flächen mit „wenig“ haben fünf oder mehr Fotos, aber alle von fast derselben Stelle.

**Pause:** keine Fotos, sonst bleibt der Sucher. Das Kamerabild ist voll hell, kräftig gelb liegt über allem ohne Foto (auch über noch nicht Gemessenem, sonst sähe es fertig aus), blasser gelb über Flächen mit zu wenigen Blickwinkeln. Fertiges bleibt frei. Der Grundriss links oben bleibt stehen. Fensterscheiben können gelb bleiben, dort misst ARCore keine Tiefe. Zurück setzt fort statt den Scan zu beenden. Wer mit gesenktem Handy zur Lücke geht, verliert den Scan nicht mehr durch die 1-m-Sprungprüfung. Zuerst zeigte die Pause ein 3D-Modell des Scans von oben. Falk fand die gelben Stellen darin schwer, deshalb entfernt (letzter Stand mit Modell: `fb9f2d6a6`).

**Limit 300:** Danach „Photos 300 · Full“, kein Aufleuchten mehr. Still getauscht wird weiter, damit dunkle Stellen noch fertig werden können. Der PC-Dienst nahm höchstens 220 Dateien an, jetzt 600.

### Was die Qualität des fertigen Scans bestimmt (30.12., derselbe Scan, 150 Fotos)

Zorin-PC, jedes achte Foto (19) zurückgehalten und danach verglichen, PSNR und SSIM bei 960 × 540:

| Lauf | Fotos im Training | Pixel | Schritte | Splats | PSNR | SSIM | Dauer |
|---|---:|---:|---:|---:|---:|---:|---:|
| halb so viele Fotos | 57 | 1280 | 4.500 | 250.000 | 21,88 | 0,774 | 31 s |
| **heute (Preset B)** | 131 | 1280 | 4.500 | 250.000 | 24,17 | 0,839 | 32 s |
| **nur länger rechnen** | 131 | 1920 | 15.000 | 250.000 | **25,78** | 0,862 | 147 s |
| dazu doppelt so viele Splats | 131 | 1920 | 15.000 | 500.000 | 25,72 | 0,865 | 172 s |
| vierfach, kleinere Pixel | 131 | 1280 | 15.000 | 1.000.000 | 25,78 | 0,871 | 169 s |
| vierfach, volle Pixel | 131 | 1920 | 15.000 | 1.000.000 | 25,76 | 0,867 | 212 s |
| Obergrenze gesucht | 131 | 1920 | 30.000 | 2.000.000 | 25,69 | 0,867 | 487 s |

- **Die Fotos entscheiden zuerst.** Gut doppelt so viele Fotos bringen 2,3 dB, die schlechtesten Ansichten sogar rund 4 dB.
- **Längeres Rechnen bringt noch 1,6 dB** bei gleicher Dateigröße (59 MB). Preset B war auf 40 Trainingsfotos abgestimmt, dort schadeten mehr Schritte. Danach ist Schluss: mehr Splats, Pixel oder Schritte ändern fast nichts mehr.
- Was dann noch fehlt, liegt an den Aufnahmen: Gut fotografierter Boden wird fast so scharf wie das Foto, eine Tür mit wenigen Fotos bleibt in jedem Lauf verschwommen. Vermutlich bremsen außerdem kahle Wände, weiche Fotos bei wenig Licht und wechselnder Weißabgleich, das ist nicht einzeln gemessen.
- Am Handy bleibt Preset B, dort würden aus 36 Minuten etwa 2 Stunden. Der PC bietet seit #434 drei Stufen, siehe unten.

### Mehr Fotos, dichtere Startpunkte, drei Stufen (30.12., zweiter Scan, 300 Fotos, #434)

Dieselbe Prüfung mit 38 zurückgehaltenen Fotos, alle Läufe 1920 px. „Dicht“ heißt: Startpunkte aus allen Tiefenbildern statt aus ARCore- und Ausrichtungspunkten.

| Lauf | Fotos im Training | Startpunkte | Schritte | Splats | PSNR | SSIM | Dauer |
|---|---:|---:|---:|---:|---:|---:|---:|
| halb so viele Fotos | 112 | 18.000 | 15.000 | 250.000 | 22,77 | 0,829 | 158 s |
| **Medium** | 262 | 18.000 | 15.000 | 250.000 | **25,66** | 0,881 | 150 s |
| Medium, dicht | 262 | 128.000 | 15.000 | 250.000 | 25,56 | 0,885 | 152 s |
| viele Splats, kurz | 262 | 18.000 | 15.000 | 994.000 | 26,25 | 0,895 | 344 s |
| **Maximum** (Grenze 1 Mio.) | 262 | 18.000 | 30.000 | 1.000.000 | **26,91** | 0,906 | 471 s |
| ohne Grenze | 262 | 18.000 | 30.000 | 1.191.000 | 27,04 | 0,906 | 503 s |
| ohne Grenze, dicht | 262 | 196.000 | 30.000 | 1.445.000 | 26,99 | 0,907 | 639 s |

- **Fotos entscheiden weiter zuerst:** Doppelt so viele bringen 2,9 dB, noch kein Zeichen von Sättigung. Mehr als 300 zu erlauben lohnt sich also vermutlich, gemessen ist es nicht.
- **Viele Splats lohnen sich erst mit vielen Fotos:** 1,3 dB mehr als Medium, beim Scan mit 150 Fotos war es nichts.
- **Dichtere Startpunkte bringen nichts.** Brush verdichtet selbst. Nicht weiterverfolgen; die Tiefenbilder nützen dem Mesh, nicht den Splats.
- **Grenze 1 Mio.:** kostet 0,1 dB, dafür öffnet das Handy den Scan. Am Pixel 9 Pro: 254 MB Java-Heap (`largeHeap` nötig, sonst sind 256 MB die Grenze), in Bewegung 31 ms je Bild, also rund 30 Bilder/s statt 60.
- Zeiten ohne Ausrichten (rund 20 s). Während „viele Splats, kurz“ lief nebenher ein Build, die Dauer ist deshalb zu hoch.

### Die Browser-Ansicht verdeckt den Unterschied (30.12.)

Falk sah in den vier Scans im Browser „Wolken“, bei „länger“ und „Maximum“ mehr als bei „heute“. Ein Teil davon entsteht erst in `viewer.html`. Gemessen mit dem Shader der Seite an 13 Fotostellen (Trainingsfotos, also nur für den Vergleich der Darstellung, PSNR bei 960 × 540):

| Darstellung | halb | heute | länger | Maximum |
|---|---:|---:|---:|---:|
| wie ausgeliefert | 22,5 | 22,9 | 19,2 | 23,2 |
| dazu nur Splats im Blickfeld | 23,2 | 23,3 | 23,6 | 23,4 |
| dazu Farben je Blickwinkel | 27,5 | 26,8 | 28,8 | 30,7 |

- **Schleier:** Brush zeichnet mit Linsenmodell keine Splats, deren Mitte außerhalb der Bilddiagonale (plus 5 %) liegt. Beim Training stören sie deshalb nie, die Seite zeichnet sie aber als große Schleier. Abhilfe ist eine Zeile im Vertex-Shader: `if(length(p.xy)>tan(1.05*length(atan(.5*screen/focal)))*p.z)return;`
- **Farben:** Die Seite nutzt nur die Grundfarbe (`f_dc`). Ohne die 45 `f_rest`-Werte landen alle Qualitäten bei rund 23 dB und sehen fast gleich aus. Machbar ohne Ruckeln: ein eigener Durchgang rechnet je Splat eine Farbe aus, nur wenn sich der Standort ändert (60 Bilder/s bei zusammen 1,3 Mio. Splats, RX 9070 XT).
- Echte Wolken bleiben, wo Fotos fehlen. Abseits der Fotostellen ist deshalb jede Qualität schwächer.
- Zum Urteilen läuft am PC übergangsweise eine Vergleichsseite mit Schieber (`~/scan-vergleich`, Dienst `scan-vergleich`, Port 7422, nur lokal). Sie rechnet „länger“ und „Maximum“ für den jeweils neuesten Scan selbst. Falk hat sich am 30.12. für drei Stufen entschieden (#434). Mit der Abnahme von #421 samt Dienst und Testscans `20261230-1701…` bis `1704…` entfernen.

### Wolken an Stellen ohne Fotos entfernen (#444, 30.12.)

Fester Nachbearbeitungsschritt in `rust/scan-develop` (`prune.rs`, nach Brush-Export). Jeder Splat mit `max(exp(scale)) > 20 cm` und `opacity > 0` (Deckkraft > 50 %) wird weggelassen, wenn sein Zentrum in keiner der ausgerichteten Kameras frei sichtbar ist (64×36-Tiefenkarte je Foto aus allen dichten Splats, Toleranz `1,1 × Tiefe + 15 cm`, Lochkamera ohne `k1/k2`, weil das Verzeichnungspolynom ab ~58°–67° umklappt).

Geprüft an zwei echten Scans (150 und 300 Fotos, jedes achte Foto zurückgehalten) in allen drei Stufen (640 × 360, nur Splats sowie Mesh aus den bereinigten Splats):

| Scan / Stufe | entfernt | Splats PSNR-Mittel (schlechtestes Foto) | Mesh PSNR-Mittel | abseits der Fotos (> 3 % geänderte Pixel, max.) |
|---|---:|---:|---:|---:|
| 150 / Light | 8 / 250k | −0,0001 (−0,0007) dB | −0,0001 dB | 0,4 % |
| 150 / Medium | 30 / 250k | −0,0018 (−0,0111) dB | +0,0006 dB | 0,8 % |
| **150 / Maximum** | **8.250 / 1M** | −0,0031 (−0,0223) dB | +0,0006 dB | **10,8 %** |
| 300 / Light | 0 / 250k | 0,0000 (0,0000) dB | 0,0000 dB | 0,0 % |
| 300 / Medium | 4 / 250k | +0,0009 (−0,0284) dB | −0,0071 dB | **14,7 %** |
| **300 / Maximum** | **500 / 1M** | −0,0009 (−0,0522) dB | +0,0003 dB | **23,4 %** |

- **Sichtprüfung abseits der Fotostellen (65 cm seitlich, ±26° gekippt, 110° FOV, nur Splats):** Große farbige Wolken und Schleier verschwinden sichtbar; weder auf zurückgehaltenen Fotos noch an Wänden oder Decken entstehen neue Löcher.
- **Grenzen:** Wolken, die von mindestens einem Foto frei gesehen werden, bleiben. Ein einzelner dichter Schwebesplat kann im 64×36-Raster eine Wand dahinter verdecken, falls sie in keinem anderen Foto frei liegt. Bereits entwickelte Scans bleiben unverändert, bis sie neu entwickelt werden.

### Die Web-Ansicht läuft am Pixel in einer WebView (31.12., #463)

Dieselbe Seite wie am PC (`viewer.html`), Dateien lokal über `shouldInterceptRequest`, WebView 159. Verglichen mit `SplatRenderer`, beide im Vollbild, 8 s dieselbe Drehung (0,5 rad/s) mit kleiner Seitwärtsbewegung.

| Pixel 9 Pro, Raum mit 300 Fotos | Light (250.000 Splats) | Maximum (1 Mio. Splats) |
|---|---:|---:|
| **Web-Ansicht**, Mesh und Splats, 793 × 1600 | 119 Bilder/s | 32 Bilder/s |
| Web-Ansicht, Mesh und Splats, 545 × 1100 | 120 | 44 |
| Web-Ansicht, nur Splats, 793 × 1600 / 545 × 1100 | 112 / 119 | 25 / 36 |
| Web-Ansicht, nur Mesh | 120 | 120 |
| **Eigener Betrachter**, nur Splats, beim Bewegen 0,55-fache Auflösung | 120 | 39 |
| Laden: Web mit Mesh / eigener ohne Mesh | 2,5 s / 3,6 s | 3,1 s / 11,4 s |
| Dateien: Web (Splats + Mesh) / eigener (PLY) | 14 MB / 59 MB | 44 MB / 236 MB |
| Speicher (PSS, Spitze): Web / eigener | 692 / 287 MB | 975 / 647 MB |

- **Entscheidung: ein Betrachter für beide.** Bei vergleichbarer Pixelzahl ist die Web-Ansicht so schnell wie der eigene Betrachter und bringt Mesh und Ebenen schon mit. Für Maximum beim Bewegen auf rund 1100 Pixel Kantenlänge gehen und im Stand scharf nachzeichnen, wie es der eigene heute macht.
- **Mesh kostet nichts, es spart:** Es verdeckt Splats dahinter, mit Mesh ist die Ansicht schneller als ohne.
- **Preis ist der Speicher**, 330 bis 400 MB mehr. Am Pixel mit 16 GB unkritisch, auf schwächeren Geräten offen.
- Die Web-Ansicht zeigt einen größeren Blickwinkel als die eigene und zeichnet dafür eher mehr. Der Vergleich ist also nicht zu ihren Gunsten.
- **Nicht gemessen:** Bedienung mit dem Finger, langes Drehen bis das Handy warm wird (Akku 32 bis 36 °C, keine Drosselung), andere Geräte.
- Messaufbau: Branch `spike/463-webview`, `ViewerSpeedTest`. Er braucht eine `viewer.html` mit eingebauter Kamerafahrt und ist deshalb nicht im `master`.
