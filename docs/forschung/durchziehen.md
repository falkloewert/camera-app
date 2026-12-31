# Durchziehen: freier Schwenk als Schlitzbild

Stand 2026-12-27 · Issue [#268](https://github.com/falkloewert/camera-app/issues/268) · Code im Branch [`feat/268-durchziehen-versuch`](https://github.com/falkloewert/camera-app/tree/feat/268-durchziehen-versuch) (nicht in `master`, bitte nicht löschen)

> **English summary.** We prototyped a free-form "sweep" capture on a Pixel 9 Pro: move the phone any way you like and a slit-scan picture grows live on screen. Frame-to-frame image motion drives it, not rotation, so lifting the phone straight up works too. About 30 frames/s of 8 MP JPEGs plus a live 768×1024 mosaic run on the device in plain Kotlin. Key lessons: image motion alone makes the picture roll after loops (63° after two in simulation), gravity fixes that; sensor noise looks like motion unless a move must fit clearly better than standing still; a classic feature-matching stitcher does not scale to dense frames.

## Kurzfassung

**Idee (Falk):** Kein sauberes Panorama, sondern ein künstlerisches Werkzeug: Handy frei bewegen, auch gerade hoch, näher ran, weiter weg oder in Schlangenlinien, und dabei Menschen und Dinge verzerren. Es soll nicht so abgehackt aussehen wie bei Apple und jede Bewegung aufnehmen, nicht nur Drehungen.

**Ergebnis:** Das geht. Eine Test-App nimmt am Pixel 9 Pro rund 27 Fotos/s mit 8 MP auf und zeigt das wachsende Bild live. Falks Eindruck nach den ersten Aufnahmen: „schon sehr gut“.

**Die fünf wichtigsten Erkenntnisse**
1. **Bildbewegung zählen, nicht Drehwinkel.** Damit funktionieren Hochheben, Gehen und Drehen gleich.
2. **Schmale Streifen statt Fotos zusammenkleben.** Unser Panorama-Stitcher ist für wenige Fotos gebaut und bei 91 Bildern nicht nach einer Minute fertig.
3. **Schwerkraft muss „oben“ festhalten.** Allein aus den Bildern verdreht sich das Ergebnis nach Bögen, obwohl niemand das Handy dreht.
4. **Rauschen sieht aus wie Bewegung.** Ohne Gegenprobe nimmt die App im Dunkeln und beim Stillhalten endlos auf.
5. **Ohne Live-Vorschau kann man den Modus nicht beurteilen.** Blind aufgenommen konnte Falk nicht sagen, was schön wird.

## Gerät und Software

- Google Pixel 9 Pro, Android 17 (API 37), Hauptkamera hinten, über Camera2 (nicht CameraX), eigene Test-App nur im Debug-Build.
- Brennweite 2971 px bei 4080 px Breite, also etwa 55° × 69° im 4:3-Bild. Rolling Shutter 9,7 ms. Kamera und Bewegungssensor laufen auf derselben Uhr (`SENSOR_INFO_TIMESTAMP_SOURCE = REALTIME`).
- Während der Aufnahme fest: Belichtung, ISO, Weißabgleich, Schärfe. Optische und elektronische Stabilisierung aus, sie würden das Bild gegen den Sensor verschieben.
- Belichtung höchstens 4 ms, ISO dafür bis 3200; erst wenn das nicht reicht, bis 1/60 s.

## So arbeitet der Versuch

Drei Kamera-Ausgaben gleichzeitig: Sucher, JPEG 3264×2448 (wird gespeichert) und YUV 1024×768 (für die Live-Vorschau).

1. **Umwandeln:** Das kleine Kamerabild wird aufrecht gedreht, in Farbe (768×1024) und in Grau (109×146).
2. **Bewegung messen** (`SweepMotion.kt`): grobe Suche über ±20 % der Bildbreite auf halber Größe, dann Ausgleichsrechnung für Verschiebung, Drehung und Größe. Gemessen wird nur die Bildmitte, denn dort steht der Schlitz.
3. **Bewegt sich das Handy?** (`MoveGate`) Los geht es, wenn der Blick 1,5 % der Bildbreite vom letzten Bild weg ist. Dann zählt jeder Schritt ab 0,25 %, bis der Blick 0,4 s lang innerhalb von 1,5 % bleibt. Zittern addiert sich so nicht auf.
4. **Drehung an die Schwerkraft binden** (`SweepTracker`): je Bild 30 % des Fehlers ausgleichen. Zeigt die Linse fast senkrecht nach unten oder oben, gibt es kein „oben“; dort zählt nur das Bild.
5. **Malen** (`SweepPainter.kt`): Der Schlitz steht quer zur Bewegungsrichtung in der Bildmitte. Alles vor ihm wird mit dem neuesten Bild übermalt, alles hinter ihm bleibt stehen. Neues liegt immer oben. Die Fläche wächst mit; ab 20 MP oder 8000 px Kantenlänge halbiert sich die Auflösung.

## Was wir versucht haben

| Versuch | Ergebnis |
|---|---|
| Vorhandener Rust-Stitcher mit dichten Bildern | Zu langsam und Geisterbilder an nahen Pfosten, siehe Messwerte |
| Neuer Stitcher-Modus `Free`: Mitte aller Blickrichtungen als Bildmitte, dann beste Drehung | Geometrie stimmt (Tests), hilft aber nur bei reinem Drehen auf der Stelle. Für das künstliche Verziehen nicht nötig |
| Schlitzbild am Rechner (`scripts/sweep-trial/drift.py`), mit gerechneten Zwischenbildern | 91 Bilder in 6,9 s. Schwenk und gerades Hochheben ergeben ein zusammenhängendes Bild. Enge Kurven brechen innen. Der Nutzen der Zwischenbilder war am künstlichen Material kaum sichtbar, an echten Aufnahmen ist er **nicht geprüft** |
| Aufnahme ohne Vorschau, die auch im Stillstand Bilder macht | Verworfen: kein Gefühl für das Ergebnis |
| Live-Vorschau in Kotlin am Handy | Funktioniert, siehe unten |

Nicht gemacht, obwohl im Issue geplant: der Vergleich derselben echten Aufnahme mit 1°, 2,5°, 5° und 10° Abstand. Falks neue Richtung (Bewegung statt Winkel, möglichst viele Bilder) hat die Frage verschoben. Ebenfalls nicht verglichen: Nähte per Minimalschnitt gegen reine Streifen.

## Messwerte

### Wie schnell liefert die Kamera? (Handy lag still, dunkel, je 2–3 s)

| Größe | Weg | Bilder/s | Bemerkung |
|---|---|---:|---|
| 1920×1440, 2560×1920 | YUV oder Kamera-JPEG | 30 | kein Bild verloren |
| **3264×2448 (8 MP)** | **Kamera-JPEG** | **30** | etwa 1 ms Rechenzeit je Bild, gewählt |
| 4080×3072 (12 MP) | YUV, selbst komprimiert | 30 | 115–170 ms Rechenzeit je Bild auf 4–6 Kernen |
| 4080×3072 (12 MP) | Kamera-JPEG | 19 | zu langsam |

Mit Vorschau und in der Hand kamen 26–28 Bilder/s an, 1,2–2,8 MB je Foto, also rund 30–80 MB je Sekunde Aufnahme.

### Stitcher mit dichten Bildern (künstliches Zimmer, 1224×1632, PC mit 16 Kernen)

| Fotos | 10 | 19 | 31 | 91 |
|---|---:|---:|---:|---|
| Zeit | 20 s | 53 s | 75 s | nach 60 s abgebrochen |

### Live-Vorschau: Weg von zu langsam zu flüssig

Zeit je Bild am Pixel; bei 30 Bildern/s stehen 33 ms zur Verfügung. Die Läufe hatten unterschiedliche Bewegung und Nebenlast (Spotify, zweite Test-App), sie zeigen also eine Tendenz und keinen genauen Vergleich.

| Fassung | Kamerabild umwandeln | Bewegung messen | Gesamt live |
|---|---:|---:|---:|
| Erste Fassung | – | – | 36 ms |
| Nur auf vier Kerne verteilt | rund 40 ms (errechnet) | 16 ms | 57–76 ms, **schlechter** |
| Blockweise gelesen (32 Zeilen), jeder zweite Punkt | 14 ms | – | 37 ms |
| Suche beginnt am erwarteten Ort, großes Bild parallel gemalt | 14 ms | 3–5 ms | **25 ms** |

Lehren daraus: Beim Drehen um 90° springt jeder Bildpunkt in eine andere Speicherzeile, deshalb half blockweises Lesen mehr als zusätzliche Kerne. Unter Last erst die Einzelschritte messen, dann umbauen.

### Echte Aufnahmen von Falk

„Breite“ ist eine Bildbreite, also etwa 55° beim reinen Drehen. Die Unschärfe ist gerechnet: Schritt × 4 ms Belichtung / 33 ms, bezogen auf 2448 px.

| Aufnahme | Dauer | Weg | Schritt je Bild (Mitte / größter) | Unschärfe | Live-Zeit | Eindruck |
|---|---:|---:|---|---:|---:|---|
| Büro, ruhig | 7,9 s | 2,5 Breiten | 1,1 % / 4,3 % | 3 px | 24 ms | glatt |
| Spiegel, von unten nach oben gekippt | 5,0 s | 1,8 Breiten | 1,3 % / 3,3 % | 4 px | 24 ms | glatt |
| Draußen, sehr schnell an einer Hecke vorbei | 3,3 s | 5,9 Breiten | 7,7 % / 18,8 % | 23 px | 41 ms | sichtbar gestuft, Häuser dahinter mehrfach |

Die ersten beiden liefen schon mit der letzten Fassung, die schnelle mit einer früheren. In der schnellen gingen in der Vorschau Bilder verloren (74 von 84 gemalt), gespeichert wurden alle.

### Zwei Fehler, die man leicht wieder einbaut

**Das Bild verdreht sich nach Bögen.** Falk bemerkte es beim mehrfachen Hin- und Herschwenken. Das ist keine Ungenauigkeit: Schwenkt man eine geneigte Kamera, dreht sich ihr Bildinhalt wirklich etwas mit, und nach einer Schleife bleibt ein Rest. Seine Größe entspricht dem umfahrenen Raumwinkel. Im Test (zweimal um ein Rechteck von 60° Breite zwischen 20° und 60° nach unten, Handy nie gedreht) sind es rechnerisch 63°, gemessen wurden 63°. Mit Schwerkraft: unter 0,1°. In Falks drei Aufnahmen ohne Schleife wichen Bild und Schwerkraft höchstens 3°, 3° und 7° voneinander ab.

**Rauschen gilt als Bewegung.** Im Test mit reinem Rauschen wurden 90 von 90 Bildern aufgenommen, weil jeder Ort gleich schlecht passt und die Suche den alten Schwung fortsetzt. Zwei Gegenproben lösen das: Eine Verschiebung muss mindestens 20 % besser passen als Stillstand, eine Feinbewegung 25 % (zwischen zwei Bildpunkten mittelt sich Rauschen von selbst um rund 21 % weg). Danach 0 von 90 in sechs Mischungen aus Kontrast und Rauschen. Am Handy, fast ruhig gehalten: 1 von 99 Bildern gemalt, und das ist das Startbild.

## Was gut funktioniert

- Ruhige Schwenks in jede Richtung, auch mit schräg gehaltenem Handy.
- Aufnahme nur bei Bewegung; „Waiting for a movement“ macht das verständlich.
- Ergebnis gleich nach Stop ansehen, vergrößern, behalten oder löschen: So traut man sich zu experimentieren.
- Volle Fotos und Sensordaten nebenher speichern. Damit lässt sich jede Aufnahme später mit einem besseren Verfahren neu rechnen.

## Was nicht gut funktioniert

- **Nah und fern gleichzeitig.** Bewegt sich das Handy seitlich, passt nur eine Entfernung. Fernes wird breiter und erscheint mehrfach, Nahes wird schmaler. Das ist bei Schlitzbildern grundsätzlich so ([Rav-Acha, Engel, Peleg 2008](https://www.cs.huji.ac.il/~peleg/papers/ijcv08-mad.pdf)) und für den künstlerischen Zweck teils erwünscht.
- **Schnelle Bewegungen** werden gestuft: breite Streifen und Bewegungsunschärfe.
- **Schleifen schließen sich nicht.** Kommt man an eine schon gemalte Stelle zurück, liegt sie versetzt und wird übermalt. Im Test lag das Ende nach zwei Schleifen fast eine Bildbreite neben dem Anfang, obwohl die Kamera wieder dorthin zeigte.
- **Enge Kurven** brechen auf der Innenseite, die Außenkante ist treppig.
- **Reines Näherrangehen** wächst nicht: Das Bild wird vor dem Schlitz nur ersetzt.
- **Ergebnis der Test-App** nur in Vorschau-Qualität (768 px je Bildbreite). Aus den 8-MP-Fotos rechnet bisher nichts am Handy.
- Eine Aufnahme verlor ihre Sensordaten, weil die App mitten in der Aufnahme verlassen wurde. Behoben, im Emulator geprüft.

## Noch nicht geprüft

- Die Schwerkraft-Lösung an einer echten Aufnahme mit Bögen (bisher Rechentest; Falk testet als Nächstes).
- Wirkung des Malens in vier Streifen bei schnellen Schwenks.
- Menschen, bewegte Motive, wenig Licht, lange Aufnahmen, Erwärmung, Akku, andere Handys, Frontkamera.
- Bilder zwischen zwei Fotos rechnen, um nahe Dinge zu glätten.

## Nächste Schritte

1. Falks neue Aufnahmen ansehen: Ist die Drehung weg? Was stört am meisten?
2. Endbild aus den 8-MP-Fotos rechnen: der Weg liegt je Aufnahme schon in `way.csv`. Mit und ohne gerechnete Zwischenbilder vergleichen (`drift.py` kann das am Rechner; die Fotos liegen quer und müssen vorher um 90° im Uhrzeigersinn gedreht werden).
3. **Tempo-Pfeil** (Falks Wunsch): warnen nach Schritt je Bild. Vorschlag aus den drei Aufnahmen: gut bis etwa 4 %, zu schnell ab etwa 8 %. Das ist eine Vermutung und braucht mehr Beispiele.
4. Mit Falk klären: Name (es ist kaum noch ein Panorama), ausgefranster Rand oder Rechteck, ob es eine Einstellung für die Bildzahl braucht. Meine Einschätzung: nein, immer alle nehmen.
5. Erst nach seinem Ja: Plan durch den Gegenprüfer, `ControlMap` und `DESIGN-SYSTEM.md` §6.5a, dann der Modus. Die Aufnahme muss dann in die CameraX-Welt der App passen.

## Nachmachen

- **Test-App:** Branch auschecken, `:app-v2:assembleDebug` auf dem PC bauen. „Sweep test“ hat ein eigenes Startsymbol. Damit sie die Dev-App nicht überschreibt, für den Build in `app-v2/build.gradle` `applicationIdSuffix '.sweep'` setzen (nicht einchecken).
- **Aufnahmen** liegen im App-Speicher unter `files/sweeps/<Zeit>/`: Fotos, `frames.csv` (Zeit, Belichtung je Bild), `motion.csv` (Lagesensor, rund 200 Werte/s), `way.csv` (Ort, Drehung, Größe je gemaltem Bild), `meta.json` (Messwerte), `result.jpg`. Holen: `adb exec-out run-as <paket> tar -C files -cf - sweeps`. Sie sind privat und gehören nicht ins Repo.
- **Tempo messen:** `am start … --ez auto true --ei ms 4000`, Ergebnis im Log unter `Sweep`. Ohne Kamera: `--es replay <ordner>` mit aufrechten Bildern.
- **Tests:** `SweepMotionTest` (Bewegung, Rauschen, Zittern, Schleifen). **Künstliches Zimmer:** `scripts/sweep-trial/synth.rs`. **Drehung gegen Schwerkraft:** `scripts/sweep-trial/lean.py`.

## Stand 2026-12-31: Galerie, Vergleich und Vollauflösung

- **Galerie in der Test-App:** `Sweep test` hat unten links „GALLERY“. Sie zeigt die 16 Aufnahmen vom 27.12. (neueste oben, #01–#16 chronologisch) mit Vorschau, Zeit und Fotozahl, öffnet sie groß mit Zoomen und Verschieben. Die fehlenden Endbilder von #01 und #05 wurden aus den Fotos gerechnet und in den App-Speicher übernommen.
- **Falks Entscheidung zu den Außenkanten (31.12.):** Bei normalen Fotos nichts ändern – Original mit harter, freier Kante; kein weicher Rand, keine Kontur, kein Zuschnitt. Zuschneiden kann man später selbst; höchstens ein eigener Bearbeitungsmodus wäre denkbar, vorerst weglassen.
- **Vergleich der Glättung an Aufnahme #02:** Varianten: Nähte schmal/breit überblenden, entlang der Richtung weichzeichnen, Nachbarfotos überblenden ohne Fluss, mit optischem Fluss. „Nachbarfotos überblenden“ ist der beste Kompromiss; Fluss erzeugt an Ästen Wellen, Richtungs-Weichzeichnen kostet Schärfe.
- **Aufnahme #02 (Hecke) zählt nicht als Maßstab:** Falk hat sie schnell und ohne Mühe gemacht; er nimmt morgen eine bessere Aufnahme auf und vergleicht dann die Glättungsvarianten.
- **Vollauflösung aus den 8-MP-Fotos:** In der Test-App in der Galerie je Aufnahme „Full res“: rechnet das Endbild aus den gespeicherten Fotos + `way.csv`/`frames.csv` neu, speichert `result-full.jpg` neben `result.jpg` (Deckel 20 MP / 8000 px Kante, für #02 8000×2175 statt 5087×1480) und zeigt es danach an; Galerie nimmt es als Vorschau.

## Literatur

Gelesen haben wir davon nur Zusammenfassungen und Auszüge.
- Peleg, Herman: [Panoramic Mosaics by Manifold Projection](https://www.semanticscholar.org/paper/Panoramic-mosaics-by-manifold-projection-Peleg-Herman/16809df8757087815d6c1c6c51d30786b4acd0e6) (CVPR 1997): dieselbe Grundidee, Streifen nur verschieben und drehen.
- Peleg, Rousso, Rav-Acha, Zomet: Mosaicing on Adaptive Manifolds (IEEE PAMI 22(10), 2000): beliebige Bewegung, Zwischenansichten gegen Parallaxe.
- Rav-Acha, Shor, Peleg: [Mosaicing with Parallax using Time Warping](https://www.cs.huji.ac.il/~peleg/papers/ivr04-TimeWarping.pdf) (2004).
- Rav-Acha, Engel, Peleg: [Minimal Aspect Distortion Mosaicing of Long Scenes](https://www.cs.huji.ac.il/~peleg/papers/ijcv08-mad.pdf) (IJCV 2008): warum Nahes schmal und Fernes breit wird.
