# Forschung

Berichte zu schwierigen Funktionen, die wir ausprobiert haben, bevor (oder ohne dass) sie in die App kamen. Für Agenten, die später weiterbauen, und für alle, die etwas Ähnliches vorhaben. **Vor der Arbeit an einem dieser Themen zuerst den Bericht lesen.**

| Thema | Stand | Issue | Ergebnis in einem Satz |
|---|---|---|---|
| [Raumscan und lokales 3DGS](raumscan.md) | 2026-12-29 | [#411](https://github.com/falkloewert/camera-app/issues/411) | Stufen 1–3 bestanden: Eigener Rust-SfM-Kern (`rust/room-sfm`, 5,1 s am Pixel) senkt ARCore-Drift von 4,24 auf 0,78 px und hebt Brush-SSIM auf 0,871 (+1,3 bis +1,9 dB auf Detailansichten). Nächster Schritt: Stufe 4 (App-Integration & GPU-Viewer). |
| [Zeitlupe auf hellen und dunklen Flächen](zeitlupe.md) | 2026-12-28 | [#387](https://github.com/falkloewert/camera-app/issues/387) | Zeitliche Glättung reduziert Schwankungen im Rechentest. Eindruck im Sucher und bei Bewegung am Pixel offen. |
| [Durchziehen: freier Schwenk als Schlitzbild](durchziehen.md) | 2026-12-27 | [#268](https://github.com/falkloewert/camera-app/issues/268) | Machbar und flüssig mit Live-Vorschau am Pixel 9 Pro; offen sind schnelle Schwenks, Schleifen und das fertige Bild in voller Auflösung. |
| [Live-Übersicht bei starkem Fotozoom](zoom-uebersicht.md) | 2026-12-27 | [#380](https://github.com/falkloewert/camera-app/issues/380), [#382](https://github.com/falkloewert/camera-app/issues/382) | Auf dem Pixel 9 Pro lief die Übersicht bei 30× mit 3,9 bis 7,4 Bildern/s, doch die Bewegung ruckelte, der Auslöser war oft gesperrt und die Fotoqualität bleibt zu prüfen. |

## Regeln für neue Berichte
- Eine Datei je Thema, Messwerte bei Bedarf daneben als `<thema>-*.csv`, eine Zeile in der Tabelle oben.
- Aufbau: Kurzfassung, Gerät und Software, was wir versucht haben, Messwerte, was funktioniert, was nicht, offene Fragen, nächster Schritt.
- **Gemessenes**, **Falks Eindruck** und **Vermutung** getrennt halten. Auch Fehlschläge und nicht Geprüftes aufschreiben.
- Das Repo ist öffentlich: keine privaten Aufnahmen, Orte oder Gerätekennungen.
