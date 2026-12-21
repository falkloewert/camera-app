# Kamera-App – Produkt-Spec & Roadmap

> **Single Source of Truth für Produktziele, Features und Roadmap.**
> Architektur & Module: [`docs/ARCHITECTURE.md`](ARCHITECTURE.md) · UI & Maße: [`docs/DESIGN-SYSTEM.md`](DESIGN-SYSTEM.md) · Audit & Beschluss: [`docs/ARCHITECTURE-AUDIT.md`](ARCHITECTURE-AUDIT.md) · Prüf-Grenzen: [`docs/testing-boundaries.md`](testing-boundaries.md) · Historie ab 2026-11-21: [`docs/changelog.md`](changelog.md).
> Historische Open-Camera-Protokolle (Schritte A–N, alte Kickoffs): [`docs/archive/`](archive/).

---

## 1. Produktvision & Leitplanken

- **Was:** Eigene, moderne Android-Kamera-App im klaren Material-3-Kamera-Look (dunkel, neutral Schwarz-Weiß) mit Wunsch-Features, die keine bestehende Kamera-App zusammen bietet: **Vollauflösungs-Panorama + 360°-Photo-Sphere (Immich-tauglich)**, **Filmchen-Clip-Tagebuch**, **Dual-Kamera mit Selfie-Blase** sowie **Zeitraffer/Zeitlupe** und **Pro-Steuerung**.
- **Architektur-Beschluss (2026-11-21, Option C → B):** Übergang vom bisherigen Java-/Open-Camera-Fork (`:app`, GPLv3) zu einem sauberen modularen Neubau als **Hybrid-Stack**:
  - **UI, Kamera-Engine, Dual-Cam & Filmchen:** **Kotlin + Jetpack Compose + CameraX 1.7 (`Camera2Interop`, Extensions, Ultra HDR, `ConcurrentCamera`, `HighSpeedVideoSessionConfig`) + AndroidX Media3**.
  - **Vollauflösungs-Panorama & 360°-Stitching:** Eigener **Rust-Stitching-Kern** unter `rust/panorama-stitcher/` (Android NDK, Disk-Streaming statt Java-Heap-OOM, offline per `cargo test` prüfbar).
- **Strategisches Ziel – Public-Ready ab Neubau:**
  - **100 % eigener Code & eigene Assets** (keine GPLv3-Altlast, keine fremden Pixel-/Open-Camera-Ressourcen; nur sauber lizenzierte Bibliotheken und Material Symbols / Roboto Flex).
  - **`minSdk = 31` (Android 12+)** und konsequente **Laufzeit-Capability-Discovery** über CameraX/Camera2 statt Pixel-Hardcoding.
  - **Saubere Release-Basis:** R8/ProGuard-tauglich, 0 Lint-Errors (`abortOnError true`), keine privaten Pfade/Daten im Code.
- **Primäres Testgerät:** Google Pixel 9 Pro (Android 17 / API 37).
- **Branding (Issue #16, entschieden 2026-11-21):**
  - **App-Name:** Bleibt während der privaten Bauphase vorläufig **„Falks Kamera“**; für ein späteres Public Release wird ein neutraler, eigenständiger Markenname gewählt.
  - **Icon-Stil (geändert 2026-11-30):** Neutrale Blende weiß auf Schwarz, App-Farben M3 Schwarz-Weiß als schlichte Basis für ein späteres Branding (Details in [`docs/DESIGN-SYSTEM.md`](DESIGN-SYSTEM.md) §2.2 und §4).
  - **Package-IDs:** Produktiv `de.falkloewert.cameraapp` · Hardware-Spike parallel `de.falkloewert.cameraapp.spike`.
- **Arbeitsmodell:** Autonome Mini-Software-Factory (GitHub Issue → Branch/Worktree → `./scripts/check.sh` → PR → CI/Emulator-Beweis → kurze Pixel-Abnahme bei Hardware-Änderungen). Maßgeblich: [`AGENTS.md`](../AGENTS.md).

---

## 2. Feature-Übersicht & Status

| # | Feature / Baustein | Status | Ziel-Modul (v2) | Referenz |
|---|---|---|---|---|
| 0 | **Hardware-Machbarkeits-Spike** (Extensions, Ultra HDR, Dual-Cam, Pro/240 fps, Immich 360°) | **Abgeschlossen (2026-11-23)**: am Pixel 9 Pro bestätigt, Ergebnisse in Issue #20 | `:spike` | Issue #20 |
| R | **Rust-Stitching-Kern** (Voll-Pano, Vertikal-Fix, 360°-Sphäre, GPano-XMP, EXIF & Abbruch) | **Gebaut & gemergt (PR #25, Issue #27)**, NDK-Anbindung in M3 | `rust/panorama-stitcher/` | Issue #23, #27 |
| B | **Branding, Adaptive Icon & sauberes v2-Fundament** | **Erledigt** (neutrale Basis, PR #61) | `:app`, `:core-*` | Issue #16 |
| 1 | **360°-Photo-Sphere + interaktiver Viewer + Immich** | **Offen** | `:feature-panorama360` | §4.1 |
| 2 | **Filmchen-Modus** (Clip-Tagebuch, Papierkorb, Mini-Editor, Media3/CapCut) | **Gebaut**: Aufnahme-Ziel, Speicherung, Liste mit Papierkorb (#88); Editor #89, Export #90, Fotos #96 (2026-12-08), Sicherung in `Documents/` (#111); Feinschliff in Einzel-Issues | `:feature-filmchen`, `:core-media` | §4.2 |
| 3 | **Dual-Kamera** (Selfie-Blase, Zoom auf dem großen Bild) | **Erledigt (2026-12-01, `:app-v2`)**: Schalter „Dual“ in der Leiste (seit #125, vorher Modus) für Foto und Video, Blase in jede Ecke ziehbar | `:app-v2`, `:core-camera` | §4.3, Issue #58 |
| 4 | **Panorama (Weitwinkel, waagerecht/senkrecht, Selfie)** | **v1 teilweise** – **PM-17 (volle Auflösung)** & **PM-18 (vertikal)** offen → Neubau auf Rust-Kern | `:feature-panorama360` | §4.4 |
| 5 | **Kamera während Videoaufnahme umdrehen** | **Erledigt (`:app-v2`, PR #47)**: CameraX-Persistent-Recording, ein Clip mit beiden Kameras | `:app-v2` | PR #47 |
| 6 | **Material-3-UI (Kamera-Chrome, Zoom-Rad, Blätter, Pro-Panel, Overlays)** | **Designsprache Material 3 (m3.material.io, Entscheidung 2026-11-23)**; v1-Werte nur Orientierung für Kamera-Spezifisches | `:core-ui`, `:feature-camera` | `DESIGN-SYSTEM.md` |
| 7 | **Zeitraffer & Zeitlupe (120/240 fps)** | **Erledigt (`:app-v2`)**: Zeitlupe 4×/8× (`HighSpeedVideoSessionConfig`), Zeitraffer 5×–120× (Issue #53) | `:app-v2` | §4.5 |
| 8 | **Doppeltippen auf Sucher wechselt Kamera (Selfie ↔ hinten)** | **Erledigt (2026-11-23, `:app-v2`)** | `:app-v2` | Issue #11, PR #43 |
| 9 | **Serienbilder als Galerie-/Immich-Stapel** | **Offen** (Format-Recherche nötig) | `:feature-camera`, `:core-media` | §4.6 |
| 10 | **Fokus-Tippen: Helligkeit + Warm/Kalt, Regler am Sucher-Rand** (PM-19, Lage seit #112) | **Erledigt (2026-11-30, `:app-v2`)** | `:app-v2`, `:core-camera` | Issue #55, PR #56 |
| 11 | **3D-Scan für Räume und Objekte** | **Technischer Versuch** zur Bildzuordnung (#248), Rekonstruktion offen | `:spike` | §4.8, Issue #200 |

---

## 3. Roadmap (Reihenfolge ab 2026-11-21)

1. **Schritt 1 – Hardware-Spike auswerten (Issue #20, erledigt 2026-11-23):** Fotos, Dual-Kamera, Pro-Regler, 240-fps-Zeitlupe (ab CameraX 1.7.0-alpha03) und Immich-360° (Web ja, Mobil-App noch ohne Viewer) bestätigt. Ursprünglich: 5-Min.-Test der Spike-APK (`de.falkloewert.cameraapp.spike`) am Pixel 9 Pro → Fotoqualität (Extensions + Ultra HDR), Concurrent-Camera-Limits & unabhängiger Zoom, Pro/240 fps und 1 Immich-360°-Testupload mit Fakten abschließen.
2. **Schritt 2 – Aufräumen & Offline-Vorarbeit (parallel):**
   - **2a (Issue #22):** `docs/` auf Single Source of Truth verschlanken & `_docs/` entfernen.
   - **2b (Issue #23 & #27, PR #25 gemergt – erledigt):** Offline **Rust-Stitching-Kern** (`rust/panorama-stitcher/`) mit Disk-Streaming, Vollauflösung, Vertikal-Projektion, 360°-Sphäre, GPano-XMP, EXIF-Orientierung, Abbruch-Token und `cargo test`-CI aufgebaut.
3. **Schritt 3 – v2-Fundament aufsetzen:** Aktuellen Open-Camera-Stand als Git-Tag `v1-opencamera-archive` einfrieren; neues Multi-Modul-Fundament (`:core-camera`, `:core-media`, `:core-ui`, `:app`) in Kotlin/Compose/CameraX 1.7 mit `minSdk = 31`, eigenem Branding/Logo (Issue #16) und 0 Lint-Errors (`abortOnError true`) etablieren.
4. **Meilenstein 1 – Alltags-Kamera-Parität (`:feature-camera`):** Foto, Video, Zeitlupe/Zeitraffer, Material-3-Kamera-UI aus [`docs/DESIGN-SYSTEM.md`](DESIGN-SYSTEM.md), Doppeltippen (Feature 8 / Issue #11) und Fokus-Regler Helligkeit/Warm-Kalt (Feature 10 / PM-19) → kurze Abnahme am Pixel 9 Pro.
   - **Einstellungen in Meilenstein 1 (Falk, 2026-12-01):** Foto: Timer, Seitenverhältnis, Blitz. Video: Auflösung, Taschenlampe. Später im Pro-Bereich: Videostabilisierung, Foto-Auflösung, RAW, manuelle Objektivwahl, fps, Pro-Regler. Neue Einstellungen zuerst in die Bedien-Landkarte (AGENTS.md). Umgesetzt 2026-12-01 (Einstellungs-Blatt, `SETTINGS`); Nacht und Blitz sind seit 2026-12-01 eine Zeile „Mehr Licht“ (`Nichts · Auto-Nacht · Blitz an`, Falk): Auto-Nacht misst das Umgebungslicht (hinten mit dem Rück-Lichtsensor, wo das Gerät einen meldet, sonst vorn; dunkel unter 3 lx, hell über 15 lx, #142) und nimmt im Modus Foto selbst die Nacht-Aufnahme. Daneben gibt es seit #142 den Modus „Nacht“ in der Foto-Welt (`ScreenMode.NIGHT`): immer Nacht, ohne Licht, Dual und Warm/Kalt, mit Nacht-Pille und dreiteiligem Ring im Auslöser (siehe `docs/datenmodell.md`). Seit #125 (Falk 2026-12-11) sitzen Licht, Nacht, Timer und Taschenlampe in der Leiste oben rechts (zwei Knöpfe Licht und Nacht, weiter ein Feld), dazu Dual und Raster; im Blatt bleiben Seitenverhältnis, Video-Auflösung und die Blase. Seit #123 leuchtet vorne der Bildschirm als Ringlicht (Dauerlicht) bei Selfie-Foto, Selfie-Video und Dual; kein Bildschirm-Blitz (Falk 2026-12-11, siehe `docs/datenmodell.md`). Nacht bei Dual ist technisch nicht möglich (Schnappschuss der Vorschau) und wird nicht angeboten.
5. **Meilenstein 2 – Parallele Feature-Module (getrennte Worktrees):**
   - **Strang A (`:feature-filmchen`):** Projekt-Liste, Persistenz, 30-Tage-Papierkorb, Clip-Aufnahme, Mini-Editor, Media3-Export & CapCut-Ordner-Export.
   - **Strang B (`:feature-dualcam`):** Selfie-Bubble auf Basis der gemessenen Spike-Parameter.
6. **Meilenstein 3 – Vollauflösungs-Panorama & 360° (`:feature-panorama360`):** Android-NDK-Anbindung des Rust-Stitching-Kerns für PM-17 (volle Auflösung), PM-18 (vertikal unverzerrt), Endnaht-Ausgleich (PM-16) und Feature 1 (360°-Photo-Sphere + In-App-Viewer + Immich).

---

## 4. Spezifikation der Features & offenen Anforderungen

### 4.1 Feature 1 – 360°-Photo-Sphere & Immich-Kompatibilität
- **Ziel:** Echtes mehrreihiges 360°-Kugelpanorama wie früher bei Pixel Photo Sphere, inkl. interaktivem In-App-Viewer (Wischen/Drehen).
- **Pflicht-Anforderung Immich:** Gespeicherte JPEGs müssen von Immich zuverlässig als interaktive 360°-Kugel gerendert werden → standardkonformes **Equirectangular-JPEG** mit vollständigem **GPano-XMP** (`GPano:ProjectionType="equirectangular"`, `GPano:UsePanoramaViewer="True"`, exakte `FullPano*`/`CroppedArea*`-Tags).
- **Auflösung:** Volle Auflösung ohne OOM (gleiche harte Vorgabe wie PM-17) über den Disk-gestützten Rust-Stitching-Kern (`rust/panorama-stitcher/`).
- **Offen für Implementierung:** Kugelführungs-Overlay (Rotation-Vector-Zielpunkte in Compose), Wahl des In-App-360°-Viewers.

### 4.2 Feature 2 – Filmchen-Modus (Clip-Tagebuch)
- **Ziel:** Über einen Tag oder längeren Zeitraum kurze Videoclips und Fotos zu einem Filmchen sammeln und am Ende simpel schneiden. Vorbild: Multi-Snap und Regisseur-Modus von Snapchat, aber mit Filmchen, die über Tage offen bleiben (gibt es dort nicht).
- **Begriff:** Ein **Filmchen** ist das Projekt: Clips, Reihenfolge, Schnitte. Details: [`datenmodell.md`](datenmodell.md).
- **Entschieden mit Falk (2026-12-07), gegengeprüft:**
  - **Aufnahme-Ziel statt Modus:** runder Knopf in der Leiste oben rechts in allen Modi (`FILMCHEN`, §6.5a; bis #95 ein Chip in der Kopfzeile, bis #125 rechts neben dem Foto/Video-Umschalter). An: gefüllt mit Clip-Zahl, Name im Blatt und während der Aufnahme. Antippen: Karte mit Schalter an/aus (#127), daneben das Ziel (fest oben); darunter „Aufnahmen speichern in“ mit „Neues Filmchen“ zuerst und den offenen Filmchen (aus: ausgegraut, Tipp schaltet mit diesem Ziel ein; höchstens 2,5 Zeilen hoch, dann scrollbar), je Stift (Umbenennen) und Pfeil direkt in den Editor (Zurück führt zur Filmchen-Liste), auch wenn aus. „Alle Filmchen“ als letzte Zeile der Liste, bis die Galerie dorthin führt (#117). Einschalten wählt ein neues Filmchen. Seit #95 gehen auch Zeitlupe und Zeitraffer ins Filmchen (schon verlangsamt bzw. gerafft gespeicherte 30-fps-Videos), seit #96 auch Fotos aus Foto und Dual-Foto. Nach dem Auslösen fliegt das Vorschaubild der Aufnahme kurz in den Filmchen-Knopf (Zähler zählt hoch) oder, ohne Filmchen, ins Galerie-Vorschaubild.
  - **Neues Filmchen** entsteht mit dem ersten Clip, Name = Datum („7. Dez.“, am selben Tag „(2)“), umbenennbar. Das Ziel übersteht den App-Neustart; während der Aufnahme zeigt die Uhr das Film-Symbol.
  - **Speicherort:** Clips als normale Videos in `Movies/<Album>/Filmchen/<Ordner>/`, Fotos in `Pictures/<Album>/Filmchen/<Ordner>/` (Android lässt Bilder nicht in `Movies`; nicht im normalen Album, Falks Entscheidung 2026-12-08; Immich sichert, CapCut sieht sie, einzeln anschaubar); das Filmchen (Reihenfolge, Schnitte) als JSON-Manifest im App-Speicher. Beim Start gleicht die App Manifeste und Ordner ab (Clips eines Absturzes gehen nicht verloren). Neuinstallation: Die App schreibt laufend eine Filmchen-Sicherung nach `Documents/<Album>/Filmchen-Sicherung.json` (#111) und bietet sie nach einer Neuinstallation über die Karte „Filmchen von früher gefunden“ an; ohne Sicherung bleiben die Clips, nur die Manifeste fehlen.
  - **Aufnahme:** Tippen startet, Tippen stoppt, mit Ton, Zoom, Pause und Kamerawechsel wie im Video-Modus. Ton in Stereo (#95, gilt für alle Videos, kein Schalter).
  - **Mini-Editor (#89, Entwurf „A+“ vom 2026-12-08):** Tipp auf ein Filmchen in der Liste öffnet den Editor; „Weiterfilmen“ sitzt im ⋮-Menü der Liste und im Editor unter „Hinzufügen › Kamera“ (#116). Oben die Vorschau des ganzen Films an der Abspiel-Linie, darunter eine Zeitleiste (Stücke so breit wie lang, Linie fest in der Mitte, Wischen spult, zwei Finger zoomen, Einrasten an Schnitten, Länge unten links in jedem Stück, Sekunden-Marken darunter, „+“ am Ende öffnet „Hinzufügen“). Steuerzeile darüber wie bei Snapchat (#128): genaue Zeit (Hundertstel) und Gesamt links, ‹ Play › in der Mitte (‹ › genau ein Bild in der Bildrate des Clips), Rückgängig/Wiederholen rechts; kein globaler Ton-Knopf. Nicht-destruktiv (Originale bleiben): „Teilen“ schneidet an der Linie, gewähltes Stück trimmen per Griffe, Langdruck sortiert (gleich große Kacheln), „Ton aus“ pro Stück, „+ Video“ holt Galerie-Videos dazu (nur verknüpft, nie in den Papierkorb). Format des Films: automatisch nach dem ersten Stück oder fest 9:16, 16:9, 1:1; pro Stück zuschneiden (immer Bildmitte) oder „Ganz zeigen (Balken)“. „Entfernen“ legt das Stück in die Ablage „Entfernt (n)“, jederzeit zurückholbar. Rückgängig/Wiederholen als Pfeile für alle Schritte, solange der Editor offen ist (ersetzt „Rückgängig bis zur nächsten Löschung“). Jeder Schritt wird sofort gespeichert. Fehlende Originale: Platzhalter „Clip fehlt“, beim Abspielen übersprungen. **Fotos (#96):** stehen 3 s, „Standzeit“ mit ‹ › in 0,1-s-Schritten (gedrückt halten läuft weiter) oder an einem der beiden Griffe, 0,5 bis 10 s, genauer Wert sichtbar; „Leichter Zoom“ pro Foto (zoomt langsam heran, Vorschau wie Export); Teilen und Ton gehen am Foto nicht; „+ Galerie“ holt Fotos und Videos. Keine FPS-Wahl. In die normale Galerie kommt nur eine Kopie: „In Galerie speichern“ für das ganze Filmchen (⋮ in der Liste) oder ein Stück (⋮ im Editor), Original-Dateien ohne Schnitte ins Album `Falks Kamera/` (#116, ersetzt das Verschieben aus #98).
  - **Export (#90, Demo `~/vorschau/filmchen-export/`):** „Exportieren“ oben rechts im Editor und im ⋮-Menü der Liste öffnet ein Blatt mit zwei Wegen. „Film“: ein MP4 über Media3 Transformer (H.264, HDR wird zu SDR, Ton immer Stereo, Mono-Stücke auf beiden Seiten) in 1080p oder „Beste“ (#95: höchste Auflösung der Stücke bis 4K, nur angeboten, wenn ein Stück über 1080p liegt und der Encoder das Format kann; letzte Wahl gemerkt; niedriger aufgelöste Stücke werden hochgerechnet, das Blatt sagt es) nach Format, Zuschnitt/Balken, Bereich, Reihenfolge und „Ton aus“ (exakt stumm), fehlende Clips übersprungen und vorher genannt; Datei `<Name>.mp4` (ohne eigenen Namen `Filmchen <Ordner>.mp4`) im Album neben den Videos, Datum = Export. „Für Schnitt-Apps“: die Stücke als `01.mp4 …` in `Schnitt-Apps/<Name>/`, nur Bereich und Ton, Bild wie aufgenommen (ein Foto als stummes MP4 seiner Standzeit, kurze Seite 1080, mit Zoom), weil keine Handy-Schnitt-App Timeline-Dateien liest. Fortschritt im Blatt mit „Stück k von n“ und Abbrechen; die App darf verlassen werden (Benachrichtigung). Danach Teilen/Ansehen. Ein neuer Export derselben Art ersetzt den alten (alte Dateien in den Papierkorb, 30 Tage); beim Film lässt sich das im Blatt abwählen, dann bleibt der alte liegen und der neue heißt „… (1).mp4“ (#169). Die Liste heißt „Offen / Fertig / Papierkorb“: „Fertig“ = exportiert und seitdem unverändert („✓ Exportiert 8. Dez.“); jede Änderung schiebt es zurück nach „Offen“ („Exportiert 8. Dez., seitdem geändert“), Rückgängig wieder nach „Fertig“. Bleibt bearbeitbar und neu exportierbar (die alte Regel „Rohdaten nach Export in den Papierkorb“ entfällt). Später: PC-Timeline-Export (FCPXML, OpenTimelineIO).
  - **Papierkorb:** Filmchen löschen fragt nach, die Clips gehen in den Android-Papierkorb, das Filmchen steht 30 Tage im Bereich „Papierkorb“ der Liste und lässt sich samt Schnitt wiederherstellen.
- **Stand:** Teil 1 (Ziel, Speicherung, Liste, Papierkorb) #88; Editor #89 (2026-12-08); Export #90 (2026-12-08).

### 4.3 Feature 3 – Dual-Kamera (Selfie-Blase)
- **Stand (2026-12-01, Issue #58):** Dual ist seit #125 ein Schalter in der Leiste (kein eigener Modus, siehe Feature-Tabelle und `ControlMap`), nur wenn das Gerät Rück- und Frontkamera gleichzeitig meldet. Gewählte Kamera groß, die andere als Kapsel mit weißem Rand (Seitenverhältnis wie das Bild, damit nichts gestaucht wird).
- **Falks Entscheidungen (2026-11-30/12-01):** Foto und Video; eine Datei mit eingebauter Blase; Blase in alle vier Ecken ziehbar (folgt dem Finger, federt in die nächste Ecke, auch während der Aufnahme); Doppeltippen tauscht großes Bild und Blase, auch während der Aufnahme (Falk 2026-12-01; das große Bild zoomt dann nur per Ausschnitt, 1× bis 3×); die unteren Ecken liegen ganz unten hinter den Bedienknöpfen, die beim Ziehen der Blase durchsichtig werden (Falk 2026-12-01); Pinch mit zwei Fingern auf der Blase stellt ihre Größe in drei Stufen um, live auch beim Filmen (Issue #70); Tippen auf die Blase wählt sie aus: ein Griff an der Ecke zur Bildmitte stuft die Größe, Pfeile schalten 5 feste Looks durch (Kapsel, abgerundet, eckig, mit oder ohne weißen Rand), Auswahl endet nach 3 s oder beim Tippen auf den Sucher, der dann nicht fokussiert (Falk 2026-12-07; Kreis und Stern brauchen einen eigenen Compositor); der Look (an der Blase gewählt) sowie Auswahl der Looks und Randfarbe (im Einstellungs-Blatt) werden gespeichert (`SettingsStore`); **Zoom wirkt nur auf das große Bild**, die Blase bleibt weit (ersetzt den früheren Wunsch „unabhängiger Zoom je Kamera“).
- **Technik:** CameraX 1.7 `ConcurrentCamera` mit `CompositionSettings` (eine Vorschau + ein Video, von CameraX zusammengesetzt). Dual-Foto ist ein Schnappschuss der Vorschau (Bildschirmauflösung), weil CameraX keine Fotoaufnahme zusammensetzt. Video höchstens FHD.
- **Grenzen:** Blase zeigt den Standard-Zoom der Kamera (hinten 1×, nicht 0,5×). Quer gehalten setzt CameraX die Blase in die Ecke des quer gedrehten Videos, nicht genau an die Sucher-Stelle. Kein Nacht, Blitz, Warm/Kalt in Dual. Unten in der Ecke sieht man in der App nur den oberen Teil der Blase. Ein Wechsel wartet, bis die Vorschau Bilder zeigt (CameraX 1.7.0 stürzt sonst beim schnellen Foto/Dual-Wechsel ab, Issue #73).

### 4.4 Feature 4 & Panorama-Mängel (PM-17 & PM-18)
- **Bestehende Produktregeln (aus v1 übernommen):**
  - Direkte Linsenwahl im Panorama (`0,5×` Weitwinkel / `1×` Hauptlinse, faktor-berechnet aus dem realen Sichtwinkel); kein stufenloser Zoom während des Schwenks.
  - **Automatische Schwenk-Achse aus Geräte-Orientierung** (kein manueller Umschalter): hochkant → waagerechtes Panorama (bis 360°), quer → senkrechtes Panorama (bis 180°).
  - **Selfie-Panorama** unterstützt.
  - Aufnahme-Seitenverhältnis fest 4:3 (maximales Sichtfeld in Schwenkrichtung); Format-Zeile im Blatt im Panorama ausgeblendet.
- **PM-Punkt 17 – Volle Auflösung (harte Anforderung, Falk 2026-10-11):** Keine Verkleinerung der Einzelbilder mehr (`max_panorama_width_c = 2080` aus Open Camera ist damit endgültig verworfen). Ohne volle Auflösung fällt Panorama weg. Lösung: Disk-gestützter Rust-Stitching-Kern (Issue #23) mit Proxy-Alignment und Kachel-/Streaming-Warping in voller Auflösung.
- **PM-Punkt 18 – Vertikales Panorama (Fehler in v1):** Muss garantiert hochkant und unverzerrt in Galerie & Immich erscheinen (korrekte Achsen-Projektion, EXIF-Orientierung und GPano-Pitch-Tags im Rust-Kern).
- **PM-Punkt 16 – Endnaht-Drift:** Restdrift der 360°-Endnaht über die letzten Bilder sauber ausgleichen (direkt im Rust-Stitcher gelöst).

### 4.5 Feature 7 – Zeitraffer & Zeitlupe (v1-Verhalten als v2-Vorgabe)
- Video-Untermodi im Karussell: `Video · Zeitlupe · Zeitraffer` (nur anbieten, wenn Hardware High-Speed bzw. Modus unterstützt).
- Stärken fest beim Start gewählt (kein „Autom.“): **Zeitraffer** `5× · 10× · 30× · 120×` (Vorgabe `5×`), **Zeitlupe** geräteabhängig aus High-Speed-HAL (Pixel 9 Pro: `1/8× · 1/4×`, Vorgabe die stärkste Stufe `1/8×`, weil nur 240 fps am Pixel sicher mit Vorschau bindet).
- Effekt steckt direkt als Aufnahmerate/Playback-Rate im gespeicherten Standard-MP4 (spielt in Galerie & Immich korrekt ab); Ton automatisch aus; gespeicherte Standard-Videoauflösung bleibt unberührt.
- Zeitraffer in v2 (Issue #53): CameraX 1.7 bietet keinen. Ein `OverlayEffect` lässt nur jedes n-te Kamerabild zum Encoder (5× = 6 Bilder/s, 120× = alle 4 s), danach schreibt `TimeLapseClip` die Zeitstempel ohne Neukodierung auf 30 fps um. Timer zeigt Aufnahmezeit und Cliplänge (`02:30 → 00:30`), Dateipräfix `FK_TLP_`.
- Bewusst nicht (Falk, 2026-11-30): kein Ton im Zeitraffer (beschleunigt unbrauchbar) und keine Automatik, die das Tempo nach der Aufnahmedauer wählt. Feste Stufen genügen.

### 4.6 Features 8, 9, 10 (Alltags-Wünsche für v2)
- **Feature 8 (Issue #11) – Doppeltippen wechselt Kamera:** Doppeltippen auf den Sucher wechselt direkt zwischen Front- und Rückkamera (ersetzt das alte Open-Camera-Fotoauslösen auf Doppeltipp).
- **Feature 9 – Serienbilder als Stapel:** Serienbilder sollen in Android-Galerie & Immich als zusammengehöriger Stapel erscheinen (z. B. über Google-Burst-Dateinamen/XMP-Konvention — vor Umsetzung kurz gegen Immich/Galerie verifizieren).
- **Feature 10 (PM-19) – Fokus-Tippen mit Helligkeit & Warm/Kalt:** Nach Tippen auf eine Sucher-Stelle erscheinen links übereinander am Sucher-Rand (damit rechts die aufklappbare Leiste frei bleibt; im Dual-Modus weicht Helligkeit einer Blase links in die freie Hälfte aus) zwei vertikale Regler für **Helligkeit (Belichtungskompensation)** und **Warm/Kalt (Weißabgleich)** samt Reset-Pfeil (`↺`). Geltungsdauer (Falks Wunsch 2026-12-11, #112, löst die Entscheidung vom 2026-11-30 ab): die Werte bleiben über Tippen, Modus-, Kamerawechsel und App-Neustart, global für alle Kameras und Modi; ein Abzeichen oben links zeigt, solange etwas verstellt wirkt, Tippen darauf setzt beide auf neutral; nahe 0 rastet der Regler mit Haptik auf 0 ein; Helligkeit wird in EV gespeichert, höchstens ±2 EV. Foto und Video gleich. Zeitlupe, Dual und Nacht-Foto nur Helligkeit (die Session nimmt keinen manuellen Weißabgleich; im Dual-Modus wirkt Helligkeit auf das große Bild). Jeder Regler nur, wenn die Kamera ihn meldet. Das Pro-Panel gibt es in v2 noch nicht.

### 4.7 Abgeblasene & gemerkte Punkte (für v2 im Hinterkopf)

| Punkt | Thema | Stand / Behandlung in v2 |
|---|---|---|
| **PM-6** | Kontrast von Ring/Squircles & inaktivem Karussell auf Schwarz/hellem Sucher | Im Compose-`:core-ui` sauber mit Scrim/Kontrast prüfen und feinjustieren. |
| **PM-8** | ~1 s Tele-Verzögerung beim „5“-Knopf | Im `:core-camera`-Neubau über CameraX/Camera2-Linsenwechsel bewerten (Automatik vs. direkter physischer Pin). |
| **PM-11** | Selbstauslöser-Countdown dreht mit, Videozeit fest | In `:core-ui` einheitlich festlegen (beides nicht drehend oder klar konsistent). |
| **PM-13** | Serienbild-Anzahl ohne UI (war nur im alten 3-Punkte-Popup) | Beim Bau von Feature 9 (Serienbild-Stapel) als Option / Halten-zum-Serienbild sauber mitlösen. |
| **PM-20** | Recherche: Referenz-Apps analysieren | Optionales reines Recherche-Thema; im Public-Ready-Neubau dürfen **niemals** fremder Code oder Ressourcen kopiert werden. |
| **UI-Kanten (Audit)** | Abgeschnittenes „g“ in Sheet-Titel (`TITLE_BOX`), Pro-Blase überlappt `0°`-Wasserwaage | Entfallen automatisch beim sauberen Compose-Neubau in `:core-ui` (Regeln in `DESIGN-SYSTEM.md`). |

### 4.8 Feature 11 – 3D-Scan für Räume und Objekte (#200)

**Produktziel vom 21.12.2026.** Vor der Aufnahme wählt man das Motiv. Daraus ergibt sich das erste Ergebnis, ohne eine Technik oder ein Dateiformat auswählen zu müssen.

- **Raum** – Eine möglichst fotorealistische Ansicht zum freien Erkunden hat Vorrang. Beim Gehen Wände und Ecken aus überlappenden Blickwinkeln erfassen. Im Ergebnis muss sich der Blickpunkt im Raum verschieben lassen.
- **Objekt** – Ein bearbeitbares 3D-Modell hat Vorrang. Einen ruhenden Gegenstand aus mehreren Höhen umrunden. Die Geometrie soll sich getrennt vom Hintergrund in einem 3D-Editor öffnen und verändern lassen. Maßhaltigkeit und Druckbarkeit sind gesondert zu prüfen.

**Bedienvorschlag.** Ein Eintrag „3D-Scan“ in der Foto-Welt. „Objekt · Raum“ ersetzt vor dem Start die Zoom-Stufen. Während der Aufnahme bleiben Motiv und Linse fest. Der Auslöser startet und beendet beide Abläufe. Bei verlorener Position zeigt die App einen Hinweis und zählt keinen Fortschritt.

**Raumaufnahme · Variante C (21.12.2026).** Neue Punkte und Flächen leuchten kurz auf, danach bleiben sie dezent im Raum sichtbar. Ein kleines Bild schwebt kurz nahe seiner Aufnahmeposition und löst sich auf. Beim Beenden fährt die Ansicht vom letzten Kamerablick in eine schräge Außenansicht. Die Darstellung lässt sich ändern, ohne die Messung zu ändern.

**Stand #248.** Der Hardware-Spike prüft die zeitliche Zuordnung von Bild und Position für beide Wege. Im Raumtest zeigt er bei verfügbarer Rohtiefe eine vorläufige Skizze. Flächen brauchen Messungen von verschiedenen Positionen. Die Skizze zeigt beobachtete Geometrie, keine garantierte Fotoabdeckung. Der Test speichert keine Fotos und erstellt noch kein fotorealistisches Modell. Vor dem Einbau in die Kamera folgen die Messung am Gerät, je ein Rekonstruktionsversuch pro Ziel und die Einträge in der Bedien-Landkarte.
