# Alt-App-Auswertung & Übernahmeliste

> **Stand:** 2026-12-18 · **Quelle:** `:app` (Open-Camera-Fork, `de.falkloewert.cameraapp`, letzter Stand `da34ac158`), `docs/archive/changelog-opencamera-2026.md`, `docs/DESIGN-SYSTEM.md` · **v2-Stand:** `master` (`b472ce517`).
> **Zweck:** Vor der Entfernung der Alt-App entscheiden, was nach `:app-v2` übernommen wird.
> **Grenze:** Kein GPL-Code und keine Alt-Assets nach v2 kopieren (Public-Ready). Übernommen werden Verhalten, Maße, Kurven und Ideen; neu geschrieben in Kotlin/Compose mit den Tokens und Regeln des Repos.
> **Arbeitsweise:** Jedes Feature wird mit Falk einzeln besprochen. Status je Punkt: **besprechen** · **übernehmen** · **überarbeiten** · **streichen** · **später**. Nach der Entscheidung entsteht je übernommenem Feature ein eigenes Issue (und pro PR ein eigener Thread/Worktree); die Entscheidung wird hier nachgetragen.

## 1. Leitplanken

- Neue Bedienelemente stehen zuerst in `ControlMap` (`:app-v2`) und der Tabelle in `docs/DESIGN-SYSTEM.md` §6.5a; `ControlMapTest` und `AgentCoverageTest` halten das gleich.
- Kommen/Gehen über `Presence`/`FadeAway` (§7), Design-Tokens und Komponenten aus `:core-ui`, nichts aus `:app` übernehmen.
- Die Alt-App bleibt bis zum Schluss im Baum als Vergleichsquelle; vorher wird ihr Stand als Git-Tag `v1-opencamera-archive` eingefroren (vgl. `docs/SPEC.md` §3). Entfernt wird `:app` erst im letzten PR, wenn alle Punkte entschieden und die Übernahmen umgesetzt oder bewusst gestrichen sind.

## 2. Übernahmeliste

### 2.1 Sichtbare Optik & Bedienung

| Punkt | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Moduswahl unter dem Auslöser** | Karussell mit Snap-to-Center (300 ms), 40-dp-Randfade, aktiver Eintrag als helle Pille mit dunkler Schrift; Foto-Welt `Foto · Panorama · Porträt`, Video-Welt `Video · Zeitlupe · Zeitraffer` | Material-3-`SingleChoiceSegmentedButtonRow`; Foto-Welt `Foto · Nacht`, Video-Welt `Video · Zeitlupe · Zeitraffer` | Optik und Karussell-Verhalten der Alt-App übernehmen. Offen: Schicksal von `Panorama` und `Porträt (Bokeh)` sowie ob `Nacht` bleibt. **Status: besprechen** |
| **Zoom-Pille** | 192 × 48 dp Kapsel, 48-dp-Zellen, aktive Stufe 44-dp-Kreis weiß, inaktive Stufen heller Text; Breite wächst mit Stufenzahl | `ZoomPill` vorhanden: gleiche Kapsel, 48-dp-Zellen, 44-dp-Kreis, Stufen aus `ZoomStops` | Im Kern schon angeglichen; Unterschiede (z. B. inaktive Textfarbe, Breite bei Zwischenwert) prüfen und angleichen. **Status: prüfen/übernehmen** |
| **Feinjustier-Rad & Zoom-Badge** | Ziehen auf der Pille oder Pinch morpht in 120 ms auf 300 × 48 dp Rad, logarithmische Skala (Hauptmarken `,5 · 1 · 2 · 5 · 10 · 30`), Badge mit exaktem Wert (`6,7×`), Rückkehr zur Pille mit exaktem Wert im nächsten Slot | Pinch zoomt direkt, Pille zeigt Live-Wert als aktive Stufe; **kein Feinjustier-Rad und kein Badge** in `ZoomPill` | Fehlt in v2. Übernehmen? Aufwand mittel; Verhalten und Kurve aus Alt-App als Vorgabe, neu in Compose. **Status: besprechen** |
| **Auslöser-Symbol Zeitlupe/Zeitraffer** | Roter 62-dp-Kern mit weißem Modussymbol (Slow-Motion bzw. Vorspulen) | Roter Kern mit weißem 30-dp-Modussymbol im `ShutterButton` | Optik liegt schon nah; Detailvergleich (Symbolgröße/Zeichnung) und Übernahme bestätigen. **Status: prüfen** |
| **Stärke-Pille Zeitlupe/Zeitraffer** | Unten rechts neben dem Pro-Knopf: dunkle Pille mit Icon und aktuellem Wert (`5×`, `1/4×`); Tippen öffnet das Pro-Panel auf dem Reiter „Geschwindigkeit“, die Raten-Chips erscheinen über dem Auslöser am Zoom-Pillen-Platz | Tempo-/Faktor-Chips sitzen in der Kopfzeile (`SLOW_MOTION_RATE` / `TIME_LAPSE_FACTOR`); keine Pille unten rechts | Optik der Pille übernehmen, Verhalten neu festlegen (nicht das alte Pro-Panel-Verhalten). Vorschlag: Pille zeigt Symbol + Wert und öffnet eine kleine Auswahl-Kapsel an Ort und Stelle (wie Timer in der Leiste); Chips in der Kopfzeile entfallen dann. **Status: besprechen** |
| **Kopfzeile links (Info-Chips)** | Modus-Chip (z. B. HDR/DRO), Auflösungs-Chip (`12 MP`, `FHD`), Video-fps-Chip (`30`, `60`, `120`, `240`) | Schwarzband existiert (70,7 dp), aber leer; nur „?“ rechts und Verstellt-Abzeichen links | Nur zeigen, wenn die zugehörigen Funktionen in v2 existieren. Auflösung/fps/HDR-Chip hängen an den Einstellungs-Features. **Status: besprechen** |
| **Kopfzeile rechts (Status-Icons)** | RAW, GPS, Ausrichtungssperre, Textstempel, Gesichtserkennung, Auto-Ausrichten, Ton aus; zusätzlich Timer und Blitz/Nacht (direkt antippbar) | „?“ und Verstellt-Abzeichen; Licht/Nacht/Timer/Dual/Filmchen sitzen in der Leiste oben rechts (#125) | Timer und Licht nicht doppelt zeigen (Leiste bleibt). Übrige Chips nur mit ihrem Feature; Ausrichtungssperre passt nicht zum festen Hochformat/Drehmodell, „Ton aus“ nicht zum Video ohne Ton-Schalter → eher streichen. **Status: besprechen** |
| **Einstellungs-Blatt (Optik)** | 538 dp hohes Blatt, Ziehgriff, Titel 24 sp, zwei Reiter (`Allgemein/Pro` bzw. `Allgemein/Mehr`), 56-dp-Zeilen mit Label + Wert und 40-dp-Optionsknöpfen, „…“-Knopf für die vollen Einstellungen | Schlichtes M3-`ModalBottomSheet` ohne Reiter, `SegmentedButton`-Zeilen, wenige Inhalte | Alt-Optik übernehmen, Inhalte nach §2.2 konsolidieren; „…“-Knopf (volle OpenCamera-Einstellungen) streichen. **Status: übernehmen (Optik)** |
| **Pro-Panel (Optik & Verhalten)** | Eigener Knopf rechts im Dock (`ms_tune`), Overlay über dem Sucher; Reiter `Alle zurücksetzen · Geschwindigkeit · Belichtung · Weißabgleich · Fokus (+ Peaking) · Verschlusszeit · ISO`; Regler-Pille 288 × 48 dp mit Maßband, Wert-Blase, Reset je Reiter | Nicht gebaut. Rechts im Dock sitzt heute die Nacht-Pille; Helligkeit/Warm/Kalt gibt es als Fokus-Regler am Sucherrand (#112) | Größter Konflikt: Überschneidung mit Helligkeit/Warm-Kalt und fehlender Platz im Dock. Erst Produktentscheidung, dann Optik/Verhalten übernehmen und überarbeiten. **Status: besprechen** |

### 2.2 Einstellungs-Blatt-Inhalte

| Bereich / Zeile | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Foto → Allgemein: Mehr Licht / Selfie-Beleuchtung** | Fünf Lichtknöpfe (`nichts · Nacht auto · Blitz auto · Nacht an · Blitz an`) bzw. Selfie-Beleuchtung vorne | Licht/Nacht in der Leiste, Ringlicht automatisch (#123), kein Bildschirm-Blitz | Nicht übernehmen (doppelt bzw. bewusst ersetzt). **Status: streichen** |
| **Foto → Allgemein: Timer** | Zeile `Aus · 3 s · 5 s · 10 s` | Timer in der Leiste oben rechts (#136/#180) | Nicht doppelt ins Blatt. **Status: streichen** |
| **Foto → Allgemein: Verhältnis** | `16:9 · 4:3` | vorhanden (`PHOTO_ASPECT`) | Behalten, nur in die Alt-Blatt-Optik einbetten. **Status: übernehmen** |
| **Foto → Pro: HDR/DRO** | `Normal · HDR · DRO` (geräteabhängig) | Nicht vorhanden | Feature-Entscheidung nötig; aufwendig in CameraX. **Status: besprechen** |
| **Foto → Pro: Auflösung** | Zwei MP-Stufen je Verhältnisklasse (größte + sparsame, z. B. 12 MP/9 MP) | Nicht vorhanden (nur `PhotoAspect`) | Übernehmen, sobald entschieden; braucht Capability-Erweiterung. **Status: besprechen** |
| **Foto → Pro: RAW/JPEG** | `Nur JPEG · RAW/JPEG` (nur wo RAW wirkt) | Nicht vorhanden | Feature-Entscheidung; CameraX-/Camera2-RAW-Aufnahme nötig. **Status: besprechen** |
| **Foto → Pro: Objektivauswahl** | `Automatisch · Manuell` (im Panorama `Automatisch · Weitwinkel`), manuell `WW · NO · TE` | Physische Linsen werden erkannt (`physicalLenses`), aber keine manuelle Auswahl in der UI | Feature-Entscheidung; in v2-Spec als späterer Pro-Punkt vorgesehen. **Status: besprechen** |
| **Video → Allgemein: Taschenlampe** | `Aus · An` | Licht in der Leiste (Torch) | Nicht doppelt. **Status: streichen** |
| **Video → Allgemein: Auflösung** | `FHD · 4K · 8K` nach Capability | vorhanden (`VIDEO_QUALITY`) | Behalten, in Alt-Optik einbetten. **Status: übernehmen** |
| **Video → Allgemein: fps** | `24 · 30 · 60` nach Capability | Nicht vorhanden | Feature-Entscheidung; braucht Kamera-Capabilities/Recorder-Planung. **Status: besprechen** |
| **Video → Allgemein: Verhältnis** | `16:9 · 4:3` (nicht vorne) | Nicht vorhanden (nur Foto-Verhältnis) | Prüfen, ob v2 das braucht; sonst streichen. **Status: besprechen** |
| **Video → Mehr: Videostabilisierung** | `Aus · An` | Nicht vorhanden | Feature-Entscheidung; CameraX-Stabilisierung prüfen. **Status: besprechen** |
| **Dual-Zeilen (nur v2)** | — | Blasen-Looks, Randfarbe im schlichten Blatt | In die neue Blatt-Optik integrieren, nicht verlieren. **Status: übernehmen** |
| **„…“-Knopf / volle Einstellungen** | Öffnet die vollständigen OpenCamera-Einstellpreferenzen | — | Streichen (OpenCamera-Ballast; v2 hat Info & Hilfe). **Status: streichen** |

### 2.3 Pro-Panel-Funktionen

| Funktion | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Alle zurücksetzen** | Setzt Belichtung, Weißabgleich, Fokus, ISO, Verschlusszeit zurück | Fokus-Regler: Reset über Verstellt-Abzeichen (#112) | Abgrenzung klären: gilt „Alle zurücksetzen“ für Pro-Werte oder auch für Helligkeit/Warm-Kalt? **Status: besprechen** |
| **Geschwindigkeit** | Zeitlupe/Zeitraffer: Raten-Chips über dem Auslöser, Pille/Reset ausgeblendet | Chips in der Kopfzeile | Hängt an der neuen Stärke-Pille (§2.1). **Status: besprechen** |
| **Belichtung** | Manuell/Auto am Maßband | Helligkeit (EV-Korrektur) als Fokus-Regler (#112) | Überschneidung: EV-Korrektur (global) vs. manuelle Belichtung (ISO/Zeit). Entscheiden, ob beides bleibt und wie es zusammenspielt. **Status: besprechen** |
| **Weißabgleich** | Manuell/Auto (Kelvin/Modi) | Warm/Kalt-Verschiebung als Fokus-Regler (#112) | Wie Belichtung: Abgrenzung klären. **Status: besprechen** |
| **Fokus (manuell) + Fokus-Peaking** | Eigener Fokus-Regler, Fokusmodi, Peaking-Schalter (rote Kanten) | Kein manueller Fokus, kein Peaking | Feature-Entscheidung; CameraX/Camera2-Fokus + Overlay-Aufwand. **Status: besprechen** |
| **Verschlusszeit** | Belichtungszeit-Regler (1/… bis lang) | Nicht vorhanden | Nur mit manuellem Modus sinnvoll (siehe Belichtung/ISO). **Status: besprechen** |
| **ISO** | ISO-Regler (Drittelstufen) | Nicht vorhanden | Nur mit manuellem Modus sinnvoll. **Status: besprechen** |

### 2.4 Weitere Funktionen der Alt-App

| Punkt | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Panorama** | Eigener Modus in der Moduswahl, Linsenpaar `0,5× · 1×`, Schwenk-Zielmarke, Level, Auslöser mit Haken | Nicht gebaut; Rust-Stitching-Kern vorhanden, Feature 4/1 in `docs/SPEC.md` | Nicht Alt-Code übernehmen; in v2 mit Rust-Kern neu bauen (gehört zur v2-Roadmap). **Status: später** |
| **Porträt / Bokeh** | Eigener Modus `Porträt` (Bokeh-Extension) | Weder in Spec noch in Moduswahl | Entscheiden, ob es zurückkommt oder endgültig entfällt. **Status: besprechen** |
| **Serienbild / Belichtungsreihe** | Burst-Modus, schnelle Fotofolge, Belichtungsreihe | Feature 9 (Serienbild-Stapel) offen; Belichtungsreihe nicht geplant | Serienbild über v2-Feature 9 klären; Belichtungsreihe vermutlich streichen. **Status: besprechen** |
| **GPS-Tagging** | Schalter + Status-Chip, EXIF-GPS | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Fotostempel** | Datum/Text/GPS-Stempel, Status-Chip | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Gesichtserkennung** | Fokus-/Belichtungs-Verfolgung per Gesicht, Status-Chip | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Auto-Ausrichten** | Fotos automatisch waagerecht drehen, Status-Chip | Nicht vorhanden | Feature-Entscheidung; vermutlich streichen (v2 hat Wasserwaage/Glyphen-Drehung). **Status: besprechen** |
| **Ton aus (Video)** | Aufnahme ohne Ton, Status-Chip | Videos immer mit Stereo-Ton (#95, kein Schalter) | Nicht übernehmen, außer ein Ton-Schalter wird später gewünscht. **Status: streichen** |
| **Pinch-Zoom** | Pinch im Sucher, Kurve und Zwischenwert-Anzeige wie Google | Pinch vorhanden (`pinchZoom`), Pille zeigt Live-Wert | Detailabgleich Kurve/Anzeige gegen Alt-App prüfen (#114 Punkt 2). **Status: prüfen** |
| **Vollständige OpenCamera-Einstellungen** | JPEG-Qualität, Video-Bitrate/Log/Tonquelle, Rauschunterdrückung, Auslöseton, Timer-Ton/Sprachausgabe, Lautstärketasten, Speicherort, Fernbedienung, Audio-Auslöser | — | Ohne konkreten Wunsch streichen (OpenCamera-Ballast). **Status: streichen** |

### 2.5 Was v2 schon hat (nicht doppelt bauen)

Dual-Kamera mit Blase, Filmchen (Aufnahme-Ziel, Liste, Editor, Export), Nacht-Modus und Auto-Nacht, Ringlicht, Foto/Video-Umschalter, Pause und Foto beim Filmen, Pause-Timer, Fokus-Regler Helligkeit/Warm-Kalt, Verstellt-Hinweis, Zoom-Pille mit Pinch, Raster, Hilfe-Seite, Update/Protokoll. Diese Punkte stehen nicht zur Übernahme aus `:app`.

## 3. Offene Produktfragen (zuerst mit Falk klären)

1. **Pro-Panel:** Behalten wir die zwei Fokus-Regler (Helligkeit/Warm-Kalt) und streichen Belichtung/Weißabgleich aus dem Pro-Panel – oder ersetzen die Regler sie? Wo sitzt der Pro-Knopf, wenn das Dock rechts von der Nacht-Pille belegt ist?
2. **Stärke-Pille Zeitlupe/Zeitraffer:** Optik übernehmen; welches Verhalten soll die Pille haben (Vorschlag: Antippen öffnet kleine Auswahl-Kapsel an der Pille, keine Kopfzeilen-Chips)?
3. **Status-Chips oben:** Welche der alten Chips wollt ihr wirklich (RAW/HDR/Auflösung/fps nur mit Feature; GPS, Textstempel, Gesichtserkennung, Auto-Ausrichten als eigene Features)? Timer/Licht bleiben in der Leiste.
4. **Modi:** Wird `Panorama` (Roadmap) und `Porträt/Bokeh` gebraucht? Bleibt `Nacht` in der Moduswahl? Wird das M3-Segment durch das alte Karussell ersetzt?
5. **Feinjustier-Rad:** Soll das alte Zoom-Rad inkl. Badge nach v2 (fehlt dort noch)?
6. **Pro-Features:** Welche der alten Zusatzfunktionen (HDR/DRO, Foto-Auflösung, RAW, Objektivwahl, Video-fps, Videostabilisierung, manueller Fokus/ISO/Verschluss, Serienbild) sind gewünscht – und in welcher Reihenfolge?

## 4. Vorgehen & Reihenfolge

1. **Einfrieren:** Altstand als Tag `v1-opencamera-archive` markieren (einmalig, bevor `:app` gelöscht wird).
2. **Besprechen:** Die Punkte aus §2 der Reihe nach mit Falk durchgehen; Entscheidung jeweils hier eintragen. Empfohlene Reihenfolge: Moduswahl/Optik → Zoom-Pille + Rad + Auslöser-Symbole → Einstellungs-Blatt (Optik, dann Inhalte) → Status-Chips → Stärke-Pille + Pro-Panel → übrige Funktionen.
3. **Issues & PRs:** Je übernommenem Feature ein eigenes Issue mit Entscheidung und betroffenen Dateien; Umsetzung in eigenem Branch/Worktree und PR, `ControlMap`/Doku-Tabelle zuerst, Tests und `./scripts/check.sh` (bzw. `pc-check.sh` auf dem Zorin-PC).
4. **Alt-App entfernen (letzter PR):** `:app` und `include ':app'` aus `settings.gradle`; alte GPL-/OpenCamera-Dateien und -Assets, `fastlane/`, `opencamera_source.txt`, `makesrcarchive.bat`, Gradle-/CI-/Skript-Verweise und Doku-Verweise (AGENTS.md, CLAUDE.md, SPEC, ARCHITECTURE, DESIGN-SYSTEM, testing-boundaries) bereinigen; `v2`/Release-Package und `check.sh` prüfen. Der Tag `v1-opencamera-archive` bleibt als Referenz.
