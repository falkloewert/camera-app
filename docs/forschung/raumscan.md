# Raumscan mit dem Pixel 9 Pro

## Kurzfassung

Ziel von [#411](https://github.com/falkloewert/camera-app/issues/411) ist eine ruhige räumliche Aufnahmehilfe. Der Prototyp verwendet ARCore 1.58.0 und die aufbereitete Tiefenkarte. Ein Pixel der Tiefenkarte gibt den Abstand entlang der optischen Achse an. Für die Projektion gelten die Achsen der Kameratextur, für den Sucher zusätzlich die Displaydrehung.

## Versuche und Messwerte

- Früher Hardwareversuch [#248](https://github.com/falkloewert/camera-app/issues/248), Pixel 9 Pro. Beim Rundgang 1.253 Tiefenkarten mit 160 × 90 Pixeln. Schon bei 46 cm maximalem Abstand vom Start war das Limit von 12.000 Punkten erreicht. Roh-Tiefe blieb im damaligen Versuch leer.
- Erste Raum-App, Stand dbd802e2e. Auswertung ab 6 cm Bewegung, Bestätigung ab 8 cm Abstand, 22 cm Raster. Falks Ergebnis zeigte 769 Punkte. Sein Eindruck war gute Ortsfestigkeit beim Hin- und Hergehen, aber zu wenige und zu späte Punkte. Dauer und Fläche wurden nicht gemessen. Der Hinweis auf weiterwachsende Punktzahlen im Stand stammt aus einem früheren Versuch.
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
