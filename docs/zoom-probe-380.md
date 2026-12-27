# Zoom-Übersicht #380 – isolierter Versuch

Nur auf dem Messbranch. Keine Änderung der Foto-App. Das Testpaket hat eine eigene ID, damit andere Tests und deren Daten auf dem Gerät erhalten bleiben. Nicht in die App übernehmen.

## Versuch

- Normales Foto hinten mit der bestehenden Fotokonfiguration aus `BoundUseCases.bindPhoto`, 4:3, größte Standardgröße, Ultra HDR. Kein Nachtmodus, kein Blitz, kein zweiter Vorschau-Stream. Nur Geräte mit 30× und Ultra HDR.
- A bleibt bei 30×. B und C zeigen dieselbe 12×-Vorschau zweimal, im Sucher mittig 2,5-fach vergrößert, im kleinen Fenster ganz. Das Rechteck bleibt für die Messung in der Mitte. Keine Stabilisierung oder Verfolgung.
- Beim Auslösen wartet B auf eine neue Kamerarückmeldung mit 30×. C wartet danach zusätzlich 500 ms. Beide gehen erst nach dem Speichern auf 12× zurück. Das Foto kommt immer direkt von ImageCapture. Zeit bis zur Startmeldung und bis zur Speichermeldung gemessen, keine Messung des genauen Belichtungszeitpunkts.
- Die Messung endet bei einer Wärmemeldung von Android vor oder nach einem Durchgang. Unterbrochene Reihen getrennt von vollständigen auswerten. Kein Dauertest und keine Messung des Verbrauchs.
- Kamera stabil auf ein detailreiches, unbewegtes Motiv ausrichten. Test-APK mit `:core-camera:assembleDebugAndroidTest` auf dem Build-Rechner erzeugen. Nur diese APK installieren. Auf dem Testgerät ausführen

```sh
adb shell am instrument -w -e class de.falkloewert.cameraapp.core.camera.ZoomProbeTest \
  -e zoomProbe yes -e order ABCCBABACBCA \
  de.falkloewert.cameraapp.core.camera.zoomprobe380.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s Zoom380:I
```

Der Log nennt den Unterordner im privaten Test-Cache. JPG ist das unveränderte Foto, PNG die unvergrößerte Vorschau direkt vor dem Wechsel. Zum Vergleich bei B und C die mittleren 40 % jeder Achse der Vorschau verwenden. Der Sensor meldet den Zoom der Vorschau. Bei fehlender separater Rückmeldung fürs Foto (`still=null`) den Bildwinkel zusätzlich am Motiv kontrollieren. Nach der Auswertung die Testdaten entfernen. Keine Bilder ins Repository.

## Auswertung

`python3 scripts/zoom-probe.py <Verzeichnis>` mit Pillow und NumPy auf den lokal kopierten JPG/PNG-Paaren. Die Routine ist für diese Testdateien mit 720 × 960 Pixel großer Vorschau und senkrechter Hell-Dunkel-Kante ausgelegt. Sie prüft auf HDR-Metadaten und dekodiert das zweite JPEG. Sie schätzt den Versatz zwischen Vorschau und Foto durch Kantenvergleich. Nur bei gleicher Vergrößerung und ähnlichem Motiv interpretieren. Die Kantenbreite ist der Median der Übergangsbreiten von 90 auf 10 Prozent Helligkeit. Ein größerer Wert spricht für weichere Kanten. Kein allgemeines Maß der Fotoqualität. Die Zeilen eines Bilds sind keine unabhängigen Fotos.

## Erster Durchgang am Pixel 9 Pro, 27.12.2026

Vorschau 1600 × 1200, davon im vergrößerten Sucher 640 × 480. Bei B in rund 1,2 s 30 Vorschauaktualisierungen und 13 Aktualisierungen im kleinen Fenster. Beide Fotos 4080 × 3072 mit dekodierbarer HDR-Zusatzebene 1020 × 768. Gleiche Tele-Brennweite laut Fotodaten. 30× vor beiden Aufnahmen bestätigt, separate Rückmeldung zum Zoom des Fotos fehlte. Das Motiv zeigt den erwarteten Bildwinkel.

| Messwert | A dauerhaft 30× | B Wechsel von 12× auf 30× |
|---|---:|---:|
| Bis zur Zoom-Bestätigung | entfällt | 236 ms |
| Bis zur Startmeldung | 172 ms | 419 ms |
| Bis zur Speichermeldung | 502 ms | 690 ms |
| Bis zur Rückkehr auf 12× ab Auslösen | entfällt | 937 ms |
| Versatz zur eigenen Vorschau (x / y) | −0,28 % / −1,67 % | +1,67 % / −0,83 % |
| Kantenbreite | 22,71 px | 27,67 px |

Abbruch nach B bei Wärmestufe 1, während das Gerät lud. Ursache der Erwärmung ungeklärt (#382). Das erste Paar reicht nicht als Qualitätsnachweis. Das Motiv war zwischen den Aufnahmen verschoben, das Licht schwach. Variante C fehlt. Keine Freigabe. Bei der Wiederholung fest aufstellen, mehr Licht, abgekühlt und möglichst ohne Ladekabel. Erst mehrere vollständige Reihen vergleichen, danach bei Bedarf Bewegung prüfen. Ein Unterschied zulasten der Fotos schließt die Variante aus.

Geprüft auf dem Build-Rechner mit `:core-camera:assembleDebugAndroidTest`, `:core-camera:testDebugUnitTest` (296 bestanden) und `:core-camera:lintDebug` (keine Fehler, zehn bestehende Warnungen). Die Geräteserie ist unvollständig.

## Wiederholung am 27.12.2026 ohne Ladekabel

### Belichtung bei unterschiedlicher Helligkeit im Zentrum und am Rand

Zwölf Aufnahmen in der Folge ABCCBABACBCA, alle ohne Wärmemeldung. Nur die ersten acht zeigen dieselbe unbewegte Szene. Die übrigen vier sind für diesen Vergleich ausgeschlossen, da sich das Motiv änderte. Die glatte Fläche ist für die Schärfe und Versatzmessung ungeeignet, zeigt aber einen Belichtungsfehler.

| Messwert (Median, nur erste acht Fotos) | A durchgehend 30× | B sofort nach Wechsel | C weitere 500 ms warten |
|---|---:|---:|---:|
| Aufnahmen | 3 | 3 | 2 |
| Startmeldung ab Auslösen | 141 ms | 390 ms | 894 ms |
| Speichermeldung ab Auslösen | 446 ms | 690 ms | 1193 ms |
| Belichtungszeit laut Foto | 30 ms | 10 ms | 30 ms |
| ISO laut Foto | 254 | 69 | 230 |
| Mittlerer Grauwert des JPEG-Grundbilds (0 bis 255) | 190 | 67 | 188 |

Alle drei vergleichbaren B-Fotos sind sichtlich zu dunkel. Die Vorschau bestätigte bereits 30×, die Belichtungswerte entsprachen beim Auslösen aber noch weitgehend denen der 12×-Ansicht. Bei einem der drei Fälle meldete die Kamera dabei sogar eine eingeregelte Belichtung. Die reine Zoom-Bestätigung genügt daher nicht. C korrigierte die Helligkeit hier in beiden Fällen. Gegenüber A kam die Startmeldung rund 750 ms später. Die Grauwerte stammen aus der auf 768 × 1024 verkleinerten JPEG-Basis ohne HDR-Zusatzebene (Pillow, Graustufen, Lanczos). Sie beschreiben die Helligkeit des Bildes, keine physikalische Lichtmessung.

Alle zwölf Dateien hatten 4080 × 3072 Pixel und eine dekodierbare HDR-Zusatzebene mit 1020 × 768 Pixeln. Das allein sagt nichts über korrekte Belichtung oder Schärfe aus. Keine Freigabe für B. Für C steht der Schärfevergleich mit einem kontrastreichen Motiv noch aus. Wärmestufe 0 bei allen zwölf Messpunkten ist kein Nachweis für Dauerbetrieb oder Akkuverbrauch (#382).

### Schärfe am ruhenden Motiv mit Schrift und waagerechter Kante

Zwei vollständige Reihen am Pixel 9 Pro ohne Ladekabel, ACBAACCABCCA und CAACCAAC. Alle 20 Fotos hatten 4080 × 3072 Pixel, die HDR-Zusatzebene ließ sich jeweils mit 1020 × 768 Pixeln dekodieren. Jede Aufnahme ging mit bestätigter 30×-Vorschau los. Der größte gemessene Versatz zur eigenen Vorschau war 0,56 % der Bildbreite und 0 % der Höhe. Die Rückmeldung zum Zoom der Fotodatei selbst fehlte weiterhin.

| Messwert (Median) | A normal | B sofort nach Wechsel | C weitere 500 ms warten |
|---|---:|---:|---:|
| Aufnahmen | 9 | 2 | 9 |
| Startmeldung ab Auslösen | 142 ms | 387 ms | 858 ms |
| Speichermeldung ab Auslösen | 431 ms | 677 ms | 1169 ms |
| Bis wieder 12× bestätigt war, ab Auslösen | entfällt | 912 ms | 1423 ms |
| Grauwert wie oben | 141 | 130 | 141 |
| Kantenbreite in Pixeln | 37,71 | 41,96 | 36,73 |
| Spannweite der Kantenbreite | 34,23–42,96 | 41,57–42,35 | 35,39–39,47 |

Auswertung mit `python3 scripts/zoom-probe.py <Verzeichnis> --horizontal 240 2400 2800 3400`. Die bisherige senkrechte Messung fand hier keine geeignete Kante. Im ausgerichteten Original wurde am selben waagerechten Übergang von dunkel zu hell in 80 Streifen von je 32 Pixeln die Breite von 10 bis 90 Prozent des lokalen Kontrasts gemessen. Erst der Median je Bild, dann der Median der Bilder je Variante. Bei A war der Zoom beim Auslösen schon mindestens rund 1,2 Sekunden eingestellt. Auch zwei A-Fotos der ersten Reihe waren dunkler. Die zweite Reihe mit ausschließlich A und C lieferte ähnliche Grauwerte und Kantenbreiten (A 37,68 px, C 36,74 px).

**Ergebnis für #380.** Bei C ist an diesem Motiv kein systematischer Schärfeverlust erkennbar. Auch beim Vergleich derselben Schriftausschnitte fiel keine durchgehend schlechtere Variante auf. Die Streuung erlaubt keine Aussage über einen Schärfegewinn. Die Startmeldung kam bei C im Median 716 ms später als bei A. Der Test belegt weder gleichbleibende Qualität in anderen Lichtsituationen noch zuverlässige Aufnahmen aus der Hand oder bei Bewegung. Die vergrößerte Vorschau nutzt nur 640 × 480 Pixel. Der Rahmen war mittig fixiert. Der bewegliche Rahmen aus dem Video wurde nicht geprüft.

**Wärme (#382).** Alle 20 Messpunkte in beiden Reihen meldeten Stufe 0. Rund zehn Sekunden nach der letzten Aufnahme meldete Android Stufe 1. Kamera, Display, Übertragung der Testdateien und Berechnung der Übersicht liefen im selben Versuch. Der Anteil der Übersicht ist unklar.

**Empfehlung.** Kein Einbau mit Umschalten beim Auslösen. B scheitert an der Belichtung. C ist bei diesem Motiv brauchbar, verzögert aber die Aufnahme und sichert die Qualität nicht für alle Situationen ab. Als separaten Versuch eine Orientierungshilfe prüfen, bei der der echte Fotozoom während der Aufnahmebereitschaft durchgehend erhalten bleibt. Keine Änderung der Foto-App.
