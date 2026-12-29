# Schwankungen auf ruhigen Flächen in Zeitlupe (#387)

## Kurzfassung

Falk sieht im Sucher und in der Aufnahme Flackern vor allem auf dunklen und hellen Flächen. Mit 120 statt 240 Bildern/s wurde es nach seinem Eindruck besser, bei Google sieht er es nicht. Ein reines Wiedergabeproblem erklärt den Sucher nicht.

## Material und Messung

Pixel 9 Pro, CameraX 1.7.0. Das erste Paar besteht aus einer 240-fps-Aufnahme der App und einer 120-fps-Aufnahme von Google, beide mit rund 30 Bildern/s gespeichert. Im ersten ruhigen Abschnitt schwankte die Helligkeit einzelner Pixel in dunklen, flachen Bereichen zwischen Bildern stärker als bei Google (quadratischer Mittelwert der Differenz 0,83 gegenüber 0,36 auf 8 Bit). Anderer Bildausschnitt, andere Rate und anderer Codec. Daraus folgt keine gesicherte Ursache.

Der zweite Clip nach dem Wechsel auf 120 fps liegt neu kodiert mit 720 × 1280 Pixeln vor, ohne ursprüngliche Aufnahmefrequenz. 64 Bilder ausgewertet. Messgröße ist der quadratische Mittelwert der Differenz aufeinanderfolgender Helligkeiten je Pixel, aus RGB mit BT.709-Gewichten in 8-Bit-Stufen. Zwei Verarbeitungen lokal nachgerechnet und vor der Messung auf ganze Stufen gerundet. Das ist eine Simulation ohne Display, Kamerapipeline und erneute Videokodierung.

| Fläche | Eingang | Nachbarpixel | Zeitlicher Filter |
|---|---:|---:|---:|
| Hell 1 | 1,03 | 0,80 | 0,26 |
| Hell 2 | 1,90 | 1,59 | 0,55 |
| Dunkel 1 | 1,54 | 1,36 | 0,56 |
| Dunkel 2 | 1,53 | 1,29 | 0,45 |

## Umsetzung und Grenzen

- In der [High-Speed-Sitzung](https://developer.android.com/reference/android/hardware/camera2/CameraMetadata#REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) steuert das Gerät die Bildverarbeitung. Der direkte Encoderpfad bleibt erhalten. Der Sucher verwendet ab Android 13 ein RenderEffect mit acht Nachbarpixeln und geringem Gewicht über Kanten hinweg.
- Galerie, „Share“ und das Speichern aus dem Editor (`SlowMotionDenoise`, dort nur bei geändertem Ablauf einer eigenen Zeitlupe, bei Tempo unter dem aufgenommenen mit entsprechend größerem Zeitfenster) mischen über Media3 bis zu 72 % des vorherigen gefilterten Bildes bei. Bei größeren Änderungen eines Farbkanals fällt das Gewicht auf null. Nach Sprüngen wird der Verlauf verworfen. Das Original bleibt unverändert.
- Offen bleiben der Eindruck am Pixel, Kosten der Texturverarbeitung, feine bewegte Strukturen und die Wirkung bei anderem Licht. Im selben Bildausschnitt Sucher, Original, Galerie und exportierte Kopie vergleichen. Bei Bedarf die unbearbeitete 120-fps-Datei mit einer Google-Aufnahme gleicher Rate vergleichen.
