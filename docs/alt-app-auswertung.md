# Alt-App-Auswertung & Übernahmeliste

> **Stand:** 2026-12-22 · **Quelle:** `:app` (Open-Camera-Fork, `de.falkloewert.cameraapp`, letzter Stand `da34ac158`), `docs/archive/changelog-opencamera-2026.md`, `docs/DESIGN-SYSTEM.md` · **v2-Stand:** `master` (`a745c1d59`).
> **Zweck:** Vor der Entfernung der Alt-App entscheiden, was nach `:app-v2` übernommen wird.
> **Grenze:** Kein GPL-Code und keine Alt-Assets nach v2 kopieren (Public-Ready). Übernommen werden Verhalten, Maße, Kurven und Ideen; neu geschrieben in Kotlin/Compose mit den Tokens und Regeln des Repos.
> **Arbeitsweise:** Jedes Feature wird mit Falk einzeln besprochen. Status je Punkt: **besprechen** · **übernehmen** · **überarbeiten** · **streichen** · **später**. Nach der Entscheidung entsteht je übernommenem Feature ein eigenes Issue (und pro PR ein eigener Thread/Worktree); die Entscheidung wird hier nachgetragen.

## 1. Leitplanken

- Neue Bedienelemente stehen zuerst in `ControlMap` (`:app-v2`) und der Tabelle in `docs/DESIGN-SYSTEM.md` §6.5a; `ControlMapTest` und `AgentCoverageTest` halten das gleich.
- Kommen/Gehen über `Presence`/`FadeAway` (§7), Design-Tokens und Komponenten aus `:core-ui`, nichts aus `:app` übernehmen.
- Die Alt-App bleibt bis zum Schluss im Baum als Vergleichsquelle; vorher wird ihr Stand als Git-Tag `v1-opencamera-archive` eingefroren (vgl. `docs/SPEC.md` §3). Entfernt wird `:app` erst im letzten PR, wenn alle Punkte entschieden und die Übernahmen umgesetzt oder bewusst gestrichen sind.

## 1.1 Beschlüsse (Stand 2026-12-22)

- **Moduswahl:** Google-Camera-Karussell (waagerechte Textreihe, aktiver Modus mittig in heller Pille mit dunkler Schrift, inaktive weiß, Randclipping, Snap, 40-dp-Fade) statt M3-Segmenten. `Nacht` bleibt; `Panorama` kommt später als eigener Eintrag, sobald der Rust-Stitching-Kern fertig ist; `Porträt/Bokeh` entfällt vorerst (Notiz für später: optional, nur wenn der Aufwand vertretbar ist). Foto-Welt `Foto · Nacht`, Video-Welt `Video · Zeitlupe · Zeitraffer`; Dual bleibt Schalter in der Leiste.
- **Zoom-Pille & Feinjustier-Rad:** Feste vier Stufen hinten `0,5 · 1× · 2 · 5`, vorn `0,9 · 1 · 2 · 5`; feste Breite, keine Zusatzstufe. Zwischenwerte (Pinch/Rad) stehen als exakter Wert im nächstgelegenen Slot (`2,8×`), Tippen springt auf den Nennwert zurück. Rad + Badge werden übernommen: Ziehen auf der Pille oder Pinch morpht in 120 ms auf 300 × 48 dp, 40-dp-Randfade, fester Mittelzeiger, Badge darüber (`4,5×`); nach dem Loslassen zurück zur Pille mit exaktem Wert; Tick-Haptik nur ohne Aufnahme. Neuer Google-naher Maßstab: die ganze Skala `0,5 → 30` passt in ~246 dp, ca. 29 Striche mit ~8,5 dp Abstand (~42 dp pro Verdopplung); Hauptmarken `0,5 · 1 · 2 · 5 · 10 · 30` mit 5/5/6/5/8 Strichen Abstand (10→30 ~67 dp, länger als 5→10 ~42 dp); unter 10 mit Nachkommastelle (`0,5`), ab 10 ganze Zahlen; Zwischenstriche gleichmäßig und nicht exakt an die Zahlen gebunden. Zoomgrenzen wie Alt-App: hinten 30×, vorn 10× (löst die bisherige v2-Grenze „2 × längstes Objektiv“ ab). Farben neutral (Design-System), kein Salbei-Akzent; vorn kein alter 1,25×-Trick (1 = echtes 1×). Manuelle Objektivwahl (`WW · NO · TE`) bleibt an der späteren Objektiv-Entscheidung. **Issues:** #269 (Zoom-Rad), Zeitraffer-Rad in #217.
- **Auslöser Zeitlupe/Zeitraffer:** Roter 62-dp-Kern mit weißem 30-dp-Modussymbol (Slow-Motion bzw. Fast-Forward) wie in der Alt-App; eigene Vektor-Symbole in v2, während der Aufnahme weiterhin Stopp-Quadrat. (v2 zeigt das Symbol heute noch nicht.) **Issue:** #270.
- **Kopfband:** „?“ wandert ganz nach links. Weiße Info-Chips (18 dp, weißer Kasten, schwarzer Inhalt) nur für echte Werte (heute z. B. Video-Qualität `4K`/`FHD`); Anordnung entweder direkt neben dem „?“ stapelnd oder von rechts kommend. Status-Chips (RAW/GPS/Textstempel/Gesichtserkennung/Auto-Ausrichten) werden vorerst weggelassen, weil die Leiste rechts steht; Ausrichtungssperre und Ton aus streichen. Timer/Licht/Nacht/Taschenlampe bleiben in der Leiste. Verstellt-Hinweis bleibt als eigener Chip oben links im Sucher.
- **Unterer Bereich / Regler-Blatt (Details im neuen Thread):** Dock und Blatt werden ziemlich genau ein Google-Camera-Klon (Referenz-Screenshots: obere Info-Zeile, unten Kachel-Reihe mit „Alle zurücksetzen“ + Reitern, Einstell-Pille im Zoom-Pillen-Platz). Dock links wird ein Zahnrad für das Einstellungs-Blatt (Inhalte später). Das Regler-Symbol wandert nach rechts und öffnet das Regler-Blatt für die noch nicht eingebauten Steuerungen (Helligkeit, Shadows, Weißabgleich, Fokus, Belichtung …). In bestimmten Modi (Zeitlupe/Zeitraffer) steht unten rechts die Stärke-Pille (Symbol + Wert); beim Öffnen des Blatts wird die Zoom-Pille zur Einstell-Pille. Offene Feinheiten (u. a. Verbleib der Sucher-Regler, „Alle zurücksetzen“, Tippen der Pille, Konflikt mit der Nacht-Pille) werden im neuen Thread „Unterer Bereich: Leiste, Regler-Blatt & Zeitraffer“ geklärt; ein erster Mockup-Bogen zur Stärke-Pille wurde gezeigt, Falks Wunsch-Bild fließt dort ein. **Stand:** Regler-Blatt (#216/#223), Nacht-Stufen (#218) und Astro (#224) sind gebaut; offen im unteren Bereich sind #215 (Dock/Kopfband), #217 (Stärke-Pille/Rad) und #219 (Zeitraffer „Länge“).
- **Zeitraffer:** Geschwindigkeit wie Google-Pillen plus Feinjustier-Rädchen (wie Zoom) bis maximal 1800× (Pflanzenwachstum). Zweite Einstellung „Länge“: unendlich oder feste Filmlänge, mit Standardzeiten und Rädchen; Details (Standardwerte, Radbereich, Verhalten am Ende, Anzeige) im neuen Thread. Die bestehenden v2-Faktoren 5/10/30/120 werden dafür erweitert.
- **Stärke-Pille Zeitlupe/Zeitraffer:** Aussehen der Alt-App (dunkle Dock-Pille, Symbol + Wert) ist gesetzt; Verhalten und Feinschliff werden im neuen Thread anhand des Google-Blatt-Entwurfs geklärt.

## 2. Übernahmeliste

### 2.1 Sichtbare Optik & Bedienung

| Punkt | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Moduswahl unter dem Auslöser** | Karussell mit Snap-to-Center (300 ms), 40-dp-Randfade, aktiver Eintrag als helle Pille mit dunkler Schrift; Foto-Welt `Foto · Panorama · Porträt`, Video-Welt `Video · Zeitlupe · Zeitraffer` | Material-3-`SingleChoiceSegmentedButtonRow`; Foto-Welt `Foto · Nacht`, Video-Welt `Video · Zeitlupe · Zeitraffer` Google-Karussell-Optik übernehmen; `Nacht` bleibt, `Panorama` später (Rust-Kern), `Porträt/Bokeh` vorerst gestrichen (Notiz für später). **Status: übernehmen (entschieden)** |
| **Zoom-Pille** | 192 × 48 dp Kapsel, 48-dp-Zellen, aktive Stufe 44-dp-Kreis weiß, inaktive Stufen heller Text; Breite wächst mit Stufenzahl | `ZoomPill` vorhanden: gleiche Kapsel, 48-dp-Zellen, 44-dp-Kreis, Stufen aus `ZoomStops` Feste vier Stufen (hinten `0,5 · 1× · 2 · 5`, vorn `0,9 · 1 · 2 · 5`), feste Breite, Live-Wert im nächsten Slot; Grenzen hinten 30×, vorn 10×; neutrale Farben. **Status: übernehmen (entschieden, Issue #269)** |
| **Feinjustier-Rad & Zoom-Badge** | Ziehen auf der Pille oder Pinch morpht in 120 ms auf 300 × 48 dp Rad, logarithmische Skala (Hauptmarken `,5 · 1 · 2 · 5 · 10 · 30`), Badge mit exaktem Wert (`6,7×`), Rückkehr zur Pille mit exaktem Wert im nächsten Slot | Pinch zoomt direkt, Pille zeigt Live-Wert als aktive Stufe; **kein Feinjustier-Rad und kein Badge** in `ZoomPill` Übernehmen, aber mit neuem Google-nahem Maßstab (ganze Skala 0,5→30 in ~246 dp, ~8,5 dp je Strich, ~42 dp pro Verdopplung, 10→30 länger); Rad + Badge wie Alt-App. **Status: übernehmen (entschieden, Issue #269)** |
| **Auslöser-Symbol Zeitlupe/Zeitraffer** | Roter 62-dp-Kern mit weißem Modussymbol (Slow-Motion bzw. Vorspulen) | Roter Kern mit weißem 30-dp-Modussymbol im `ShutterButton` Übernehmen (roter 62-dp-Kern, weißes 30-dp-Symbol, eigene Vektoren); v2 zeigt es heute noch nicht. **Status: übernehmen (entschieden, Issue #270)** |
| **Stärke-Pille Zeitlupe/Zeitraffer** | Unten rechts neben dem Pro-Knopf: dunkle Pille mit Icon und aktuellem Wert (`5×`, `1/4×`); Tippen öffnet das Pro-Panel auf dem Reiter „Geschwindigkeit“, die Raten-Chips erscheinen über dem Auslöser am Zoom-Pillen-Platz | Tempo-/Faktor-Chips sitzen in der Kopfzeile (`SLOW_MOTION_RATE` / `TIME_LAPSE_FACTOR`); keine Pille unten rechts Optik übernommen; Verhalten im neuen Thread „Unterer Bereich: Leiste, Regler-Blatt & Zeitraffer“ zusammen mit dem Google-nahen Regler-Blatt geklärt; beschlossen und offen in #215/#217/#219. **Status: übernehmen (entschieden, Issues #215/#217/#219)** |
| **Kopfzeile links (Info-Chips)** | Modus-Chip (z. B. HDR/DRO), Auflösungs-Chip (`12 MP`, `FHD`), Video-fps-Chip (`30`, `60`, `120`, `240`) | Schwarzband existiert (70,7 dp), aber leer; nur „?“ rechts und Verstellt-Abzeichen links „?“ ganz nach links; weiße Info-Chips nur für echte Werte (heute z. B. Video-Qualität), daneben oder von rechts; Auflösung/fps/HDR erst mit ihren Features. **Status: übernehmen (entschieden, #215; Inhalte #225–#228)** |
| **Kopfzeile rechts (Status-Icons)** | RAW, GPS, Ausrichtungssperre, Textstempel, Gesichtserkennung, Auto-Ausrichten, Ton aus; zusätzlich Timer und Blitz/Nacht (direkt antippbar) | „?“ und Verstellt-Abzeichen; Licht/Nacht/Timer/Dual/Filmchen sitzen in der Leiste oben rechts (#125) Status-Chips vorerst weglassen (Leiste rechts); Timer/Licht/Nacht bleiben in der Leiste; Ausrichtungssperre und Ton aus streichen. **Status: streichen (vorerst)** |
| **Einstellungs-Blatt (Optik)** | 538 dp hohes Blatt, Ziehgriff, Titel 24 sp, zwei Reiter (`Allgemein/Pro` bzw. `Allgemein/Mehr`), 56-dp-Zeilen mit Label + Wert und 40-dp-Optionsknöpfen, „…“-Knopf für die vollen Einstellungen | Schlichtes M3-`ModalBottomSheet` ohne Reiter, `SegmentedButton`-Zeilen; Inhalte Foto-Verhältnis, Video-Qualität, Blasen-Looks und -Randfarbe. Blatt-Optik wird Google-naher Klon analog Regler-Blatt (#216); „…“-Knopf gibt es in v2 nicht und bleibt weg. **Status: überarbeiten (entschieden, Issue #271; Inhalte siehe §2.2)** |
| **Pro-Panel (Optik & Verhalten)** | Eigener Knopf rechts im Dock (`ms_tune`), Overlay über dem Sucher; Reiter `Alle zurücksetzen · Geschwindigkeit · Belichtung · Weißabgleich · Fokus (+ Peaking) · Verschlusszeit · ISO`; Regler-Pille 288 × 48 dp mit Maßband, Wert-Blase, Reset je Reiter | Als Google-nahes Regler-Blatt gebaut (#216/#223): Helligkeit und Weißabgleich aktiv, weitere Kacheln grau („Kommt bald“), Nacht-Kachel #218, Astro #224; Stärke-Pille und Zeitraffer „Länge“ offen in #215/#217/#219. **Status: übernommen/überarbeitet (gebaut; offene Pro-Funktionen siehe §2.3)** |

### 2.2 Einstellungs-Blatt-Inhalte

| Bereich / Zeile | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Foto → Allgemein: Mehr Licht / Selfie-Beleuchtung** | Fünf Lichtknöpfe (`nichts · Nacht auto · Blitz auto · Nacht an · Blitz an`) bzw. Selfie-Beleuchtung vorne | Licht/Nacht in der Leiste, Ringlicht automatisch (#123), kein Bildschirm-Blitz | Nicht übernehmen (doppelt bzw. bewusst ersetzt). **Status: streichen** |
| **Foto → Allgemein: Timer** | Zeile `Aus · 3 s · 5 s · 10 s` | Timer in der Leiste oben rechts (#136/#180) | Nicht doppelt ins Blatt. **Status: streichen** |
| **Foto → Allgemein: Verhältnis** | `16:9 · 4:3` | vorhanden (`PHOTO_ASPECT`) | Behalten, zieht in die neue Blatt-Optik (#271) um. **Status: übernehmen (bleibt)** |
| **Foto → Pro: HDR/DRO** | `Normal · HDR · DRO` (geräteabhängig) | Nicht vorhanden | Feature-Entscheidung nötig; aufwendig in CameraX. **Status: besprechen** |
| **Foto → Pro: Auflösung** | Zwei MP-Stufen je Verhältnisklasse (größte + sparsame, z. B. 12 MP/9 MP) | Nicht vorhanden (nur `PhotoAspect`) | Übernommen (Falk 2026-12-19); braucht Capability-Erweiterung, Zeile im Einstellungs-Blatt. **Status: übernehmen (Issue #225)** |
| **Foto → Pro: RAW/JPEG** | `Nur JPEG · RAW/JPEG` (nur wo RAW wirkt) | Nicht vorhanden | Feature-Entscheidung; CameraX-/Camera2-RAW-Aufnahme nötig. **Status: besprechen** |
| **Foto → Pro: Objektivauswahl** | `Automatisch · Manuell` (im Panorama `Automatisch · Weitwinkel`), manuell `WW · NO · TE` | Physische Linsen werden erkannt (`physicalLenses`), aber keine manuelle Auswahl in der UI | Übernommen, aber später (nach dem Blatt-/Dock-Umbau). **Status: übernehmen (später, Issue #227)** |
| **Video → Allgemein: Taschenlampe** | `Aus · An` | Licht in der Leiste (Torch) | Nicht doppelt. **Status: streichen** |
| **Video → Allgemein: Auflösung** | `FHD · 4K · 8K` nach Capability | vorhanden (`VIDEO_QUALITY`) | Behalten, zieht in die neue Blatt-Optik (#271) um. **Status: übernehmen (bleibt)** |
| **Video → Allgemein: fps** | `24 · 30 · 60` nach Capability | Nicht vorhanden | Übernommen (Falk 2026-12-19); Zeile „Bildrate“ im Einstellungs-Blatt, Stufen aus Capabilities. **Status: übernehmen (Issue #226)** |
| **Video → Allgemein: Verhältnis** | `16:9 · 4:3` (nicht vorne) | Nicht vorhanden (nur Foto-Verhältnis) | Prüfen, ob v2 das braucht; sonst streichen. **Status: besprechen** |
| **Video → Mehr: Videostabilisierung** | `Aus · An` | Nicht vorhanden | Ersetzt durch „Stabilisierung Foto + Video“ mit drei Stufen (Aus / nur mechanisch (OIS) / mechanisch + Software-Crop), gilt für Foto und Video. **Status: übernehmen (Issue #228)** |
| **Dual-Zeilen (nur v2)** | — | Blasen-Looks, Randfarbe im schlichten Blatt | Behalten, ziehen in die neue Blatt-Optik (#271) um. **Status: übernehmen (bleibt)** |
| **„…“-Knopf / volle Einstellungen** | Öffnet die vollständigen OpenCamera-Einstellpreferenzen | Nicht vorhanden | Streichen (OpenCamera-Ballast; v2 hat Info & Hilfe); in v2 gibt es den Knopf nicht und er bleibt weg. **Status: streichen (erledigt)** |

### 2.3 Pro-Panel-Funktionen

| Funktion | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Alle zurücksetzen** | Setzt Belichtung, Weißabgleich, Fokus, ISO, Verschlusszeit zurück | Gebaut (#216/#223): roter Gesamt-Reset im Regler-Blatt, zweiter Tipp bestätigt innerhalb 3 s; setzt Helligkeit und Warm/Kalt zurück | Abgrenzung damit geklärt: gilt für alle manuellen Regler des aktiven Modus; neue Pro-Regler (§2.3) kommen dazu. **Status: übernommen (gebaut)** |
| **Geschwindigkeit** | Zeitlupe/Zeitraffer: Raten-Chips über dem Auslöser, Pille/Reset ausgeblendet | Chips in der Kopfzeile | Hängt an der Stärke-Pille und dem Regler-Blatt; beschlossen, Umsetzung in #217/#219. **Status: übernehmen (Issues #217/#219)** |
| **Belichtung** | Manuell/Auto am Maßband | Helligkeit (EV-Korrektur) als Fokus-Regler (#112) | Überschneidung: EV-Korrektur (global) vs. manuelle Belichtung (ISO/Zeit). Entscheiden, ob beides bleibt und wie es zusammenspielt. **Status: besprechen** |
| **Weißabgleich** | Manuell/Auto (Kelvin/Modi) | Warm/Kalt-Verschiebung als Fokus-Regler (#112) | Wie Belichtung: Abgrenzung klären. **Status: besprechen** |
| **Fokus (manuell) + Fokus-Peaking** | Eigener Fokus-Regler, Fokusmodi, Peaking-Schalter (rote Kanten) | Kein manueller Fokus, kein Peaking | Feature-Entscheidung; CameraX/Camera2-Fokus + Overlay-Aufwand. **Status: besprechen** |
| **Verschlusszeit** | Belichtungszeit-Regler (1/… bis lang) | Nicht vorhanden | Nur mit manuellem Modus sinnvoll (siehe Belichtung/ISO). **Status: besprechen** |
| **ISO** | ISO-Regler (Drittelstufen) | Nicht vorhanden | Nur mit manuellem Modus sinnvoll. **Status: besprechen** |

### 2.4 Weitere Funktionen der Alt-App

| Punkt | Alt-App (`:app`) | v2 heute | Vorschlag / Status |
|---|---|---|---|
| **Panorama** | Eigener Modus in der Moduswahl, Linsenpaar `0,5× · 1×`, Schwenk-Zielmarke, Level, Auslöser mit Haken | Nicht gebaut; Rust-Stitching-Kern vorhanden, Feature 4/1 in `docs/SPEC.md` | Nicht Alt-Code übernehmen; in v2 mit Rust-Kern neu bauen (gehört zur v2-Roadmap). **Status: später** |
| **Porträt / Bokeh** | Eigener Modus `Porträt` (Bokeh-Extension) | Weder in Spec noch in Moduswahl | Vorerst gestrichen (§1.1, Notiz für später: optional, nur wenn der Aufwand vertretbar ist). **Status: gestrichen (vorerst)** |
| **Serienbild / Belichtungsreihe** | Burst-Modus, schnelle Fotofolge, Belichtungsreihe | Feature 9 (Serienbild-Stapel) offen; Belichtungsreihe nicht geplant | Serienbild über v2-Feature 9 klären; Belichtungsreihe vermutlich streichen. **Status: besprechen** |
| **GPS-Tagging** | Schalter + Status-Chip, EXIF-GPS | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Fotostempel** | Datum/Text/GPS-Stempel, Status-Chip | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Gesichtserkennung** | Fokus-/Belichtungs-Verfolgung per Gesicht, Status-Chip | Nicht vorhanden | Feature-Entscheidung; sonst streichen. **Status: besprechen** |
| **Auto-Ausrichten** | Fotos automatisch waagerecht drehen, Status-Chip | Nicht vorhanden | Feature-Entscheidung; vermutlich streichen (v2 hat Wasserwaage/Glyphen-Drehung). **Status: besprechen** |
| **Ton aus (Video)** | Aufnahme ohne Ton, Status-Chip | Videos immer mit Stereo-Ton (#95, kein Schalter) | Nicht übernehmen, außer ein Ton-Schalter wird später gewünscht. **Status: streichen** |
| **Pinch-Zoom** | Pinch im Sucher, Kurve und Zwischenwert-Anzeige wie Google | Pinch vorhanden (`pinchZoom`), Pille zeigt Live-Wert | Detailabgleich Kurve/Anzeige gegen Alt-App gehört zum Zoom-Issue (#114 Punkt 2). **Status: übernehmen (Issue #269)** |
| **Vollständige OpenCamera-Einstellungen** | JPEG-Qualität, Video-Bitrate/Log/Tonquelle, Rauschunterdrückung, Auslöseton, Timer-Ton/Sprachausgabe, Lautstärketasten, Speicherort, Fernbedienung, Audio-Auslöser | — | Ohne konkreten Wunsch streichen (OpenCamera-Ballast). **Status: streichen** |

### 2.5 Was v2 schon hat (nicht doppelt bauen)

Dual-Kamera mit Blase, Filmchen (Aufnahme-Ziel, Liste, Editor, Export), Nacht-Modus und Auto-Nacht, Ringlicht, Foto/Video-Umschalter, Pause und Foto beim Filmen, Pause-Timer, Fokus-Regler Helligkeit/Warm-Kalt, Verstellt-Hinweis, Zoom-Pille mit Pinch, Raster, Hilfe-Seite, Update/Protokoll. Diese Punkte stehen nicht zur Übernahme aus `:app`.

## 3. Offene Produktfragen

1. **Kopfband:** endgültige Anordnung der weißen Wert-Chips. Doku sagt „direkt neben dem ‚?‘ stapelnd oder von rechts kommend“, Issue #215 sagt „direkt rechts neben dem ‚?‘ in einer Reihe (nicht stapelnd)“ – bitte entscheiden. Status-Chips bleiben vorerst weg, können später noch einmal geprüft werden.
2. **Unterer Bereich:** in Arbeit/offen sind #215 (Dock & Kopfband), #217 (Stärke-Pille, Einstell-Pille, Rad bis 1800×) und #219 (Zeitraffer „Länge“); Regler-Blatt (#216/#223), Nacht-Stufen (#218) und Astro (#224) sind gebaut.
3. **Einstellungs-Blatt-Inhalte (§2.2):** noch offen sind HDR/DRO, RAW/JPEG und Video-Seitenverhältnis `16:9 · 4:3`; entschieden sind Foto-MP (#225), Video-fps (#226), Objektivauswahl (#227, später) und Stabilisierung Foto + Video (#228). Blatt-Optik: #271.
4. **Weitere Pro-Funktionen (§2.3):** manuelle Belichtung (Abgrenzung zu EV-Korrektur/Helligkeit), Weißabgleich/Kelvin (Abgrenzung zu Warm/Kalt), manueller Fokus + Peaking, Verschlusszeit, ISO.
5. **Weitere Alt-Funktionen (§2.4):** Serienbild/Belichtungsreihe (Serienbild über v2-Feature 9), GPS-Tagging, Fotostempel, Gesichtserkennung, Auto-Ausrichten.

## 4. Vorgehen & Reihenfolge

1. **Einfrieren:** Altstand als Tag `v1-opencamera-archive` markieren. **Erledigt:** Tag existiert; das Entfernen von `:app` läuft im Aufräum-Issue #262 (nach Release `v0.4.0`).
2. **Besprechen:** Die Punkte aus §2 der Reihe nach mit Falk durchgehen; Entscheidung jeweils hier eintragen. Erledigt/entschieden: Moduswahl, Zoom-Pille + Rad (#269), Auslöser-Symbole (#270), Kopfband-Grundsatz, Einstellungs-Blatt-Optik (#271), Blatt-Inhalte (#225–#228); unterer Bereich in #215/#217/#219. Offen: siehe §3.
3. **Issues & PRs:** Je übernommenem Feature ein eigenes Issue mit Entscheidung und betroffenen Dateien; Umsetzung in eigenem Branch/Worktree und PR, `ControlMap`/Doku-Tabelle zuerst, Tests und `./scripts/pc-check.sh` auf dem Zorin-PC. Erstellte Issues: #215, #217, #219, #225–#228, #269–#271.
4. **Alt-App entfernen (letzter PR):** über #262: `:app` und `include ':app'` aus `settings.gradle`; alte GPL-/OpenCamera-Dateien und -Assets, `fastlane/`, `opencamera_source.txt`, `makesrcarchive.bat`, Gradle-/CI-/Skript-Verweise und Doku-Verweise (AGENTS.md, CLAUDE.md, SPEC, ARCHITECTURE, DESIGN-SYSTEM, testing-boundaries) bereinigen; `v2`/Release-Package und `check.sh` prüfen. Der Tag `v1-opencamera-archive` bleibt als Referenz.
