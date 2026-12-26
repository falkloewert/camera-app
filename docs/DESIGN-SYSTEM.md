# Design-System & UI-Spezifikation (`camera-app`)

> **Maße und Einzelheiten.** Die Regeln (wohin kommt was, welches Element, wie sieht es aus) stehen kurz in [`UI-REGELN.md`](UI-REGELN.md), zuerst dort lesen. Bei Widerspruch gelten die Regeln dort.
> Konsolidiert alle gemessenen Pixel-Referenzwerte (`960 × 2142 px` @ `2,25 px/dp` = `427 × 952 dp`), Design-Entscheidungen aus v1 (Schritte A–N) und das Branding aus Issue #16.
> Referenzbilder: [`docs/design-reference/`](design-reference/) (4 Kern-PNGs) · Historische Einzel-Analysen: [`docs/archive/design-reference/`](archive/design-reference/).

> **Designsprache ab 2026-11-23 (Falks Entscheidung): [Material 3](https://m3.material.io/) von Google.** Komponenten, Farbrollen (neutrales Schwarz-Weiß-Schema, seit 2026-11-30), Typografie, Abstände, Formen, Motion und Barrierefreiheit folgen den M3-Richtlinien und den Compose-Material3-Standardkomponenten. Vorrang: Auf der Kamera-Seite gelten die gemessenen und abgenommenen Werte unten, auf allen anderen Seiten M3 (`UI-REGELN.md`, Teil B).

---

## 1. Grundregeln & Design-Prinzipien

1. **Fest dunkel (Material 3 Dark):** Kein `DayNight`, kein System-Hellmodus, kein `DynamicColors` — die Kamera-Oberfläche sieht immer konsistent aus.
2. **Gemessene Werte schlagen Schätzwerte:** Alle dp-Maße unten stammen aus Pixel-Referenzmessungen (2,25 px/dp) und sind für `:core-ui` verbindlich.
3. **Keine schwebenden Layout-Sprünge:** Die drei Fußzeilen (Dock, Moduswahl, Auslöser) hängen **einzeln am unteren Bildschirmrand**, niemals aneinander gekettet. Beim Ausblenden während einer Aufnahme bleibt der Platz reserviert.
4. **Minimalismus bei Bewegung & Text:** Keine Info-Toasts (nur echte Fehler). Nur wenige gezielte Animationen sind erlaubt (§7). Die Linsen-Anzeige (§7) ist kein Toast: sie überbrückt nur die Wartezeit beim Kamerawechsel.
5. **100 % eigene, lizenzsaubere Assets:** Icons ausschließlich aus **Material Symbols** (Apache-2.0) oder eigene Vektor-Drawables (kein Pixel-/Open-Camera-Asset übernehmen).

---

## 2. Farbpalette & Tokens

### 2.1 Kamera-Chrome (Sucher-Ansicht – gemessen & abgenommen)

| Token / Rolle | Hex / Alpha | Verwendung |
|---|---|---|
| `cameraChromeBackground` | `#000000` | Kopfband, Fußfläche, Fensterhintergrund (rein schwarz, kein Verlauf) |
| `overlayContainer` | `#B81F1F1F` (`rgba(31,31,31,0.72)`) | alle Flächen über dem Sucher (Leiste, Zoom-Pille, Stufen-Pillen `NIGHT_SETTING` und `SPEED_SETTING`, Timer- und Blasen-Knöpfe, Galerie, Kamera-Wechsel (auch im Panorama), Pause und Foto beim Filmen; die Nacht-Pille im Dock nutzt dagegen `surfaceContainerHighest`, siehe `dockControlFill`), eine Farbe seit #110; Zoom-Rad, Pro-Regler-Pille, Tempo-/Stärke-Leiste *(optionaler Blur API 31+ nur als spätere Ergänzung)* |
| `shutterRowScrim` | `#99000000` (`rgba(0,0,0,0.60)`) | Auslöser-Außenring, unteres Ende des Verlaufs hinter der Auslöser-Zeile *(PM-6: Kontrast auf reinem Schwarz im Blick behalten)* |
| `shutterContrastStroke` | `#33FFFFFF` (`rgba(255,255,255,0.20)`) | 1-dp-Kontur des Auslöser-Außenrings (§6.4) |
| `cameraAccent` | `#FFFFFF` | Aktive Auswahl-Flächen auf Kamera-Chrome & Sheet-Knöpfen (aktive Zoom-Stufe, aktive Modus-Pille, gewählter Sheet-Button) |
| `cameraOnAccent` | `#000000` | Text & Icons auf `cameraAccent` |
| `primaryGlyph` | `#FFFFFF` | Foto-Auslöser-Kern, Primär-Icons, Titel, Kopf-Chip-Füllung, Wertzeilen |
| secondaryGlyph | `#C4C7C5` | Inaktive Icons & Sekundärtext |
| modeBarInactive | `#8E918F` | Inaktive Einträge im Modus-Karussell & Tempo-Chips *(bei hellem Sucher-Hintergrund auf Kontrast achten)* |
| `videoAccent` | `#E53935` | Video-Auslöser-Kern, Aufnahme-Stopp-Quadrat, Aufnahme-Timer |
| `levelerFocusSignal` | `#FEE75C` | Fokus-Ring, eingerastete Wasserwaage / Ziel-Fadenkreuz |
| gridLine | `#40FFFFFF` (`rgba(255,255,255,0.25)`) | 3×3-Drittelraster |
| dockControlFill | `#353535` (`surfaceContainerHighest`) | Linker/rechter Dock-Kreis, Foto/Video-Umschalter-Pille |
| sheetPanel | `#EB000000` | Einstellungs-Blatt-Hintergrund (Sucher dahinter **nicht** abgedunkelt) |
| sheetButtonInactive | `#1F1F1F` | Inaktive Options-Quadrate im Blatt & Pro-Panel-Kacheln (Glyph `#E2E2E2`) |
| sheetTabActive / Inactive | `#FFFFFF` (`#1B1B1B`) / `#2A2A2A` (`#E2E2E2`) | Reiter-Umschalter im Blatt (weiß wie `cameraAccent`) |
| sheetHandleOutline | `#919191` | Ziehgriff & Kontur des „…“-Buttons |
| M3 `error` auf `onError` | `#FFB4AB` auf `#690005` | Gesamt-Reset im Regler-Blatt, zuerst Kreis, dann Bestätigungs-Pille |

Ohne Backticks: Zielwerte ohne Code-Feld (nicht mehr in `CameraChromeColors`, seit #110 entfernt, da nichts sie las). Die Oberfläche nimmt dafür heute `MaterialTheme.colorScheme`.

### 2.2 Material-3-Farbschema (neutral Schwarz-Weiß, seit 2026-11-30)

**Falks Entscheidung 2026-11-30:** Erst eine saubere, schlichte Basis in Schwarz-Weiß nach M3, kein eigenes Marken-Farbdesign. Der Salbei-Seed aus Issue #39 ist damit abgelöst.

Für alle App-Oberflächen gilt das M3-`darkColorScheme` **`SchemeMonochrome`**, berechnet **einmalig** mit der Referenzimplementierung `@material/material-color-utilities` 0.4.0 (dunkel, Kontrast 0) und direkt in `CameraBrandDarkColorScheme` hinterlegt, alle Rollen gesetzt. Kein Dynamic Color. Ein Test prüft für alle Vorder-/Hintergrund-Paare WCAG-AA (≥ 4,5:1). Eine spätere Markenfarbe tauscht nur diesen Konstantenblock (z. B. `SchemeTonalSpot(seed)`), sonst nichts.

| M3-Rolle | Hex | Verwendung |
|---|---|---|
| `primary` / `onPrimary` | `#FFFFFF` / `#1B1B1B` | Primär-Akzent, Buttons, Fokus |
| `primaryContainer` / `onPrimaryContainer` | `#D4D4D4` / `#000000` | Container-Hervorhebung |
| `secondaryContainer` / `onSecondaryContainer` | `#474747` / `#E2E2E2` | Gewählter Modus, tonale Buttons |
| `surface` / `background` | `#131313` | App-Flächen abseits des Suchers |
| `surfaceContainer` / `…High` / `…Highest` | `#1F1F1F` / `#2A2A2A` / `#353535` | Karten, Chips und Bedienelemente über dem Sucher (mit Alpha) |
| `onSurface` / `onSurfaceVariant` | `#E2E2E2` / `#C6C6C6` | Texte, Untertitel |
| `outline` / `outlineVariant` | `#919191` / `#474747` | Konturen, Trenner |
| `error` / `onError` | `#FFB4AB` / `#690005` | Fehlerzustände |

**Funktionsfarben bleiben farbig** (sie sind Signale, kein Branding): Aufnahme-Rot `videoAccent` `#E53935`, Fokus/Wasserwaage-Gelb `levelerFocusSignal` `#FEE75C`, Fehler-Rot aus dem Schema. **Blasen-Rand (Issue #70):** Weiß `#FFFFFF` (Standard), Blau `#4FA3FF`, Grün `#4CD08A`, Violett `#B388FF` (`BubbleBorderColor`); Gelb und Rot bleiben den Signalen vorbehalten, ein Test prüft das.

---

## 3. Typografie & Zahlenformat

- **M3-Typoskala (seit Issue #39):** `CameraAppTypography` ist die komplette Material-3-Skala (Display bis Label) in Roboto Flex. Die Größen unten gelten nur noch für kamera-spezifische Texte (`CameraTextStyles`: Zoom-Stufen, Zoom-Rad, Kopfzeilen-Chips).
- **Schriftfamilie:** **Roboto Flex** (SIL OFL, Lizenz [`roboto_flex_OFL.txt`](../roboto_flex_OFL.txt)), app-weit im Theme gesetzt.
- **Schriftgewichte:** Aktiv/hervorgehoben **600 (SemiBold)** statt `BOLD` (700); inaktive Labels/Reiter **500 (Medium)**.
- **Größen-Skala:**
  - Blatt-Titel: `24 sp`, Gewicht 600 *(Container-Höhe flexibel statt starrer 32-dp-Box, damit Unterlängen wie „g“ nicht abschneiden!)*
  - Blatt-Wertzeile: `18 sp` *(bewusst 18 statt 20 sp, damit System-`fontScale = 1,15` sauber ins 56-dp-Raster passt)*
  - Blatt-Reiter: `16 sp`, Gewicht 500
  - Modus-Karussell `16 sp` (Gewicht 500), Blatt-Label `14 sp`
  - Zoom-Stufen & Zoom-Badge: `13 sp`, Gewicht 600
  - Zoom-Rad-Zahlen: `12 sp`, 60 % Weiß (`#99FFFFFF`)
  - Kopfzeilen-Chips: `9 dp` (zweizeilig z. B. `12 MP`, Zeilenabstand `0.7`)
- **Sprache (#214, Falk 2026-12-25):** Die App ist nur Englisch (US-Schreibweise), auf jedem Handy. Texte stehen in `values/strings.xml`, ein `values-de` gibt es nicht. Deutsche UI-Namen in dieser Datei sind Arbeitsbegriffe der Doku.
- **Datum und Uhrzeit:** englische Wörter in der Reihenfolge der Handy-Region (`25 Dec`, `15:45`; USA `Dec 25`, `3:45 PM`), immer über `dateLocale` (`:core-ui`).
- **Zahlenformatierung:** Dezimal-**Punkt** auf jedem Handy, Malzeichen **`×`** statt `x`. Zahlen mit Komma in dieser Datei meinen dieselben Werte.
  - Unter `1`: mit führender Null (`0.5`, `0.9`, `0.7×`; seit #269)
  - `1..9.9`: maximal eine Nachkommastelle (`1×`, `6.7×`)
  - Ab `10`: ganzzahlig (`17×`), damit jeder Wert sicher in den 44-dp-Zoom-Kreis passt
  - Nur die **aktive** Zoom-Stufe trägt das `×` (`0.5 · 1× · 2 · 5`).
  - **Tempo im Filmchen-Editor** (`FilmchenLabels.tempo`, nicht `ZoomFormatter`): unter `1` bis zwei Stellen (`0.5×`, `0.75×`, altes Drittel `0.33×`), sonst wie oben (`1×`, `1.5×`, `20×`). Knopf und großer Wert tragen das `×`, die Zahlen am Lineal nicht.

---

## 4. Branding & App-Icon (Issue #16)

- **Icon (Falks Entscheidung 2026-11-30):** Neutrale Kamera-Blende, **weiß auf Schwarz**, als **Adaptive Icon** ([`app-v2/…/mipmap-anydpi/ic_launcher.xml`](../app-v2/src/main/res/mipmap-anydpi/ic_launcher.xml)):
  - Hintergrund `ic_camera_brand_background`: `#000000`
  - Vordergrund `ic_camera_brand_foreground` (`:core-ui`): 6 weiße Lamellen als gefüllte Flächen um eine Sechseck-Öffnung, Fugen ausgespart (Scheibe r = 27, Öffnung r = 10,5, Fuge 2,4 im 108er-Raster, ganz in der 66-dp-Sicherheitszone).
  - Monochrom-Ebene `ic_launcher_monochrome` (Android 13+ „Designte Symbole“): dieselben Lamellen-Flächen, das System färbt ein.
  - Keine PNG-Fallbacks und kein eigenes `roundIcon` nötig: ab `minSdk 31` erzeugt Android alle Masken aus dem Adaptive Icon.
- **App-Name:** Vorläufig **„Falks Kamera v2“** (Unterscheidung zur früheren Alt-App „Falks Kamera“, die noch auf dem Gerät liegen kann); vor einem Public Release Wechsel auf einen neutralen Markennamen. Keine `Open Camera`-Strings oder `net.sourceforge.opencamera`-Verweise.
- **Spätere Marke:** Farbe kommt über §2.2 (ein Konstantenblock), Icon über die drei Drawables oben. Keine weitere Stelle im Code kennt Markenwerte.

---

## 5. Pixel-Drehmodell (verbindlich)

- **Fenster fest auf Hochformat (`portrait`) gesperrt**, inklusive `windowLayoutInDisplayCutoutMode = shortEdges` (bis in die Display-Aussparung). Einzige Ausnahme: der Betrachter der Galerie dreht mit dem Handy (§6.9), sofern die Drehung im System an ist.
- **Ortsfestes Layout:** Position und Größe von Sucher, Kopfband, Zoom-Pille, Auslöser, Karussell und Dock ändern sich beim Drehen **nie**.
- **Isolierte Glyphen-Drehung:** Ein Orientierungssensor (60°-Hysterese, 0° / 90° / 180° / 270°) dreht ausschließlich die Glyphen (Icons, Zoom-Ziffern, Galerie-Thumbnail, Auslöser-Symbol, Umschalter-Icons, Zoom-Badge, Kopf-Chips) um die eigene Achse — **300 ms**, Easing `cubic-bezier(0.2, 0, 0, 1)`.
- **Modus-Beschriftungen:** Bleiben in der Leiste gedreht (quer lesbar, wie gedruckt).
- **Einstellungs-Blatt:** Bleibt wie alles andere unten stehen, nur die Zeichen in den Knöpfen drehen sich mit.
- **Dateien:** EXIF-Orientierung (Fotos) und Video-Rotations-Hint folgen immer der realen physischen Orientierung.

---

## 6. Layout-Geometrie & Komponenten-Maße

Alle vertikalen Anker sind ab der **unteren Bildschirmkante** im Hochformat-Koordinatensystem gemessen (Referenz mit ~24 dp Gesten-Inset):

```text
┌─────────────────────────────────────┐  y = 0 dp
│  Kopfband (70,7 dp, #000000)        │  Chips auf Achse y = 42,9 dp
├─────────────────────────────────────┤
│                                     │
│  Sucher (4:3 endet 178 dp über      │  3×3-Raster + Wasserwaage + Fokus-Ring
│  Unterkante; 16:9 reicht tiefer;    │  (kein 28-dp-Clipping)
│  kein Scrim hinter SettingsSheet)   │
│                                     │
│       [ ,5  (1×)  2  5 ]            │  Zoom-Pille: Mitte 344 dp von unten
│   [Gal]     (  ●  )     [Flip]      │  Auslöser-Zeile: Mitte 241 dp von unten
│          [Foto] · Nacht · Astro     │  Modus-Karussell: Mitte 149 dp von unten
│   (⚙)      [(📷) 🎥]      (🎚)      │  Dock: Mitte 85 dp von unten
└─────────────────────────────────────┘  y = Display-Unterkante
```

### 6.0 Statusleiste (seit #63)
- **Kamera-Seite immersiv:** die Android-Statusleiste ist ausgeblendet, ein Wisch vom oberen Rand holt sie vorübergehend zurück (transient, sie legt sich über das Bild und schiebt nichts). Die Navigationsleiste bleibt unberührt. Die Einstellungs- und Filmchen-Blätter halten sie ebenfalls aus (`HideStatusBarInDialog`).
- **Kein Layout-Sprung:** der Platz oben bleibt immer reserviert, in der Höhe der Statusleiste bzw. des Kamera-Lochs (`cameraTopInsets`, liest die Insets unabhängig von der Sichtbarkeit). Das Schwarzband über dem Sucher ist damit frei für spätere Info-Chips (§6.1); Sucher, Kopfzeile und Bedienelemente sitzen genauso wie mit sichtbarer Leiste.
- **Andere Bildschirme behalten die Leiste:** Berechtigungs-Seite, Übersicht der Galerie, Filmchen-Editor, auch Export-Blatt darüber. Sie kommt beim Verlassen der Kamera-Seite zurück.
- **Bekannte Grenze:** Android zeigt die Leiste kurz selbst, wenn die Kamera startet (Datenschutz-Punkt für Kamera in Benutzung) und beim App-Start, bis die Kamera-Seite steht.

### 6.1 Kopfband (Top Bar)
- Höhe **70,7 dp**, blickdicht `#000000`; während laufender Aufnahme komplett ausgeblendet.
- **Einheitliches Chip-Maß (verbindlich für alle Chips):** weißer Kasten `#FFFFFF`, Inhalt `#000000`, Eckenradius **2 dp**, 3 dp Innenabstand, **18 × 18 dp** (`FHD` `21,3 × 16,0 dp`), vertikale Mittelachse **42,9 dp** von oben.
- **Links (Achse x 38,0 dp, 4 dp Lücke):** Modus-Chip (nur wenn aktiv, z. B. HDR/DRO, nie im Video) · Auflösungs-Chip (`12 MP`, `9 MP`, `4K`, `FHD`) · Video-Aufnahmerate (`30`, `60`, `120`, `240`, nur im Video). Kein Makro-Chip. Das `?` (Info & Hilfe, #138) sitzt rechts, siehe unten.
- **„?“ ganz rechts (#138, wie Google Kamera):** `IconButton` 48 dp, Glyphe 28 dp weiß (bei Ringlicht schwarz), vertikal mittig im Schwarzband (Höhe `cameraTopInsets`, höchstens 12 dp über den Bildschirmrand), horizontal eine Glyphenbreite links der Leisten-Spalte (Rand 8 + 28 = 36 dp), damit es den grünen Datenschutz-Punkt der Statusleiste oben rechts nicht berührt. Ist das Band niedriger als 48 dp, ragt die Touch-Fläche etwas in den Sucher; die Leiste beginnt 8 dp unter dem Band und rückt nur bei einem Band unter 40 dp so weit tiefer, dass 4 dp Abstand zum „?“ bleiben (`helpButtonTop`, `railTop`, Test: HelpButtonTest). Weg wie die Leiste während Aufnahme, Countdown und Nachtfoto. Öffnet die Seite **Info & Hilfe** (M3-Listengruppen auf `surfaceContainer`, Eckenradius `shapes.large`, neutral Schwarz-Weiß, Roboto Flex; Gruppen „Über die App“, freigeschaltet „Entwickler“). Die Kamera-Einstellungen bleiben beim Zahnrad unten.
- **Rechts (16 dp Rand, auf derselben Achse):** Zustands-Chips nur wenn aktiv/relevant — RAW (nur wenn an), GPS, Ausrichtungssperre, Textstempel, Gesichtserkennung, Auto-Ausrichten, Ton aus. Timer, Blitz, Nacht und Taschenlampe sitzen seit #125 in der Leiste (§6.5b).

### 6.2 Sucher & Sucher-Overlays
- **Sucher-Lage:** 4:3 endet **178 dp** über der Bildschirmunterkante (Bedienelemente liegen darüber); **kein** 28-dp-Eckradius-Clipping.
- **3×3-Drittelraster:** Standard **aus**, 1 dp Strichstärke, weiß 50 % (`Rail.kt`).
- **Fokus-Ring:** ⌀ **64 dp**, Kontur **1,5 dp** Signalgelb `#FEE75C`, Puls `1,15 → 1,0` (250 ms), verschwindet nach 2,6 s (ohne Eingriff). **v2 Feature 10 / PM-19, seit #112 am linken Rand (Pixel-Kamera-Stil):** vertikal übereinander am **linken** Sucher-Rand (8 dp Abstand, damit der rechte Rand für die aufklappbare Leiste frei bleibt) zwei vertikale Regler, je 48 × 136 dp Touch-Fläche mit 12 dp Abstand: **Helligkeit** oben mit weißer Spur (40 % inaktiv, 100 % aktiv ab Neutral), **Warm/Kalt** darunter mit Orange-zu-Blau-Verlauf (`#F2994A` → `#E0E0E0` → `#4A90E2`); über den Reglern erscheint bei verstellten Werten ein Reset-Pfeil (`ic_reset`). Im Dual-Modus ohne Warm/Kalt regelt Helligkeit das große Bild und weicht bei einer Blase links oben/unten in die freie Hälfte des linken Rands aus (`FocusLayout.sliderBand`). Jeweils Neutral-Strich 10 dp Weiß in der Mitte und runder weißer Daumen ⌀ 32 dp mit dunklem Symbol (Sonne / Thermometer) darin. Ring und Regler tragen einen 1,5-dp-Rand Schwarz 45 % als eine Ebene, damit sie auf Himmel oder Schnee sichtbar bleiben. Helligkeit höchstens ±2 EV (wie Google-Kamera), Warm/Kalt höchstens ±0,15 Blenden auf Rot/Blau. Oben = heller bzw. wärmer, Haptik `SegmentTick` beim Durchqueren von neutral. **Magnetische Null (#112):** innerhalb von 12 % der Seitenlänge um neutral zeigt der Regler exakt 0 (mit Haptik beim Einrasten), außerhalb wächst der Wert ab 0 stetig weiter, die Enden bleiben erreichbar. Der Ring verschwindet nach 2,6 s, die Regler bleiben 5 s stehen (jede Bewegung startet die Zeit neu) und gehen dann ganz, ohne Dimmen. Die Werte gelten weiter (siehe `docs/datenmodell.md`); **Verstellt-Hinweis** (`ADJUSTMENTS`, oben links im Sucher, 8 dp Rand, bei einer Blase oben links darunter): Chip mit Sonne/Wert bzw. Thermometer/Wert (`+1,0`, `+0,5`) und Reset-Pfeil (`ic_reset`), nur solange die Sitzung eine Verstellung nimmt (Zeitlupe/Dual: kein Warm/Kalt-Teil), Tippen setzt Helligkeit und Warm/Kalt auf neutral, auch einen Teil, den die Sitzung gerade nicht nimmt.
- **Wasserwaage `LEVEL` (`Level.kt` in `:core-ui`, #300, Optik der Alt-App):** eine Zeichnung für alle Modi, dreht mit der Gerätehaltung. Striche 1,4 dp, weiß 65 %, dunkler Rand 35 %. Eine Achse rastet bei `≤ 1°` ein und löst sich über `2,5°`: `#FEE75C` + Haptik `CONFIRM` (nicht beim bloßen Erscheinen).
  - *Linie (aufrecht):* feste, in der Mitte geteilte Linie (je 80 dp + 10 dp Ende, Lücke 4 dp) mit Mittelmarke 12 dp, darüber die kippende Horizontlinie und eine kürzere Neigungslinie (48 dp, wandert 1 dp je Grad, höchstens 30 dp). Gradzahl der Schräglage am rechten Ende (in der Alt-App neben der Mitte, dort lag die Neigungslinie darüber), springt erst ab `0,6°` Abweichung, weg über `45°`. Horizont- und Neigungslinie werden einzeln gelb, die feste Linie, wenn beide passen.
  - *Kreuz (steil, ab 68°, zurück unter 62°):* festes weißes Kreuz `12 × 12 dp`, Kreis `r = 34 dp` (1 dp, 60 % Weiß, Rand = 20° Abstand vom Lot), gelbes Kreuz wandert dorthin, wohin die Kamera kippt.
  - *Übergang:* Linie und Kreuz ziehen sich in 350 ms ineinander. Kommt die Waage nach einer Pause in der anderen Form zurück, läuft der Übergang beim Einblenden.
  - *Normale Modi (`LevelGate`, wie Google):* erscheint nach 200 ms Ruhe (unter 10°/s) nahe am Horizont (Neigung und Schräglage bis 20°) oder beim Blick nach unten. Geht erst, wenn das Handy 600 ms lang schneller als 40°/s dreht oder über 30° vom Horizont wegzeigt. Dazwischen und nach oben nie. **Fokus-Tippen** zeigt sie sofort und hält sie so lange wie Ring und Regler (5 s, jede Regler-Bewegung verlängert), auch beim Schwenken. Aus bei Aufnahme, Countdown, Nachtfoto, Astro-Ablauf, offenem Einstellungs- oder Filmchen-Blatt und während man die Blase zieht.
  - *Panorama/360° vor dem Start:* immer da, das Kreuz auch beim Blick zur Decke. In der Serie ersetzt sie die Zielführung.
- **Zielführung der Serie (`Guide`, #244):** eine Linie für beide Achsen, dreht mit dem Gerät. Sie (1,5 dp) dreht sich mit der Schräglage und wandert mit der Kippung hoch und runter (5 dp je Grad, höchstens 150 dp), bis sie zwischen zwei festen Marken (14 × 3 dp, 118 dp neben der Mitte) liegt. Gerade: Linie gelb. Auch Kippung passend: Marken gelb. Steil nach unten oder oben zieht sie sich in 350 ms zu Kreuzarmen um den Punkt des nächsten Ziels zusammen, die Marken werden zu vier Kerben am Ring. Mitte: Ring r = 28 dp mit Punkt r = 8 dp (Punkt ganz im Ring = getroffen, 4°), beim Belichten gelb gefüllt. Darunter (174 dp) eine Kapsel mit zwei Werten: Strich = Schräglage, Doppelpfeil = Rest bis zum Ziel, ganze Grad mit festen Ziffernbreiten, gelb beim Einrasten. **Bewegung:** alles gleitet (Feder ohne Überschwingen, Stiffness 600), Farben und Ein-/Ausblenden 180–250 ms, der nächste Punkt gleitet aus dem Ring heraus. In der Serie bedeutet Vibration nur „Bild ist drin, weiter“.

### 6.3 Zoom-Pille & Feinjustier-Rad (`ZoomControl`, #269)
- **Pille (Ruhezustand):** **192 × 48 dp**, Kapsel, `#B81F1F1F`, Mitte **344 dp** von unten (37 dp Abstand zum Auslöser-Ring). Aktiver Kreis ⌀ **44 dp** (`cameraAccent` `#FFFFFF` / Text `#000000`) in 48-dp-Zelle.
  - **Umsetzung v2 (`ZoomPill`, seit #63):** eine gemeinsame Kapsel statt einzelner Kästchen, je Stufe eine **48 × 48 dp** Zelle (zugleich Touch-Fläche, Breite = 48 dp × Anzahl, bei vier Stufen 192 dp; Zoomen ändert sie nie, nur eine Stufe, die die Kamera nicht kann, fehlt, `CameraUiMetrics.zoomPillWidth`). Aktive Stufe: weißer Kreis ⌀ 44 dp mit schwarzem Text und `×`, inaktive Stufen nur Text in `primaryGlyph` Weiß wie bei Google (Grau kam über hellem Sucher nur auf etwa 3:1), kein Rand; die Ziffern drehen mit dem Gerät. Text `13 sp`, Gewicht 600 (`CameraTextStyles.zoomStop`). Die Stufen und welche aktiv ist liefert wie vorher `ZoomStops`. Die Mitte liegt 344 dp von unten. Beim Öffnen und Schließen des Regler-Blatts blenden Zoom und Maßband in 250 ms auf derselben Höhe ineinander über.
  - **Stufenwechsel (#284)** Die Zielzahl trägt sofort das `×` und wird bis zu 12 % größer. Der weiße Kreis gleitet in rund 150 ms dorthin und federt leicht nach. Auch beim Überspringen von Stufen sind die Ziffern im Kreis schwarz und daneben weiß.
- **Neuaufbau des Suchers (`FrozenFrame` + `ViewfinderTransition`, #142, #238, #334, wie Google Kamera):** Alle Modus-, Linsen-, Dual- und Nacht-Wechsel laufen über denselben Übergangspfad. Das letzte Bild bleibt **scharf** stehen (Kopie in Sucher-Größe, längste Kante höchstens 1920 px, nie weichgezeichnet) und dunkelt in 250 ms weich auslaufend um 38 % ab (an der Google Kamera gemessen, Falk 2026-12-24), bei jedem Wechsel gleich, nur beim Filmen bleibt es hell. Es bleibt, bis die neue Sitzung streamt und im Sucher ein nicht-schwarzes Bild zeigt (höchstens 8 s; Blendpause max. 0,6 s, bei einer einzelnen Kamera in dunkler Szene 0,2 s (#302), danach 250 ms gleichmäßig überblenden). Ein Rebind während eines Rebinds oder Fadens behält das gehaltene Bild und setzt die Wartezeit neu; ein Bind-Fehler beendet es sofort.
- **Stillhalte-Zeichen (`HoldStillTarget`, #142, wie Google Kamera):** das ganze Nachtfoto lang mitten im Sucher (nur das Belichten braucht Ruhe, im Hellen 0,3–1,2 s, aber der Auslöser wartet bis zum Speichern): Kreis ⌀ 24 dp (1,5 dp Linie, `primaryGlyph`), Punkt ⌀ 14 dp, Maße von Google Kamera. Den Punkt bewegt das Gyroskop: Drehung seit dem Auslösen, Kreisrand bei 1,5°, höchstens 3 Radien weit. Man schwenkt ihm nach (Handy nach rechts, Punkt nach links; hoch/runter am Pixel nach Gefühl eingestellt; Frontkamera: beide Achsen andersherum, wie ihr Sucherbild). Geglättet (0,15 s), eine gehaltene Drehung läuft langsam zur Mitte zurück (4 s). Im Kreis weiß, draußen Signal-Gelb `levelerFocusSignal`. 36 dp unter der Mitte die Sekunden bis gespeichert (Schätzung wie der Ring, `titleLarge`, dreht mit), danach ohne Zahl. Gespeichert: kurzes Vibrieren.
- **Stufen:**
  - Feste vier Stufen, hinten **`0,5 · 1× · 2 · 5`**, vorn **`0,9 · 1 · 2 · 5`** (`ZoomStops`). Angeboten wird nur, was die laufende Kamera-Sitzung kann (Capability-Discovery; Zeitlupe läuft auf dem Hauptsensor: `1 · 2 · 5`). Zoomt eine Kamera unter 1× aber nicht bis 0,5× (Pixel vorne 0,896×), ist ihr weitester Wert auf 0,1 gerundet die erste Stufe. Zwischenwerte (Pinch, Rad) stehen exakt im logarithmisch nächsten Slot (`2,8×`), Tippen springt auf den Nennwert.
  - Manuelle Objektivwahl (nur im Foto): **`WW · NO · TE`** (physische Linsen nach FOV absteigend; Start `NO`; Rad gesperrt, Pinch bleibt aktiv).
  - Panorama: Direktes Linsenpaar **`0,5 · 1×`** (stufenloser Zoom aus), dieselbe `ZoomPill` (`:core-ui`) auf gleicher Höhe, mit zwei Stufen 96 × 48 dp.
  - **Obergrenze (#269, Falk 2026-12-19):** hinten **30×**, vorn **10×**, in allen Modi, nie mehr als die Kamera meldet (`CameraStateReducer.zoomLimits`). Löst „2 × längstes Objektiv“ vom 2026-12-01 ab: Das obere Ende ist rein digital und sichtbar weicher, so gewollt.
- **Feinjustier-Rad (`WheelPill`/`FineWheel`, `:core-ui`):** Seitliches Ziehen auf der Pille oder Pinch im Sucher (solange zwei Finger liegen; nicht bei offenem Regler-Blatt). Morpht in **120 ms** auf **300 × 48 dp** (40 dp Alpha-Fade an beiden Enden). Skala (`WheelScale`): Striche gleichmäßig alle **8,5 dp**, Hauptmarken **`0,5 · 1 · 2 · 5 · 10 · 30`** mit **5/5/6/5/8** Strichen Abstand, dazwischen logarithmisch (~42 dp je Verdopplung, ganze Skala 246,5 dp); sie endet, wo die Kamera endet. Hauptmarke 1,5 dp breit / 14 dp hoch mit Zahl 12 sp, Zwischenstrich 0,75 dp / 9 dp (70 % Weiß), fester weißer Mittelzeiger (2 × 18 dp + 6 dp Glow 25 % Weiß). Farben neutral. Haptik `CLOCK_TICK` je Strich, nicht während einer Aufnahme (käme in den Ton).
- **Pinch (wie Alt-App):** zählt doppelt (Fingerabstand × 1,5 gibt Zoom × 2,25). Endet er zwischen 0,9× und 1,1× und kam er auf 1× zu oder darüber hinweg, rastet er auf 1× ein (nur wo die Kamera unter 1× kann).
- **Zoom-Badge:** **28 dp** hoch, 12 dp horizontales Padding, 12 dp über dem Rad, zeigt aktuellen Wert (`4,5×`), schwarz auf Weiß, gleitet beim Öffnen nach oben, liegt außerhalb des Layouts (nichts verschiebt sich).
- **Rückkehr:** Nach Loslassen kehrt das Rad **immer** zur 4-Stufen-Pille zurück (auch über 5×); der logarithmisch nächste Slot zeigt den exakten Wert (`17×`), erneuter Tipp darauf springt auf den Nennwert zurück. Während Videoaufnahme bleibt die Zoom-Pille sichtbar.

### 6.4 Auslöser-Zeile
- Vertikale Mitte **241 dp** von unten.
- **Auslöser:** Touch-Fläche 100 dp, Außenring außen ⌀ **84 dp** `#99000000` mit 1-dp-Kontur `#33FFFFFF`.
  - Foto: Kern ⌀ **64 dp** `#FFFFFF`.
  - Video / Zeitlupe / Zeitraffer: Kern ⌀ **62 dp** `#E53935` (in Zeitlupe/Zeitraffer mit weißem 30-dp-Modus-Symbol darin, #270: Ring mit Wiedergabe-Dreieck bzw. doppeltes Dreieck, eigene Vektoren `ic_shutter_slow_motion`/`ic_shutter_time_lapse` in `:core-ui`, dreht mit). Während Aufnahme Morph auf **32 × 32 dp** (Radius 8 dp).
  - Zeichen im Kern (28 dp, dreht mit): Mond, solange das Foto als Nachtfoto läuft (#142); **während des Nachtfotos** (Ruhig halten) ein X: ein Tipp bricht ohne Speichern ab und der Sucher kommt direkt zurück (kurze Sperre gegen Doppeltipp). Sonst das Filmchen-Logo, solange Filmchen an ist (#152, Falk 2026-12-13), schwarz auf Weiß bzw. weiß auf Rot. Mond, Sterne und Modus-Symbol (#270) haben Vorrang; beim Filmen bleibt das Stopp-Quadrat frei.
- **Galerie (links) & Kamera-Wechsel (rechts):** Je **56 × 56 dp** (Galerie Squircle mit Eckradius **12 dp**, Kamera-Wechsel Kreis), Hintergrund `overlayContainer`, Zentren **±124 dp** vom Auslöser-Zentrum. Galerie mit 1-dp-Rahmen & `centerCrop`; während Videoaufnahme durch Pause-/Schnappschuss-Knöpfe ersetzt (gleiche Fläche). Ein Tipp öffnet den Betrachter (§6.9), ohne Aufnahme die Übersicht. Der Kamera-Wechsel ist in allen Modi derselbe Baustein (`LensSwitchButton`), auch im Panorama.
- **Foto beim Filmen (#195, wie Google Kamera):** Läuft eine Aufnahme in Video oder Dual-Video (auch pausiert), steht rechts statt des Kamerawechsels der Foto-Knopf: 56-dp-Knopf, darin weiße Scheibe ⌀ **40 dp** (`primary`) mit dunklem Kamera-Symbol 22 dp, grau (38 %) solange das Foto wartet (Linsenwechsel bindet, Aufnahme endet). Kein Ton, keine Haptik (beides käme in den Ton des Clips), nur das Abdunkeln des Suchers; kein Flug zum Vorschaubild (dort sitzt Pause). Der Kamerawechsel steht dann oben in der Leiste (§6.5b). Zeitlupe und Zeitraffer: Platz bleibt leer.

### 6.5 Modus-Karussell & Unterstes Dock
- **Modus-Karussell:** Mitte **149 dp** von unten, Höhe **32 dp**, waagerechtes Scrollen mit Snap-to-Center (300 ms), zwischen zwei Texten immer **42 dp** wie bei Google (nicht gleich breite Zellen, sonst zieht das längste Wort alle auseinander), **40 dp** Alpha-Fade an beiden Rändern. Nur echte, hardware-verfügbare Modi anzeigen:
  - Foto-Welt (Falk 2026-12-24, #335): `Astro` (#224, nur wo die Linse manuellen Sensor mit Langzeitbelichtung kann) · `Nacht` (#142) · **`Foto`** · `Pano & 360°` (#244, mit Rotation-Vector und bekanntem Sichtwinkel, außerhalb von Dual und Filmchen). Links steht, was mehr Licht einfängt.
  - Video-Welt: **`Video`** `· Zeitlupe · Zeitraffer`. Links von Video ist Platz für Modi, die mehr Licht einfangen (#266). Foto bzw. Video ist beim Start gewählt. Fehlt ein Modus, bleibt die Reihenfolge der übrigen gleich. Nur Aufnahme-Arten (#125): Dual ist ein Schalter in der Leiste (§6.5b), bei Dual an bleibt Foto bzw. Video markiert. Filmchen ist kein Modus, sondern ein Aufnahme-Ziel (Knopf in der Leiste, SPEC §4.2).
  - Antippen oder wischen. Beim Tippen gleitet die Pille sofort los und die Kamera wechselt gleichzeitig, beim Wischen wechselt sie beim Einrasten (#328). Der zuletzt gewählte Modus gewinnt, auch mitten im Gleiten und beim Wechsel in oder aus Panorama. Zurück geht die Pille nur, wenn die Kamera den Modus ablehnt. Jeder Tipp zählt, auch sofort nach dem letzten: Es gilt der Modus, der beim Aufsetzen unter dem Finger steht, jenseits der Enden der äußerste. Wer an einer Stelle weitertippt, geht Modus für Modus weiter (Falk 2026-12-24). Die hellgraue Pille bleibt in der Mitte. Ihre Breite folgt beim Gleiten dem Abstand zwischen den Modi und den gemessenen Textbreiten. Die Schrift ist genau innerhalb der Pille dunkel (`onSecondary` auf `secondary`), außerhalb weiß. Kein rechteckiger Tipp-Effekt. Jede Touchfläche ist 48 dp hoch. Ein einzelner Modus bleibt als mittige Beschriftung sichtbar. Während der Aufnahme bleibt der Platz frei.
- **Unterstes Dock:** Mitte **85 dp** von unten:
  - **Links:** Zahnrad im grauen Kreis (48 dp, `surfaceContainerHighest`, 16 dp zum Rand) öffnet das Einstellungs-Blatt.
  - **Mitte:** Foto/Video-Umschalter — Pille **96 × 40 dp** (zwei 48-dp-Touchziele) `#353535` (`surfaceContainerHighest`), weißer Feder-Knopf ⌀ **48 dp** (überragt Pille um 4 dp), Glyphen ~20 dp (`#1B1B1B` aktiv / `#FFFFFF` inaktiv).
  - **Rechts:** **Nacht-Pille** (`NightPill`, #142, wie Google Kamera), rechtsbündig anstelle des grauen Regler-Kreises (48 dp, 16 dp zum Rand, Umschalter immer mittig): Gleiche Form und Farben wie der Regler-Knopf (§6.5): 48 dp hoch, `surfaceContainerHighest`, weißes Symbol (`primary`), mobil 24 dp; mit Sekunden wird die Pille breiter („3 s“, `zoomStop`, Innenabstand 8 dp). Foto: nur, solange Auto-Nacht läuft (dunkel, Mond mit „A“), Tipp öffnet das Regler-Blatt auf der Nacht-Kachel (§6.7), kein direkter Moduswechsel. Modus Nacht: immer da, Mond ohne „A“, Tipp öffnet das Regler-Blatt auf der Nacht-Kachel (§6.7). Sekunden = Schätzung der Nacht-Extension (Aufnahme + Verarbeitung ohne Speichern, jede Sekunde neu gelesen, nur im Vordergrund), ohne Schätzung nur der Mond. Während des Nachtfotos weg. Im normalen Foto-Modus bei Helligkeit (auch mit Auto-Nacht an) oder ausgeschalteter Auto-Nacht öffnet das Regler-Symbol hier das Blatt (§6.7). Beim Kamera-Neuaufbau bleibt das alte Symbol gesperrt stehen, danach blenden Mond und Regler in 250 ms ineinander über. Bei Countdown bleibt der Platz frei. In Zeitlupe und Zeitraffer sitzt hier die **Stärke-Pille** (`SPEED_PILL`, #265): Modus-Symbol und aktueller Wert (`1/8×`, `5×`) in derselben Form, Tipp öffnet das Regler-Blatt auf „Geschwindigkeit“ (§6.7), keine Ziehgeste. Countdown und Aufnahme blenden sie aus; bietet die Linse nur eine Zeitlupen-Rate, fehlt sie.

### 6.5b Leiste oben rechts (`Rail`, seit #125)
Schalter, die für Foto **und** Video gelten, wie bei Snapchat (Falk 2026-12-11). Senkrecht oben rechts im Sucher (8 dp Rand unter der Statusleiste), Knöpfe ⌀ **48 dp**, 4 dp Abstand, Fläche `surfaceContainer` 72 %; an = weiß gefüllt mit dunkler Glyphe (`primary`/`onPrimary`, wie Zoom-Pille und Foto/Video-Umschalter). Zugeklappt nur Symbole, der Pfeil unten klappt auf, dann steht links neben jedem Knopf sein Name als Pille.
- **Immer sichtbar:** **Licht** (Foto hinten: Blitz, Video-Modi: Taschenlampe; vorne (Foto und Video) und Dual: Ringlicht, #123, Symbol Taschenlampe, Dauerlicht statt Blitz, die Flächen um den Sucher leuchten weiß, das Bild selbst bleibt ganz, Helligkeit voll, bei Dual dazu die Taschenlampe der hinteren Kamera, groß oder in der Blase, #302) · **Nacht automatisch** (nur Foto, Symbol Mond mit „A“, #142: Nacht nur, wenn es dunkel ist; ob Nacht gerade läuft, zeigt der Mond im Auslöser) · **Dual** · **Filmchen** (in der App „Project“, Symbol Stapel: vorn die neueste Aufnahme, dahinter die früheren, Falk 2026-12-26; Inhalt `FilmchenButton`, Clip-Zahl als Badge; nach dem Auslösen fliegt das Vorschaubild hierher, wenn die Aufnahme ins Filmchen ging; **Filmchen-Kapsel**, #356, gleiche Hülle wie beim Timer, nur Symbole, von links: „…“ = Karte, Plus = neu, Stapel = an mit dem letzten (nur, wenn es eins gibt), am Platz des Knopfs durchgestrichener Stapel = aus; das Gewählte weiß gefüllt, links daneben eine Pille mit Name und Clip-Zahl, höchstens 150 dp. Der Tipp schaltet gleich ein. Zu nach der Wahl, Tipp in den Sucher, Auslöser, Zurück oder 4 s. Timer- und Filmchen-Kapsel nie zugleich offen. Testkennungen `FILMCHEN_MORE`, `FILMCHEN_NEW`, `FILMCHEN_ON`, `FILMCHEN_OFF`) · **Timer** (#136; Foto und Video, ein gemeinsamer Wert, #180): aus hinter dem Pfeil (aufgeklappt normales Timer-Symbol), gesetzt auch zugeklappt sichtbar über dem Pfeil. Gesetzt: weiß gefüllt, darin eine gefüllte Stoppuhr mit der Sekundenzahl (Ziffern `primary`, fett, wirken ausgestanzt). Tippen: der Knopf wird nach links zur Kapsel (`overlayContainer`, 4 dp Rand und Abstand, ragt um den Rand über, damit nichts rutscht) mit Stoppuhren `3 · 5 · 10` (Google-Kamera-Stil) und ganz rechts, am Platz des Knopfs, der durchgestrichenen Stoppuhr = Aus; der aktuelle Wert ist weiß gefüllt, Tippen wählt und schließt. Die Stoppuhr ist in jedem Zustand 24 dp. Testkennungen `TIMER`, in der Kapsel `TIMER_3`, `TIMER_5`, `TIMER_10`, `TIMER_0`. · **Pause-Timer** (#197, nur in der Video-Pause, direkt unter der Lampe, nicht hinter dem Pfeil): gleiche Kapsel und Stoppuhr wie der Timer, eigener Wert, nicht gespeichert. Testkennungen `PAUSE_TIMER`, `PAUSE_TIMER_3` usw.
- **Hinter dem Pfeil:** **Timer**, solange aus · **Raster** (Drittel-Linien, weiß 50 %, gespeichert). Beim Tippen auf den Pfeil öffnet die Leiste in 150 ms und schließt in 120 ms. Bei Aufnahme und Countdown bleiben es 250 ms. Timer und Raster blenden an ihrem Platz ein und aus, nur der Pfeil gleitet über sie hinweg an seine neue Stelle (`RailFold`, Falk 2026-12-19). Die Leiste scrollt nur, wenn sie nicht passt; sonst schneidet nichts die Namens-Pillen ab.
- Licht und Nacht sind **ein** Wunsch (`CaptureSettings.light`): Blitz an schaltet Nacht aus und umgekehrt, sichtbar an beiden Knöpfen. Die Taschenlampe bleibt flüchtig.
- Während Aufnahme, Countdown und Nacht-Foto bleibt nur die Taschenlampe, alles andere verschwindet. Beim Filmen (Video, Dual-Video, auch pausiert) sitzt darüber der **Kamerawechsel** (#195, wie Snapchat; `RECORDING_LENS_SWITCH`, gleicher Knopf wie die Leiste, Symbol wie unten), in der Pause darunter der Pause-Timer: Reihenfolge Kamerawechsel, Licht, Pause-Timer. Zeitlupe und Zeitraffer wechseln beim Filmen nicht, dort fehlt er.
- **Gesperrt (grau, #160):** Was ein Modus ausschließt, obwohl seine Welt es hat, bleibt **an seinem Platz** und wird grau (38 %, `LOCKED_ALPHA`): Dual-Foto: Nacht automatisch; Modus Nacht und Astro: Licht und Dual; Panorama und 360°: Licht und Dual (Tabelle §6.5a „grau“). Kein Umsortieren, die Knöpfe gleiten nicht (Falk 2026-12-16: fester Platz ist ruhiger; bei vielen grauen Knöpfen neu entscheiden). Ein Tipp zeigt 3 s links statt der Namens-Pille eine helle Pille (`onSurface`, Text `surface`, höchstens 220 dp breit, blendet in 250 ms, nimmt keine Höhe ein, ein zweiter Tipp startet die 3 s neu) mit dem Grund: „Nacht automatisch geht nicht mit Dual.“, „Blitz/Ringlicht geht nicht im Modus Nacht.“, „Dual geht nicht im Modus Nacht.“ (in Astro „… im Modus Astro.“), „… geht bei geführten Serien nicht.“. Grau nur, wo die Linse es im Nachbar-Modus könnte; was die andere Welt nicht hat (Nacht automatisch in Video) bleibt weg. Testkennung `<NAME>_LOCKED`.
- **Countdown (#159, #180):** Der Auslöser zeigt ein Kreuz (28 dp wie Mond und Filmchen-Zeichen, schwarz im Foto, weiß auf dem roten Video-Auslöser), ein Tipp bricht ohne Foto bzw. ohne Aufnahme ab. Am Ende löst das Foto aus oder die Aufnahme startet. Läuft schon eine Aufnahme, wirkt der Timer nicht: der Stopp ist sofort. **Pause-Timer (#197):** In der Pause startet „Weiter“ bei gesetztem Pause-Timer denselben Countdown (Zahl, Ring, Kreuz weiß auf dem roten Stopp); Kreuz oder „Weiter“ brechen zurück in die Pause ab (der Wert bleibt), Stoppen braucht danach einen zweiten Tipp. Am Ende läuft die Aufnahme weiter und der Pause-Timer steht wieder auf Aus, ebenso nach dem Stopp. Was die Aufnahme ausgeblendet hat, bleibt im Countdown weg (nichts kommt blass zurück). Ein Ring (`primary`, 4 dp wie beim Nachtfoto) läuft in der Timer-Zeit um den Auslöser voll. Die Bedienelemente folgen §7 „Kommen und Gehen“.

### 6.5a Bedien-Landkarte (verbindlich, seit 2026-11-30)
Die eine Stelle, die festlegt, welcher Modus zu welcher Welt (Foto/Video-Umschalter) gehört und welches Bedienelement wo erscheinen darf. Quelle im Code: `ControlMap` in `:app-v2`; ein JVM-Test hält diese Tabelle und den Code gleich, ein zweiter prüft sie gegen die Kamera-Regeln (z. B. Warm/Kalt nur wo die Sitzung es erlaubt). Die Oberfläche zeigt höchstens, was hier steht; die Kamera kann weiter einschränken (Capability-Discovery, im Nacht-Foto kein Warm/Kalt). **Ein neues Feature ändert zuerst diese Tabelle**, dann den Code.

**Geführte Serien (#244)** verwenden den Foto-Modusstreifen und das Dock. Panorama und 360° sind in der Moduswahl ein Eintrag, „Pano & 360°“ (#335). Was davon läuft, steht rechts im Dock in der **Pano-Pille** (`PANO_PILL`, Form und Farben der Nacht-Pille, Symbol und Wort). Ein Tipp öffnet das Regler-Blatt mit zwei Kacheln, „Panorama“ und „360°“ (`PANO_KIND`); ein Tipp darauf wechselt sofort, das Blatt bleibt offen und schließt wie in Foto (Griff, Tipp auf leere Fläche, Zurück). Beim Auslösen gehen Pille und Blatt. Die Wahl bleibt, bis die App beendet wird; danach wieder Panorama. In der Kopfzeile steht nichts davon (Falk 2026-12-24). Die Kamera bindet separat mit 4:3. Vor dem Start gibt es nur feste Linsenstufen (kein Pinch), Licht und Dual bleiben grau. Links liegt das Vorschaubild, rechts der Kamerawechsel (auch per Doppeltipp auf den Sucher), bei 360° bleibt der Platz leer (fertige Kugeln zeigt die Galerie, Falk 2026-12-25). Bei der Aufnahme weichen Leiste, Stufen und Moduswahl der Führung. Nach dem ersten Bild stehen beim Panorama zwei Zielpunkte bereit (links/rechts oder oben/unten), einer an jedem Ende des Aufgenommenen. Der entferntere ist blass. Ein getroffener Punkt ist Signalgelb `#FEE75C`. Abbruch links oder Android-Zurück verwirft die Serie. Das Stopp-Viereck speichert auch einen ausreichend langen Teilschwenk. Für eine Kugel sind alle Ziele nötig. Das Zusammenfügen zeigt ein Ring über dem Vorschaubild, überall wo es steht, und eine Benachrichtigung mit „Anhalten“. Ein liegengebliebenes Panorama bietet die Hinweiskarte mit „Nochmal“ und „Verwerfen“ an.

<!-- control-map:start -->
| Bedienelement | Ort | Astro (Foto) `ASTRO` | Nacht (Foto) `NIGHT` | Foto (Foto) `PHOTO` | Dual (Foto) `DUAL_PHOTO` | Panorama (Foto) `PANORAMA` | 360° (Foto) `SPHERE` | Video (Video) `VIDEO` | Dual (Video) `DUAL_VIDEO` | Zeitlupe (Video) `SLOW_MOTION` | Zeitraffer (Video) `TIME_LAPSE` |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Ziel und Fortschritt `GUIDE` | Sucher | – | – | – | – | ✓ | ✓ | – | – | – | – |
| Wasserwaage `LEVEL` | Sucher | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Feste Linsenstufen `PANO_LENS` | über dem Auslöser | – | – | – | – | ✓ | ✓ | – | – | – | – |
| Serie abbrechen `PANO_CANCEL` | Auslöser-Zeile | – | – | – | – | ✓ | ✓ | – | – | – | – |
| Pano-Pille `PANO_PILL` | Dock rechts | – | – | – | – | ✓ | ✓ | – | – | – | – |
| Panorama oder 360° `PANO_KIND` | Regler-Blatt | – | – | – | – | ✓ | ✓ | – | – | – | – |
| Info & Hilfe `HELP` | Schwarzband oben | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Stärke-Pille `SPEED_PILL` | Dock rechts | – | – | – | – | – | – | – | – | ✓ | ✓ |
| Hinweis „Kein Ton“ `MIC_HINT` | Kopfzeile | – | – | – | – | – | – | ✓ | ✓ | – | – |
| Helligkeit `BRIGHTNESS` | am Fokus-Ring | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Warm/Kalt `WARMTH` | am Fokus-Ring | – | – | ✓ | – | – | – | ✓ | – | – | ✓ |
| Verstellt-Hinweis `ADJUSTMENTS` | Kopfzeile | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Zoom-Pille mit Rad `ZOOM` | über dem Auslöser | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Nacht-Pille `NIGHT_PILL` | Dock rechts | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Nacht-Stufen `NIGHT_SETTING` | über dem Auslöser | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Regler öffnen `PRO` | Dock rechts | – | – | ✓ | – | – | – | – | – | – | – |
| Helligkeit `PRO_BRIGHTNESS` | Regler-Blatt | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Weißabgleich `PRO_WARMTH` | Regler-Blatt | grau | grau | ✓ | – | – | – | – | – | – | – |
| Fokus `PRO_FOCUS` | Regler-Blatt | grau | grau | grau | – | – | – | – | – | – | – |
| ISO `PRO_ISO` | Regler-Blatt | grau | grau | grau | – | – | – | – | – | – | – |
| Verschlusszeit `PRO_SHUTTER` | Regler-Blatt | grau | grau | grau | – | – | – | – | – | – | – |
| Alle zurücksetzen `PRO_RESET` | Regler-Blatt | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Maßband `PRO_RULER` | über dem Auslöser | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Nacht `PRO_NIGHT` | Regler-Blatt | ✓ | ✓ | ✓ | – | – | – | – | – | – | – |
| Geschwindigkeit `PRO_SPEED` | Regler-Blatt | – | – | – | – | – | – | – | – | ✓ | ✓ |
| Geschwindigkeit-Stufen `SPEED_SETTING` | über dem Auslöser | – | – | – | – | – | – | – | – | ✓ | ✓ |
| Kamera wechseln `LENS_SWITCH` | Auslöser-Zeile | ✓ | ✓ | ✓ | ✓ | ✓ | – | ✓ | ✓ | ✓ | ✓ |
| Foto beim Filmen `VIDEO_PHOTO` | Auslöser-Zeile | – | – | – | – | – | – | ✓ | ✓ | – | – |
| Pause `PAUSE` | Auslöser-Zeile | – | – | – | – | – | – | ✓ | ✓ | – | – |
| Einstellungen `SETTINGS` | Dock links | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | – | ✓ |
| Kamera wechseln beim Filmen `RECORDING_LENS_SWITCH` | Leiste oben rechts | – | – | – | – | – | – | ✓ | ✓ | – | – |
| Licht `LIGHT` | Leiste oben rechts | grau | grau | ✓ | ✓ | grau | grau | ✓ | ✓ | ✓ | ✓ |
| Nacht `NIGHT` | Leiste oben rechts | – | – | ✓ | grau | – | – | – | – | – | – |
| Dual `DUAL` | Leiste oben rechts | grau | grau | ✓ | ✓ | grau | grau | ✓ | ✓ | ✓ | ✓ |
| Filmchen `FILMCHEN` | Leiste oben rechts | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Pause-Timer `PAUSE_TIMER` | Leiste oben rechts | – | – | – | – | – | – | ✓ | ✓ | – | – |
| Timer `TIMER` | Leiste, aufgeklappt | – | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Raster `GRID` | Leiste, aufgeklappt | ✓ | ✓ | ✓ | ✓ | – | – | ✓ | ✓ | ✓ | ✓ |
| Seitenverhältnis `PHOTO_ASPECT` | Einstellungs-Blatt | ✓ | ✓ | ✓ | ✓ | – | – | – | – | – | – |
| Foto-Auflösung `PHOTO_RESOLUTION` | Einstellungs-Blatt | – | – | ✓ | – | – | – | – | – | – | – |
| Video-Auflösung `VIDEO_QUALITY` | Einstellungs-Blatt | – | – | – | – | – | – | ✓ | – | – | ✓ |
| Blasen-Griff `BUBBLE_SIZE` | an der Blase | – | – | – | ✓ | – | – | – | ✓ | – | – |
| Blasen-Look `BUBBLE_LOOK` | an der Blase | – | – | – | ✓ | – | – | – | ✓ | – | – |
| Blasen-Looks im Durchschalten `BUBBLE_LOOKS` | Einstellungs-Blatt | – | – | – | ✓ | – | – | – | ✓ | – | – |
| Blasen-Randfarbe `BUBBLE_BORDER` | Einstellungs-Blatt | – | – | – | ✓ | – | – | – | ✓ | – | – |

| Filmchen-Editor | Ort | Sichtbar |
|---|---|---|
| Stabilisieren `EDITOR_STABILIZE` | Werkzeugleiste | An/aus für das gewählte Video; blass bei Foto oder ohne Auswahl |
<!-- control-map:end -->

Ein Knopf wie „Ganz zeigen“: an = hinterlegtes Symbol. Ist das Bild einmal berechnet, wechseln Bild und Knopf im selben Moment, auch beim Abspielen und ohne Lücke im Ton (#291). Solange das Bild berechnet wird, läuft ein Ladering um das Symbol und einer mitten auf dem Video (Original bleibt sichtbar und spielbar). Beim Einschalten steht 5 s ein Schild unten auf dem Video: dauert etwas, Rand wird leicht beschnitten, und nur bei Clips über 1080p, dass der Film 1080p bekommt. Kein Schild, wenn das Bild schon fertig ist, keine Rückfrage, kein Hinweis im Export-Blatt (Falk 2026-12-23).

### 6.6 Einstellungs-Blatt (`SettingsSheet`)
Optik nach der Google-Kamera wie in der Alt-App (Falk 2026-12-25, #271; Vorlagen `design-reference/pixel-sheet-*.png`), eigener Code.
- **Öffnen:** Zahnrad links im Dock. Kein Abdunkeln, der Sucher bleibt hell. Schließen per Tipp daneben, Zurück oder Ziehen.
- **Fläche:** `ModalBottomSheet`, Füllung `#EB000000`, obere Ecken 24 dp, Ziehgriff `36 × 4 dp` (`#919191`). Höhe nach Inhalt.
- **Kopf:** „Fotoeinstellungen“ bzw. „Videoeinstellungen“ (`headlineSmall`, 24 sp). Kein „…“-Knopf.
- **Reiter „Allgemein | Pro“:** nur wenn beide Zeilen haben (heute Modus Foto). 44 dp hoch, 2 dp Lücke, aktiv weiße Pille (Radius 22 dp), sonst `#1F1F1F` (Radius 12 dp). Beim Öffnen immer „Allgemein“.
- **Zeilen:** mindestens 56 dp, links Label (14 sp, `#E2E2E2`) und Wert (18 sp, weiß), rechts Knöpfe 40 dp in 48-dp-Tippfläche: aktiv weißer Kreis mit schwarzem Zeichen, sonst `#1F1F1F`-Quadrat (Radius 12 dp). Die Zeichen drehen mit dem Gerät wie im Dock.
- **Inhalte:**
  - *Foto → Allgemein:* **Seitenverhältnis** (`4:3 · 16:9`).
  - *Foto → Pro:* **Auflösung** (#225): größte Größe der Kamera und, wo es sie gibt, eine deutlich kleinere (höchstens drei Viertel der Fläche, mindestens 6 MP). Am Pixel 9 Pro hinten 4:3 `12 · 8 MP`, sonst ein Wert; 50 MP gibt die Kamera-Schnittstelle fremden Apps nicht. Wirkt nur auf das normale Foto; in der Auto-Nacht im Dunkeln grau mit „Bei Nacht wählt die Kamera“.
  - *Video:* **Auflösung** (`FHD · 4K` nach Capability), ohne Reiter.
  - *Dual (Foto und Video, #70):* **Looks beim Durchschalten** (fünf Knöpfe in Blasenform, mindestens einer bleibt an; bei nur einem entfallen die Pfeile an der Blase) und **Randfarbe** (`Weiß · Blau · Grün · Violett`, live auch beim Filmen).
  - *Später in dieselbe Optik:* Bildrate (#226), Objektivwahl (#227), Stabilisierung (#228).

### 6.7 Regler-Blatt (#216, Geschwindigkeit #265)
- **Öffnen** durch Tippen oder Hochziehen am Reglerknopf rechts im Dock. Die Nacht-Pille hat keine Ziehgeste. Die oberen Ecken sind mit 24 dp abgerundet. Eine 1 dp feine weiße Linie mit 15 % Deckkraft folgt nur der Oberkante und den beiden Rundungen. Das schwarze Blatt gleitet von unten über Dock und Moduswahl (125 + 48 dp) und beim Schließen wieder nach unten. Der Auslöser bleibt stehen. Bei großer Schrift und hoher Systemnavigation reservieren beide Zustände vorab denselben Mehrbedarf. Miniatur, Auslöser, Kameratausch und Pinch-Zoom bleiben bedienbar. Ein normales Foto lässt das Blatt offen. Ein Kamera-Neuaufbau (Helligkeitswechsel von Auto-Nacht, Linsenwechsel) hält es offen; Countdown, Aufnahme, Nachtfoto und Modi ohne Blatt (Video, Dual) schließen es. In Zeitlupe und Zeitraffer öffnet es die Stärke-Pille.
- **Sucher** mit vollbreiter Info-Zeile auf `overlayContainer`. Bei der ersten Messung gleitet sie von der oberen Sucherkante herunter und beim Schließen wieder hinauf. Die Leiste folgt darunter. Die Vorschau liefert bis zu viermal pro Sekunde Brennweite, Blende, AF bzw. Fokusdistanz, Zeit und ISO. „A“ steht für Belichtungsautomatik. Fehlende Angaben entfallen. Die Nacht-Sitzung (Modus Nacht, Auto-Nacht im Dunkeln) liefert keine Bildwerte; dort steht „Nacht · Werte stellt die Kamera selbst ein“, damit die Zeile bei offenem Blatt stehen bleibt. Tipp ins Bild fokussiert mit Ring. Randregler und Verstellt-Chip erscheinen nur bei geschlossenem Blatt.
- **Kacheln** unter dem Griff horizontal scrollbar, Symbolfläche 56 × 56 dp mit 16 dp Radius, aktiv weiß mit dunklem Symbol, darunter Label. Helligkeit und Weißabgleich verwenden dieselben Werte wie die Randregler. Fokus, ISO und Verschlusszeit stehen auf 38 % mit „Kommt bald“. Fehlende Gerätefähigkeiten erklärt ein eigener Hinweis.
- **Maßband** statt Zoom-Pille, 288 × 48 dp, Striche alle 8 dp, jeder vierte lang, Mittelstrich 4 × 16 dp. Ziehen mit magnetischer Null, −/+ für einzelne Schritte. Helligkeit steht als `+0,3 EV`, Weißabgleich als `+50 %`, neutral als `0`, Minus als „−“: überall gleich, auch in TalkBack (`exposureText`/`warmthText`). Der Verstellt-Hinweis zeigt nur Symbol und Richtung (`+` oder `−`), damit er mit weiteren Reglern klein bleibt (Falk 2026-12-25). Die 48 dp hohe Wert-Pille darüber wächst seitlich um den Einzel-Reset. Zwischen Wert und Pfeil liegt nur der Innenabstand der 48-dp-Tippfläche.
- **Gesamt-Reset** nur bei verstellten Werten. Der rote Kreis bleibt links über der Kachelreihe. Erst ein zweiter Tipp auf „Alle zurücksetzen?“ stellt beide Werte auf neutral. Das Blatt bleibt offen, der Zoom bleibt gleich. Nach 3 s oder bei Berührung außerhalb klappt die Bestätigung zu.
- **Nacht-Kachel und Stufen-Pille (#218, Falk 2026-12-19):** Im Foto-Modus erscheint links neben „Helligkeit“ die Kachel „Nacht“ (weiß mit Mond), sobald Auto-Nacht an ist – auch im Hellen; mit ausgeschalteter Auto-Nacht ist das Blatt wie immer ohne Nacht-Kachel. Die Kachel öffnet über dem Auslöser (statt Maßband) die Info-Pille („Bis 3 s“ bei Auto, „Bis 6 s“ bei Max, `NIGHT_SETTING_INFO`) und die Pille **Aus · Auto · Max · Astro** (`NIGHT_SETTING`, im Look der Zoom-Pille). Ziehen wechselt beim Überschreiten der Zellgrenzen die aktive Zelle mit Haptik-Tick, die Pille bleibt starr; **Astro** ist wie die anderen Zellen per Tipp und Ziehen wählbar (#224). **Auto** = Foto mit Auto-Nacht (nur im Dunkeln Nacht); **Max** = Modus Nacht (auch über die Modus-Leiste), **Astro** = Modus Astro (#224, auch in der Modus-Leiste), **Aus** = Auto-Nacht aus und zurück zu Foto. Auto/Max aus dem Modus Nacht führen zurück zu Foto (Auto stellt den Auto-Nacht-Schalter an). Im Modus Astro ist Astro gewählt; Aus/Auto/Max führen daraus zurück zu Foto bzw. Nacht. Der Info-Streifen („Bis 3 s“/„Bis 6 s“) erscheint nur bei Auto und Max, blendet weich ein und aus. **Stufenwechsel (#288):** Der aktive 44-dp-Kreis gleitet mit derselben Feder wie die Zoom-Stufe (0,81 / 780) zur gewählten Zelle, die weiße Schrift wird nur dort im Kreis schwarz (Difference-Blend, auch zwischen zwei Zellen). Die Kachel bleibt während des offenen Blatts stehen, auch wenn Auto-Nacht ausgeschaltet wird, und verschwindet erst beim nächsten Öffnen. Im Modus Nacht zeigt das Blatt außerdem Helligkeit (bedienbar), Maßband und Reset; Weißabgleich steht grau mit „Im Nachtmodus nicht verfügbar“ (im Modus Astro „Im Astro-Modus nicht verfügbar“; die Nacht-Extension regelt den Weißabgleich selbst), die übrigen Kacheln wie im Foto „Kommt bald“. Die Nacht-Pille im Dock öffnet per Tipp das Blatt auf der Nacht-Kachel (ohne Moduswechsel, keine Ziehgeste).
- **Geschwindigkeit (#265):** In Zeitlupe und Zeitraffer hat das Blatt nur die Kachel „Geschwindigkeit“ (`PRO_SPEED`). Über dem Auslöser stehen statt der Zoom-Pille die Stufen (`SPEED_SETTING`, gleiche Auswahl-Pille `ChoicePill` wie Nacht, Tipp oder Ziehen): Zeitlupe die gemeldeten Raten, stärkste links (`1/8× · 1/4×`), Zeitraffer `5× · 10× · 30× · 120×`. Das Blatt bleibt beim Stufenwechsel offen. Ohne Info-Zeile und Reset; Randregler und Verstellt-Hinweis bleiben deshalb auch bei offenem Blatt sichtbar. Steht oben etwas (Aufnahme-Uhr, „Kein Ton“), gleitet der Verstellt-Hinweis in allen Modi eine Zeile tiefer. Feinrad und Länge folgen mit #217/#219.
- **Ziehen** am Griff (36 × 3 dp, Touchhöhe 48 dp) oder über den Kacheln bewegt das Blatt direkt mit dem Finger. Auch unterhalb der Schwelle und am unteren Ende bleibt es am Finger, bis dieser loslässt. Beim Loslassen entscheidet die Position, bei einem schnellen Wisch die Richtung: oben geht es zurück nach oben, unten fährt es nach unten. Die Kachelreihe scrollt weiterhin horizontal. Android-Zurück oder ein Tipp auf leere schwarze Fläche außerhalb des Bildes schließen das Blatt ebenfalls. Keine Schließen-Taste.

### 6.8 Astro-Modus (#224)
- **Einstieg:** Nacht-Einstell-Pille (Astro) oder Modus-Leiste `Astro`; Symbol im Auslöser im Leerlauf sind die Sterne, die Nacht-Pille im Dock zeigt sie ebenfalls. Fokus steht fest auf Unendlich (0 Dioptrien, AF aus), kein Sucher-Fokus-Tipp, kein Blitz, kein Dual, kein Warm/Kalt; Zoom und Auslöser bleiben bis zum Start wie gewohnt.
- **Ablauf:** Auslöser tippen blendet alle übrigen Bedienelemente weich aus (fester Platz bleibt unten reserviert, nichts springt). Solange das Gyroskop/der Beschleunigungssensor Bewegung meldet, steht mittig der Hinweis „Handy ablegen / hinstellen“ und der Auslöser zeigt ein X (Abbruch). Nach ~0,6 s Ruhe startet ein 3-Sekunden-Countdown als sehr große weiße Zahl (~224 sp) mittig und ohne Kreis/Container: jede Zahl poppt klein herein und wächst an ihren Platz, während die vorige schnell (140 ms) ausblendet und nur kurz nachwächst; ein fester 360-dp-Rahmen ohne Clipping verhindert abgeschnittene Ränder beim Skalieren; pro Sekunde ein Ton über `ToneGenerator` (im Lautlos-/Vibrier-Modus oder bei stummer Medienlautstärke bleibt er stumm). Bewegung während des Countdowns springt zurück in den Wartezustand; das X bricht jederzeit ohne Speichern ab.
- **Belichtung:** Nach dem Countdown misst die eigene Camera2-Session den ersten Auto-Belichtungs-Frame und plant die Gesamtdauer aus der mittleren Luminanz (dunkler = länger, mindestens 10 s, höchstens 4 min, `ASTRO_MAX_DURATION_MS`). Die Dauer folgt einer am Pixel 9 Pro kalibrierten Kurve (`10 s × (32 / mittlere Luminanz)²`, geklemmt auf 10–240 s): beleuchteter Raum (Luma ~45–78) bleibt bei 10 s, ein dunkler Tisch/abgedecktes Objektiv (Luma ~4,4) erreicht die 4 Minuten. Die 4-Minuten-Obergrenze ist eine Produktentscheidung wie bei Google (Rauschgewinn wächst nur mit √Zeit, Wärme/Akku/Drift steigen mit); `AstroSession` loggt `Astro plan: luma=… total=…ms` für weitere Messreihen. Belichtet wird in manuellen Frames (AE aus, feste ISO/Belichtungszeit, AF aus, Fokus ∞), die fortlaufend als Mittelwert gestapelt werden; die Kamera-Threads und das Stacking laufen abseits des Hauptthreads. Oben mittig läuft der große Timer groß und ohne Container (Restzeit als `m:ss`, z. B. `3:59`, tabellarisch, Roboto Flex Light, 176 dp, auf schmalen Suchern kleiner, unabhängig von der Systemschrift, 82 % Weiß) und zählt von der geplanten Gesamtdauer auf `0:00` herunter; außen am Auslöser der echte Fortschrittsring (gefüllt nach `elapsed / planned`, nie endlos). Der Sucher zeigt statt Live-Bild das zuletzt fertiggestellte Stack-Frame als progressive Vorschau.
- **X → Stopp-Viereck:** Bis zum ersten fertigen Stack-Frame zeigt der Auslöser das X (Abbruch ohne Speichern). Sobald ein Frame im Kasten ist, morpht er zum abgerundeten Stopp-Viereck (vorzeitig beenden und bisheriges Ergebnis speichern). Beim manuellen Stopp werden die letzten ~1,5 s aus dem Stack entfernt, damit das Aufheben des Handys das Bild nicht verdirbt (mindestens ein Frame bleibt).
- **Hinweise über dem Auslöser:** Im Platz der Zoom-Pille (Zoom ist während des Ablaufs weg) wechseln bei Ruhe und laufender Belichtung kurze Tipps als einfacher weißer Text ohne Hintergrundbox: 5 s sichtbar, 2 s Pause, dann der nächste; Ein- und Ausblenden dauern je 700 ms (`ASTRO_TIP_FADE_MS`). Die Sprüche kommen aus gewichteten Pools (`AstroTipPicker`, `R.array.astro_tips_*`): 50 % informativ/atmosphärisch, 35 % Humor/Meta, 12 % Fakten, 3 % seltene Easter Eggs (Alien, Glitch, UFO, 404, 42 %, …); innerhalb einer Session wiederholt sich nichts. In den Zeitfenstern Start (≤ 15 %), Mitte (40–65 %) und Endspurt (≥ 85 %) kommen passende Phasen-Sprüche dazu. Jede Kategorie hat eine eigene Einblendbewegung (Fakt schiebt von rechts, Atmosphäre skaliert langsam, Humor federt, Easter Egg „glitcht“), nicht jede ist ein nüchterner Fade. Erkennt der Bewegungssensor einen echten Wackler, erscheint stattdessen ein weiß-rotes Wackel-Symbol (`ic_astro_shake`, `videoAccent`) mit „Wackler erkannt – ruhig halten“. Der Auslöser selbst trägt kein Warn-Icon.
- **Ende:** Automatisch bei erreichter Plandauer oder per Stopp-Viereck wird der Mittelwert als aufrechtes JPEG in `Pictures/<Album>` (bzw. ins aktive Filmchen) gespeichert und erscheint im Vorschaubild. Hat der Sensor während der Belichtung einen echten Wackler außerhalb des Aufhebe-Puffers gesehen, folgt einmalig der Hinweis „Gespeichert · Wackler erkannt“ (`MessageKind.ASTRO_SHAKE`). Danach kommt der Live-Sucher zurück.

---

### 6.9 Galerie (#117)

- **Betrachter:** Aufnahme randlos auf Schwarz. Oben Zurück, Tag und Uhrzeit, ⋮ („In anderer App öffnen“); unten Übersicht · Teilen · Bearbeiten (öffnet eine andere App) · Löschen. Ein Filmchen-Clip öffnet stattdessen den Editor mit der Linie an diesem Clip. Beide Leisten auf einem Verlauf nach Schwarz (75 %), Symbole weiß, Tippflächen mindestens 48 dp.
- **Gesten:** seitlich wischen = nächste Aufnahme, nach unten ab 110 dp oder Zurück = verlassen, Tipp = Bedienung und Systemleisten aus und ein, Doppeltipp und zwei Finger = Zoom (nur Fotos, scharf nachgeladen). Beim Abspielen geht die Bedienung nach 3 s, mit TalkBack bleibt sie.
- **Video:** startet erst auf Tipp (Knopf 64 dp in der Mitte), Schieber mit Zeiten über den Aktionen. **360°-Bild und Panorama:** flach, in der Mitte nur das Symbol (Knopf wie bei Videos, er liegt auf dem Bild und wandert beim Wischen mit), gesprochen „360° ansehen“ bzw. „Interaktiv ansehen“. Ein schneller Wisch dreht mit Schwung weiter, eine Berührung hält an. Dort startet ein Panorama bildschirmfüllend, Herauszoomen zeigt es ganz mit schwarzem Rand.
- **Löschen:** im Betrachter oder für eine Auswahl, ohne Rückfrage in den Papierkorb des Handys (30 Tage). Die nächste ältere Aufnahme rückt nach, nach der letzten kommt die Übersicht. Meldung unten rund 10 s mit „Rückgängig“, das führt zur Aufnahme zurück. Ein zweiter Tipp zählt erst nach 0,5 s, ein Doppeltipp löscht nur eine. Zeigt ein Filmchen die Aufnahme, sagt die Meldung es. Dateien im Ordner eines Filmchens lassen sich hier nicht löschen.
- **Übersicht:** nur Hochformat, zwei Reiter. „Übersicht“ öffnet immer „Fotos & Videos“; „Filmchen“ ist die Filmchen-Liste. Zurück aus dem Editor (Pfeil und Geste) führt immer in die Galerie: in den Reiter, aus dem er geöffnet wurde, von der Kamera aus zu „Fotos & Videos“. „Fotos & Videos“: Kacheln quadratisch nach Tagen („Heute“, „Gestern“, Datum). Videos tragen die Länge, Panorama und 360° ihr Symbol. Zurück aus dem Betrachter landet auf der zuletzt gesehenen Kachel.
- **Papierkorb:** ⋮ in „Fotos & Videos“ › „Papierkorb“ (im Reiter „Filmchen“ fehlt das ⋮, die Filmchen haben ihren eigenen). Gleiche Kacheln und Auswahl, gruppiert nach „Noch 29 Tage“, zuletzt Gelöschtes zuerst. Unter dem Titel ein Satz: Das Handy löscht nach 30 Tagen, Filmchen liegen im anderen Reiter. Tipp öffnet den Betrachter mit nur zwei Aktionen: Zurückholen und Endgültig löschen (keine 360°-Ansicht, kein ⋮). Endgültig löschen fragt immer nach, mit Anzahl und Lücken in Filmchen. „Papierkorb leeren“ gibt es nicht, „Alle auswählen“ reicht.
- **Auswahl** („Fotos & Videos“ und Papierkorb): Kachel gedrückt halten wählt sie (Haptik `LongPress`), Finger liegen lassen und ziehen wählt alles bis dorthin, zurückziehen nimmt es wieder weg. Ab 72 dp vor dem Rand scrollt das Raster weiter, zum Rand hin schneller. Halten auf einem Tag wählt den ganzen Tag. Solange etwas gewählt ist: Tipp auf Kachel oder Tag wählt an und ab, Kreis 24 dp mit Haken (Kachel oben links, Tag rechts), gewählte Kachel 10 dp eingerückt (80 ms). Oben X, Anzahl, „Alle auswählen“ in der Höhe des Titels, unten Teilen (höchstens 500) und Löschen; die Reiter sind blass und gesperrt, nichts verrutscht unter dem Finger. Ende: Zurück, X, Löschen oder nichts mehr gewählt; nach dem Teilen bleibt sie. Ein Halten, das ein rollendes Raster stoppt, wählt nichts. Die Meldung nach dem Löschen nennt Anzahl und Lücken in Filmchen, „Rückgängig“ holt alle zurück und scrollt hin.

## 7. Gesten, Animationen & Haptik

| Bereich | Verbindliche Regel |
|---|---|
| **Gesten** | **Pinch** → zoomt und zeigt das Zoom-Rad (§6.3; bei offenem Regler-Blatt ohne Rad) · **Doppeltipp Sucher** → Kamera wechseln (Feature 8 / Issue #11) · **Tippen Sucher** → Fokus-Ring (+ Feature 10 Regler). |
| **Erlaubte Animationen** | 1. Auslöser-Tap-Feder (`scale 0.92`, Stiffness 300, Dämpfung 0,58) + Foto/Video-Aufnahme-Morph · 2. Glyphen-Drehung (300 ms, `cubic-bezier(0.2, 0, 0, 1)`) · 3. Zoom- und Nacht-Stufen (Feder 0,81 / 780), Zoom-Pille ↔ Rad (120 ms mit paralleler Überblendung) · 4. Einstellungs-Blatt Gleiten (250 ms auf / 200 ms zu) · 5. Modus-Karussell-Snap (300 ms) & Umschalter-Knopf-Feder. 6. Aufnahme-Flug des Vorschaubilds in den Filmchen-Knopf bzw. die Galerie-Vorschau (`CaptureFlight.kt`, SPEC §4.2). 7. Pfeile im Kamerawechsel-Knopf: je Wechsel eine halbe Umdrehung in Pfeilrichtung (gegen den Uhrzeiger), bis sie sich gegenseitig ersetzen (Feder 1 / 150, rund 400 ms ohne Nachschwingen, #297, Falk 2026-12-23), Kreis dahinter `overlayContainer` wie die Zoom-Pille, Symbol 36 dp (Leiste beim Filmen 32 dp), damit man das Drehen sieht. |
| **Linsen-Anzeige** (#297, Falk 2026-12-23) | Beim Kamerawechsel (Knopf, Doppeltipp, Agent) steht sofort oben mittig im Sucher, wohin es geht (unter Aufnahme-Uhr, Mikro-Hinweis oder Info-Balken, falls dort etwas steht): Person (vorne) oder Landschaft (hinten), nur das weiße Symbol mit engem Schatten, ohne Box und Wort (28 dp; TalkBack liest „Vorne“/„Hinten“). Das abgedunkelte Standbild (§7 „Neuaufbau des Suchers“) hält es auch auf Weiß lesbar, beim Filmen nur der Schatten. Jeder weitere Tipp tauscht das Symbol sofort. Es kommt und geht ohne Blende und ist weg, bevor das neue Bild durchkommt, ohne Mindestzeit. Dual: die Kamera im großen Bild; beim Filmen tauscht Dual ohne Wartezeit, darum ohne Symbol. Nur gezeichnet, Tipps gehen hindurch (`LensCue.kt`, darum kein `FadeAway`). Nicht in geführten Serien. |
| **Kommen und Gehen** (verbindlich, Falk 2026-12-16, #159) | Nichts springt: jedes Bedienelement blendet in **250 ms** ein, aus oder ab (`Presence.kt`, `FADE_MS`). **Blass** (30 %, gesperrt, TalkBack überspringt): feste Knöpfe der unteren Leiste (Moduswahl, Vorschaubild, Kamera-Wechsel, Zahnrad, Foto/Video) während eines **kurzen Wartens, das von selbst endet** (Countdown, Nachtfoto): man sieht, was gleich wiederkommt. **Weg** (ausblenden, unten bleibt der Platz): dieselben Knöpfe während einer **Aufnahme** (dauert, Sucher frei, die Dual-Blase bleibt darunter ziehbar) und alles, was **über dem Sucher schwebt** (Leiste, „?“, Zoom-Pille, Mikro-Hinweis, Nacht- und Stärke-Pille, Anpassungs-Abzeichen, Countdown-Zahl, Ruhig-halten-Ziel). Neue Modi und Knöpfe nutzen `Presence` (fester Platz) bzw. `FadeAway` (schwebend), nie ein nacktes `if`. Ausnahme: die Ringe auf dem Auslöser (Countdown, Astro, Clip abschließen) kommen und gehen sofort, `FadeAway` würde beim Ausblenden Tipps auf den Auslöser schlucken. **Grau** (38 %, `LOCKED_ALPHA`, #160) ist kein Blass: ein Knopf der Leiste, den der Modus ausschließt, bleibt antippbar, TalkBack liest „nicht verfügbar“, der Tipp erklärt (§6.5b). Wechselt ein Knopf zwischen an/aus und grau, ändert sich nur die Deckkraft (250 ms), sein Platz bleibt. **Gleiten** (Falk 2026-12-16): Geht ein Knopf der Leiste ganz (Moduswechsel, Aufnahme), schließt sich seine Lücke in denselben 250 ms, die Knöpfe darunter gleiten nach (`FadeAway(slide = …)`, Kurve wie Material „emphasized decelerate“); der Pfeil dreht sich, die Namen gleiten aus dem Knopf. Ausnahme Pfeil auf/zu (#284) mit 150 ms beim Öffnen und 120 ms beim Schließen für Pfeil, Beschriftungen und Fächer. Timer und Raster bleiben stehen und blenden nur, der Pfeil gleitet darüber (§6.5b). An/aus (Füllung) folgt dem Finger in **80 ms** (`TAP_MS`, Falk 2026-12-23: Knöpfe reagieren sofort, die Kamera zieht nach), ein Symbolwechsel (Blitz zu Taschenlampe) blendet in 250 ms über. |
| **Haptik** | **`CONFIRM`** bei jedem Auslösen (Foto/Video/Panorama) sowie beim Einrasten von Horizont/Fadenkreuz · **`CLOCK_TICK`** bei Zoom-Stufen, Ruler-Strichen und Karussell-Snap. **Während aktiver Videoaufnahme keine Zoom-Haptik** (Mikrofon-Schutz). |

---

## 8. Referenzbilder (`docs/design-reference/`)

Nur 4 wesentliche Pixel-Referenzbilder bleiben aktiv im Repo (alle älteren App-Screenshots und Einzel-Notizen liegen in [`docs/archive/design-reference/`](archive/design-reference/)):

- [`pixel-original-hochformat.png`](design-reference/pixel-original-hochformat.png) — Hauptansicht Hochformat (Kopfband, Sucher, Zoom-Pille, Auslöser, Karussell, Dock)
- [`pixel-original-querformat.png`](design-reference/pixel-original-querformat.png) — Hauptansicht Querformat (Drehmodell-Referenz)
- [`pixel-sheet-allgemein-hochformat.png`](design-reference/pixel-sheet-allgemein-hochformat.png) — Einstellungs-Blatt Reiter „Allgemein“
- [`pixel-sheet-pro-hochformat.png`](design-reference/pixel-sheet-pro-hochformat.png) — Einstellungs-Blatt Reiter „Pro“
