# Zoom-Übersicht #380 – direkter Live-Test am Pixel 9 Pro

Versuch am 27.12.2026 auf dem Messbranch. Ausschließlich in der isolierten Test-App. Kein Standbild und kein Einbau in die Kamera-App. Der [erste Versuch](zoom-probe-380.md) hatte beim Auslösen von 12× auf 30× umgeschaltet. Das ist hier nicht nötig.

## Zwei Verfahren

1. **Getrennte Einstellungen für zwei Ausgänge.** 30× für die logische Rückkamera, 1× für die ausgewählte physische Kamera über `setPhysicalCameraKey`. Das Pixel meldet die Zoom-Einstellung und akzeptierte die getesteten Sitzungen. Trotzdem zeigte der aktive Tele-Ausgang denselben engen Ausschnitt wie der große Sucher (606 × 455 von 4032 × 3024 Pixeln), mit und ohne konfigurierten Fotoausgang. Der zweite Tele-Eintrag blieb leer. Der Hauptkamera-Ausgang lieferte nur 137 × 103 von 4080 × 3072 Pixeln. Keine brauchbare Übersicht. [Android beschreibt die Einschränkung beim gemeinsamen Sensor](https://source.android.com/docs/core/camera/multi-camera) und [garantiert das Ergebnis für gemischte Ausgänge nicht](https://developer.android.com/reference/android/hardware/camera2/CameraDevice#createCaptureRequest(int,%20java.util.Set%3Cjava.lang.String%3E)).
2. **Abwechselnde Vorschau über dieselbe logische Kamera.** `setRepeatingBurst` liefert drei 30×-Bilder für den Sucher (1600 × 1200) und ein 12×-Bild für die Ecke (640 × 480). Ein eigener Fotoauftrag fordert immer 30× und JPEG_R an. Keine Vergrößerung aus der Vorschau. Die zwei Ansichten laufen zeitversetzt. In der Test-App ist das Fenster oben links. Ein bewegter Rahmen und eine eigene Stabilisierung gehören nicht zur Messung.

Ohne Auslösen in 1,637 Sekunden 36 Aktualisierungen im Sucher und 12 in der Ecke, also rund 22 und 7 Bilder/s. Größte gemessene Pause in der Ecke 164 ms. Der Vergleich der beiden Ansichten am Anfang und Ende bestätigt den größeren Bildwinkel. Die mittleren 40 % je Achse des kleinen Bilds passen zum großen Sucher (Korrelation 0,85 und 0,75, für den gesamten Bildinhalt jeweils nur 0,15). Der Bildinhalt änderte sich in beiden Ansichten.

## Aufnahmeversuche

Die erste Serie mit vier normalen Camera2-Fotos und drei Fotos mit Übersicht endete vor dem achten Foto bei Wärmestufe 1. Das Motiv verschob sich anfangs deutlich. Nicht für den Schärfevergleich verwenden. In allen sieben Rückmeldungen zum Foto standen 30× und das Teleobjektiv, alle sieben Dateien hatten 4080 × 3072 Pixel und eine dekodierbare HDR-Zusatzebene mit 1020 × 768 Pixeln. Bis zum Startsignal 118–136 ms ohne Fenster und 129–223 ms mit Fenster. Diese Zeiten sind keine Messung des genauen Belichtungsmoments.

Nach dem Abkühlen gelang ein vollständiger Lauf mit drei Fotos bei wenig Licht und bewegtem Ausschnitt. In 6,225 Sekunden kamen 72 Aktualisierungen im Sucher und 24 in der Ecke an (rund 12 und 4 pro Sekunde). Größte Lücke in der Ecke 351 ms. Alle drei Fotos bestätigten 30×, volle Auflösung und HDR-Zusatzebene. Startsignal nach 230–405 ms. Das Motiv änderte sich zwischen den Live-Aufnahmen und den drei Kontrollfotos mit CameraX. Kein belastbarer Schärfevergleich in diesem Lauf.

## Stand

Der Live-Nachweis gilt für dieses Gerät und diese beiden Zoomwerte. Eine zusätzliche Wartezeit von 500 ms entfällt. Unveränderte Fotoqualität, flüssige Bewegung, ein stabiler Fokus und das Verhalten bei längerem Betrieb sind noch offen. Für #382 muss bei Wärme die zusätzliche Vorschau wirklich gestoppt werden. Nur Ausblenden würde weiterhin weite Bilder anfordern. Die Ursache der Erwärmung lässt sich aus den kurzen Reihen nicht isolieren. Kein Merge des Messcodes.

Die Test-APK wurde auf dem PC gebaut. 296 JVM-Tests bestanden, Lint meldete null Fehler und zehn bestehende Warnungen. Der Versuch mit dem leeren Tele-Ausgang und der abgebrochene Wärmelauf sind gesonderte fehlgeschlagene Gerätetests.

## Wiederholung

Wie beim [ersten Versuch](zoom-probe-380.md) nur die Test-APK verwenden. Das Gerät muss JPEG_R und 30× anbieten. Testnamen über `-e cases` auswählen, zum Beispiel `tele-hdr`, `main-hdr`, `tele-none`, `single-hdr` oder `burst-hdr`. Die Kamera-IDs kommen aus der Geräteabfrage. Bei mehreren Tele-Einträgen mit `-e teleId` gezielt die in der 30×-Rückmeldung aktive ID wählen. Die automatische Wahl anhand des Bildwinkels allein traf hier zunächst einen anderen Eintrag.

```sh
adb shell am instrument -w \
  -e class de.falkloewert.cameraapp.core.camera.DirectZoomProbeTest \
  -e liveProbe yes -e cases burst-hdr -e shots 3 -e ms 6200 \
  de.falkloewert.cameraapp.core.camera.zoomprobe380.test/androidx.test.runner.AndroidJUnitRunner
```

Der Test schreibt je Lauf in ein neues privates Verzeichnis unter `cache/live-*`. Darin liegen die Messwerte in `result.txt`, die Ansichten zu Beginn und Ende als PNG und die unveränderten JPEG_R-Fotos. `main` und `corner` zählen Aktualisierungen der beiden Ansichten, `gapMs` ist die größte Lücke der kleinen Ansicht (nur für Läufe mit Fenster sinnvoll). `start` und `received` messen vom Abschicken des Fotoauftrags bis zum Startsignal bzw. bis die Fotodaten im Speicher sind. Die Zeit bis zum Schreiben auf die Platte ist nicht enthalten. Ein grüner Test allein beweist weder einen weiteren Bildwinkel noch unveränderte Qualität. Fotos und Vorschauen nach der lokalen Auswertung löschen.
