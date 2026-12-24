# Design- & Sprach-Audit (2026-12-24)

**Stand:** `master` @ `3e5eea972` (nach [#305](https://github.com/falkloewert/camera-app/pull/305)); Datei-/Zeilenbezüge nachgezogen auf `e4af6b47f` (nach [#311](https://github.com/falkloewert/camera-app/pull/311)) und für `CameraScreen.kt` auf [#312](https://github.com/falkloewert/camera-app/pull/312) (`8804aff`, beim Nachziehen noch offen, siehe Tabelle unten). **Umfang:** Oberfläche von `:app-v2`, `:core-ui`, `:feature-filmchen`, `:feature-panorama360`, deutsche Texte aller vier Module.
**Methode:** Code gelesen und gegen [DESIGN-SYSTEM.md](DESIGN-SYSTEM.md) geprüft, Kontraste gerechnet. **Nicht** am Gerät, im Emulator oder mit TalkBack ausprobiert; davon abhängige Punkte tragen „zu prüfen“. Der Bericht ändert keinen Code.
**Bezug:** [#262](https://github.com/falkloewert/camera-app/issues/262) (Aufräumen), [#161](https://github.com/falkloewert/camera-app/issues/161) (Grautöne).

**`CameraScreen.kt` nach der Aufteilung (#312).** Die Befunde nennen die neuen Orte. Solange #312 nicht gemergt ist, gelten die alten Zeilen:

| alt: `CameraScreen.kt` | neu (#312) |
|---|---|
| `:192` | `FrozenFrame.kt:37` |
| `:1039`, `:1050`, `:1170`, `:1210` | `CameraScreen.kt:490`, `:501`, `:621`, `:661` |
| `:1414-1433` | `CameraControls.kt:217-236` |
| `:1458`, `:1461`, `:1464` | `CameraControls.kt:261`, `:264`, `:267` |
| `:1470-1482` | `CameraControls.kt:273-285` |
| `:1731` | `CameraHints.kt:39` |
| `:1793`, `:1800` | `WorldSwitch.kt:62`, `:69` |
| `:1950`, `:1971` | `ShutterSideButtons.kt:52`, `:73` |
| `:2018-2019` | `ShutterSideButtons.kt:120-121` |
| `:2130-2131` | `CameraHints.kt:66-67` |

## 1. Gesamtbild: 🟡 gute Basis, der Filmchen-Editor hinkt hinterher

| Bereich | Ampel | Kurz |
|---|---|---|
| 1 Tokens | 🟡 | Kamera gut, Filmchen und Panorama mit vielen festen Werten |
| 2 M3 dunkel, Schwarz-Weiß | 🟢 | sauber; ein Kontrast zu niedrig |
| 3 Zahlenformat | 🟡 | Zoom vorbildlich, Tempo im Editor falsch (`0.5x`) |
| 4 Kommen und Gehen | 🟡 | Kamera meist richtig, Editor und Panorama springen |
| 5 Grautöne und Flächen | 🟡 | „An“-Weiß uneinheitlich, viele eigene Schwarz-Schleier |
| 6 Wiederverwendung | 🟡 | gute Bausteine, aber `Presence` ist nur in `:app-v2` nutzbar |
| 7 Sprache | 🟡 | klar und durchgehend Du; Tippfehler, falsche Begründung in Astro |
| 8 Barrierefreiheit | 🔴 | Zeitleiste ohne TalkBack-Zugang, Export-Häkchen ohne Zustand |

P1 = bald beheben, P2 = bei Gelegenheit. P0 (Absturz, Datenverlust) gab es nicht.

**Stärken**
- Vollständiges, festes Schwarz-Weiß-Schema ohne DayNight/DynamicColor (`CameraBrandColors.kt`, `CameraAppTheme.kt:10`), Kontrast der Rollenpaare per Test (`CameraUiTokensTest.kt:51`).
- `ZoomFormatter` mit Komma, `×` und Tests; `ControlMap` hält Code und Tabelle §6.5a per Test gleich.
- `Presence`/`FadeAway`/`Locked` sperren Tipps und TalkBack gleich mit; Zoom- und Nacht-Pille teilen sich `PillSelection`.
- TalkBack an vielen Stellen mitgedacht: Aktionen der Dual-Blase (`DualBubble.kt:225`), Wertansage am Maßband (`ProPanel.kt:339-344`), Schalter in der Hilfe (`HelpScreen.kt:252`).
- Deutsche und englische Textschlüssel sind in allen vier Modulen deckungsgleich.

## 2. Befunde

Dateinamen sind im Repo eindeutig. „app/filmchen/panorama `de:`“ = `values-de/strings.xml` des Moduls. **S** = sichtbar, **U** = am Bildschirm unsichtbar.

### Barrierefreiheit
| | Beleg | Befund | Vorschlag |
|---|---|---|---|
| P1 S | `EditorTimeline.kt:109`, `:256-262`, `:336-356` | Stücke und Griffe reagieren nur auf Gesten, ohne Namen, Auswahl oder Aktion. Mit TalkBack lässt sich kein Stück wählen oder kürzen. Griff nur 18 dp breit (`:431`) | Je Stück Beschreibung, `selected`, Aktionen „Anfang/Ende kürzen“; Griff-Tippfläche breiter |
| P1 U | `ExportSheet.kt:237`, `:247` | Häkchen-Zeilen nur `clickable`, TalkBack nennt weder Rolle noch Zustand, auch beim Löschen der Clips | `toggleable(role = Checkbox)` |
| P1 U | `ExportSheet.kt:370-379`, `FilmchenButton.kt:290-297` | Auswahlzeilen mit Radioknopf ohne Rolle und „ausgewählt“ | `selectable(role = RadioButton)` |
| P1 U | `EditorToolbar.kt:194-202`, `EditorControls.kt:158-165` | Blasse Werkzeuge melden nicht „nicht verfügbar“, keine Knopf-Rolle; Wiederhol-Knopf ohne `disabled()` | `stateDescription` wie `Rail.kt:363`, `Role.Button`, `disabled()` |
| P1 U | `AstroUi.kt:271-274` | Restzeit ist Live-Region und ändert sich jede Sekunde: bis zu 4 Minuten Daueransage | Live-Region weg, Text „noch 3 Minuten 59 Sekunden“ |
| P2 U | `ViewfinderOverlays.kt:452-459` | Randregler ohne lesbaren Wert; sie blenden nach 5 s aus (`:98`, mit TalkBack zu prüfen) | `stateDescription` wie `ProPanel.kt:341` |
| P2 U | `Rail.kt:453-457`, `NightSettingPill.kt:156-163` | Timer-Wahl ohne „ausgewählt“ (40-dp-Ziele), Nacht-Stufen ohne Rolle | `selected` + `RadioButton` wie `ZoomPill.kt:132` |
| P2 U | `PanoramaScreen.kt:289`, `SphereViewer.kt:78` | Panorama-Hinweise werden nicht angesagt, Kugelansicht ohne Namen | `liveRegion`, Beschreibung |
| P2 S | `EditorTimeline.kt:272` | 9 sp `outline` auf `surfaceContainerHighest`: Kontrast 3,9:1 (nötig 4,5:1) | `onSurfaceVariant` (7,2:1), mind. 11 sp |

### Zahlenformat
| | Beleg | Befund | Vorschlag |
|---|---|---|---|
| P1 S | `FilmchenEdit.kt:121-124` → `TempoScale.kt:203,284,302`, `EditorToolbar.kt:165`; filmchen `de:113` | Tempo zeigt „0.5x“ und „1x“ statt „0,5×“ und „1×“ | Text aus `:core-media` nach `FilmchenLabels.tempo`. **Nicht** `ZoomFormatter` nehmen: er rundet 0,75 auf 0,8. §3 um „Tempo unter 1: bis zwei Stellen“ ergänzen |
| P2 S | `CameraHints.kt:66-67`, `ProPanel.kt:298,300` | Derselbe Wert zweimal anders: Helligkeit `+0,3` / `+0,33 EV`, Weißabgleich `+0,5` / `+50 %`. Minus als „-“, im Knopf „−“ (`ProPanel.kt:336`) | Ein gemeinsamer Helfer, eine Stelle, „−“ |
| P2 S | `FilmchenLabels.kt:51,55` | Komma fest eingebaut, auch auf Englisch | Trennzeichen aus der Locale ([#214](https://github.com/falkloewert/camera-app/issues/214)) |

### Sprache
| | Beleg | Befund | Vorschlag |
|---|---|---|---|
| P1 S | `Rail.kt:326-330`, `ProPanel.kt:235`; `ControlMap.kt:201,203` | In **Astro** lautet der Grund „geht nicht im Modus Nacht“ bzw. „Im Nachtmodus nicht verfügbar“ | Modusnamen einsetzen: „… geht nicht im Modus Astro.“; bei Auto-Nacht in Foto bleibt der Nacht-Grund (Weißabgleich ist dort ebenfalls gesperrt, `ProPanel.kt:208,231`) |
| P1 S | filmchen `de:107` | Tippfehler „kein tempo“ | „Fotos haben kein Tempo, stell ihre Standzeit ein“ |
| P1 U | app `de:159-162`, `CameraHints.kt:39`, `CameraViewModel.kt:527` | TalkBack sagt „Foto in 3 Sekunden“ auch vor Video und beim Weiterfilmen | „Noch 3 Sekunden, Auslöser tippen bricht ab“ |
| P2 U | app `de:44` | „Astro startet in 1 Sekunden“ | `plurals` |
| P2 S | app `de:217`, `:218` | Hilfe: Übersicht ohne Astro, Panorama, 360°; Text ohne Panorama und 360° | ergänzen |
| P2 S | app `de:124` / panorama `de:12`; filmchen `de:27` / panorama `de:4`; app `de:9` / filmchen `de:21,32,33,185,187,198` / panorama `de:36` | „Ruhig halten“/„Stillhalten“, „Abbrechen“/„Abbruch“, „Erneut versuchen“/„nochmal versuchen“/„Nochmal“ | Überall „Ruhig halten“, „Abbrechen“, „Erneut versuchen“; „Nochmal“ für eine neue Aufnahme darf bleiben |
| P2 S | filmchen `de:93,154,155` / app `de:45`; panorama `de:24` / app `de:239`; app `de:93`, `:118` | Striche „—“/„–“, „…“ mit und ohne Leerzeichen, „Pro Tipp“, „Fun Fact“ | „–“, „ …“, „Profi-Tipp“, „Übrigens“ |
| P2 S | app `de:73`, `:90` | Sprüche nennen fest 4 Minuten, geplant werden 10 s bis 4 min (§6.8) | zeitneutral formulieren |

### Kommen und Gehen (§7)
| | Beleg | Befund | Vorschlag |
|---|---|---|---|
| P1 S | `FilmchenEditorScreen.kt:424`, `:432-490`, `EditorPreview.kt:131` | Foto-Zeile, Werkzeug-/Tempo-Leiste und Hinweis springen; ändert sich die Höhe, springt auch die Vorschau | `FadeAway`/`AnimatedContent`, feste Leistenhöhe |
| P2 S | `PanoramaScreen.kt:320-324`, `:333-339` | Abbruch, Vorschaubild, Kamerawechsel springen; Zeiten nachgebaut (`:267,275,310`) | gemeinsame Helfer |
| P2 S | `CameraScreen.kt:490`, `:501`, `:621`, `:661`, `CameraControls.kt:261`, `:264`, `:267`; `ViewfinderOverlays.kt:380` | Astro-Bild und -Zeit, Fehlerkarte, Blasen-Knöpfe, Ringe, Reset-Pfeil mit nacktem `if`/`let` | `FadeAway`, sofern nicht bewusst (Ringe zu prüfen) |

Ursache in den Feature-Modulen: `Presence.kt` ist `internal` in `:app-v2`.

### Tokens, Flächen, Bausteine
| | Beleg | Befund | Vorschlag |
|---|---|---|---|
| P1 S | `Rail.kt:347`, `:454` / `FilmchenButton.kt:124` / `WorldSwitch.kt:69` | „An“ ist in derselben Leiste mal `#E2E2E2`, mal `#FFFFFF`; §6.5b sagt weiß | überall `primary`/`onPrimary` |
| P1 S | `GuidedCamera.kt:51-54` / `CameraControls.kt:273-285` | Kamerawechsel sieht im Panorama anders aus (deckend grau, kleines Symbol, keine Drehung). Pause und Foto beim Filmen ebenfalls deckend (`ShutterSideButtons.kt:52`, `:73`) | gleicher Baustein mit `overlayContainer` |
| P2 S | u. a. `PanoramaScreen.kt:285`, `:495`, `SphereViewer.kt:88`, `EditorPreview.kt:127`, `:140`, `:156` | Hinweisflächen mit 45, 55, 60, 70, 72 % Schwarz statt `overlayContainer` | zwei Stufen festlegen, Vergleichsbild für Falk ([#161](https://github.com/falkloewert/camera-app/issues/161)) |
| P2 S | `AstroUi.kt:248-260` | Große Astro-Ziffern ohne `fontFamily`, also Systemschrift statt Roboto Flex (§3) | Schrift setzen, Breite bei großer Schrift prüfen |
| P2 U | `EditorTimeline.kt:414`, `EditorControls.kt:94`, `ViewfinderOverlays.kt:109`, `CameraControls.kt:217-236` | Feste Farben, die exakt einem Token entsprechen | Token einsetzen, gleicher Farbwert |
| P2 U | `AstroUi.kt:161`, `EditorPreview.kt:140`, `EditorSheets.kt:112`, `FilmchenListScreen.kt:371`, `EditorTimeline.kt:289`, `:299` | Ecken 16/12/8/4 dp von Hand | `MaterialTheme.shapes`, gleiche Radien |
| P2 U | `Presence.kt:59`, `ShutterButton.kt:74`, `FilmchenButton.kt:289`, `EditorTopBar.kt:99`, `EditorControls.kt:160`, `EditorToolbar.kt:200` | 38 % sechsmal einzeln | ein Token in `:core-ui` |
| P2 U | `Level.kt:237-241` / `PanoramaScreen.kt:360-372`; `PanoramaScreen.kt:264` | Bewegungshelfer doppelt, `100.dp` statt `ShutterTouchTargetSize` | teilen; Farbe von `signal` weicht ab (65 % / 100 % Weiß), nur `glide` zusammenlegen |
| P2 U | filmchen `strings.xml:81,132,136,137` (de und en) | Vier ungenutzte Texte | löschen |

Zum Ausmaß: `CameraSpacing` kommt in keinem Feature-Modul vor. Abstände nur ersetzen, wo der Wert exakt passt.

### Doku weicht vom Code ab (alle P2 U)
Mit U6 ([#313](https://github.com/falkloewert/camera-app/pull/313)) behoben; die Zeilen in `DESIGN-SYSTEM.md` beziehen sich auf `3e5eea972`.

| Stelle in DESIGN-SYSTEM.md | Code |
|---|---|
| §6.4 (Z. 175-176): Auslöser 86/74 dp | 84/64 dp (`CameraUiMetrics.kt:32-33`) |
| §6.4 (Z. 179), §2.1 (Z. 29): Galerie `#99000000`, 2-dp-Rahmen | `overlayContainer`, 1 dp (`ShutterSideButtons.kt:120-121`) |
| Z. 161: Standbild blendet 250 ms aus | 150 ms (`FrozenFrame.kt:37`) |
| Z. 279: Astro „grau, Kommt bald“, widerspricht demselben Absatz | wählbar (`NightSettingPill.kt:43`) |
| Z. 38, 189: Umschalter `#333333` | `#353535` (`surfaceContainerHighest`, `WorldSwitch.kt:62`) |
| §6.5b (Z. 198): gesperrt nur in Dual und Nacht | auch in Astro (`ControlMap.kt:201`) |

Veraltete Kommentare: `FilmchenButton.kt:100` (Knopf sitzt heute in der Leiste). Die zwei KDocs hintereinander im Editor sind durch #311 getrennt (`EditorClipBars.kt:30`, `EditorPreview.kt:152`).

## 3. Fix-Pakete

Umfang = grob geänderte Zeilen. Jede Spur gehört **einem** Worker, die Pakete einer Spur laufen nacheinander. Die Datei-Ownership steht je Paket in der Tabelle; `test-camera-app.md` wird von mehreren Spuren gebraucht (S1, S2, S5) und die jeweiligen Änderungen werden vor dem Commit abgestimmt. `DESIGN-SYSTEM.md` gehört nur der Doku-Spur.

### Unsichtbar (kein Pixel ändert sich)
| Paket | Spur | Inhalt | Dateien | Umfang |
|---|---|---|---|---|
| **U1** zuerst | Kamera | `Presence.kt` nach `:core-ui` (öffentlich), 38-%-Token, `glide` öffentlich | `Presence.kt`, `ShutterButton.kt`, `Level.kt`, Importe in den nutzenden `:app-v2`-Dateien (nach #312 etwa 13 statt 9) | ~60 + Umzug |
| **U2** | Filmchen | Tokens, Ecken, 38 %, tote Texte, KDoc | `EditorTimeline.kt`, `EditorControls.kt`, `EditorPreview.kt`, `EditorSheets.kt`, `EditorTopBar.kt`, `EditorToolbar.kt`, `FilmchenButton.kt`, `FilmchenListScreen.kt`, filmchen `strings.xml` | ~50 |
| **U3** | Filmchen | TalkBack: Häkchen, Auswahl, Werkzeuge | `ExportSheet.kt`, `FilmchenButton.kt`, `EditorToolbar.kt`, `EditorControls.kt` | ~40 |
| **U4** | Kamera | Tokens; TalkBack: Astro-Zeit, Randregler, Timer-Wahl, Nacht-Stufen, Countdown-Texte | `CameraControls.kt`, `CameraHints.kt`, `AstroUi.kt`, `ViewfinderOverlays.kt`, `Rail.kt`, `NightSettingPill.kt`, app `strings.xml` | ~80 |
| **U5** | Panorama | Zeiten und `glide` aus U1, `100.dp`, Hinweis ansagen, Kugel benennen | `PanoramaScreen.kt`, `SphereViewer.kt`, panorama `strings.xml` | ~30 |
| **U6** | Doku | Abweichungen aus Abschnitt 2 | `DESIGN-SYSTEM.md` | ~15 |

U3 sowie die TalkBack-Teile von U4 und U5 ändern nichts am Bild, wohl aber die Ansagen. Sie sind App-Verhalten (TalkBack), werden vor dem Mergen mit TalkBack angehört und bleiben zur Abnahme offen, statt still gemergt zu werden.

### Sichtbar (nur Review-PR für Falk, nicht mergen)
| Paket | Spur | Inhalt | Dateien | Umfang |
|---|---|---|---|---|
| **S1** | Filmchen | Tempo „0,5×“, Tippfehler, Wortwahl, Striche | `FilmchenEdit.kt`, `FilmchenLabels.kt`, `TempoScale.kt`, `EditorToolbar.kt`, filmchen `strings.xml`, `FilmchenEditTest.kt:221-228`, `TempoScaleTest.kt:16`, `test-camera-app.md` (Abschnitt „Filmchen-Tempo“) | ~60 |
| **S2** | Kamera | Grund in Astro, Hilfe, Sprüche, einheitliche Reglerwerte | `Rail.kt`, `ProPanel.kt`, `CameraHints.kt`, app `strings.xml` | ~60 |
| **S3** | Kamera | „An“-Weiß, Kamerawechsel im Panorama, Pause/Foto, Astro-Schrift, Einblenden | `Rail.kt`, `CameraScreen.kt`, `CameraControls.kt`, `ShutterSideButtons.kt`, `WorldSwitch.kt`, `GuidedCamera.kt`, `AstroUi.kt`, `ViewfinderOverlays.kt` | ~90 |
| **S4** | Filmchen | Zeitleiste für TalkBack, Griffe, kleine Schrift, Leisten ohne Sprung | `EditorTimeline.kt`, `FilmchenEditorScreen.kt`, `EditorControls.kt`, `EditorToolbar.kt`, `EditorPreview.kt` | ~200 |
| **S5** | Panorama | Einblenden, Hinweisfläche, Wortwahl | `PanoramaScreen.kt`, `SphereViewer.kt`, panorama `strings.xml` | ~50 |

**Reihenfolge**
- Filmchen: U2 → U3 → S1 → S4 · Kamera: U1 → U4 → S2 → S3 · Panorama: U5 → S5 · Doku: U6 jederzeit.
- U2 und U5 brauchen das gemergte U1. Danach laufen Filmchen, Kamera und Panorama parallel. `DESIGN-SYSTEM.md` ändert nur die Doku-Spur; S1 bis S3 melden ihr nötige Textänderungen.
- [#243](https://github.com/falkloewert/camera-app/pull/243) und [#245](https://github.com/falkloewert/camera-app/pull/245) ändern ebenfalls `CameraScreen.kt` (nach #312 aufgeteilt), app `strings.xml` und `DESIGN-SYSTEM.md`, dazu `ProPanel.kt` bzw. `Rail.kt`: Kamera- und Doku-Spur mit ihnen abstimmen.
- Das Zerlegen der großen Dateien (#262, PR 2) nicht gleichzeitig mit Kamera- oder Filmchen-Spur (Filmchen-Editor mit #311 gemergt, `CameraScreen.kt` mit #312 noch offen).

**Offen für Falk (bei S3/S5):** reines Weiß oder `#E2E2E2` für „An“, und wie viele Schwarz-Stufen über dem Bild bleiben (#161). Empfehlung: reines Weiß, weil Doku und Zoom-Pille es schon so halten.
