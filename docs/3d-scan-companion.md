# 3D-Scan am eigenen Computer (`scan-companion`, Issue #417)

`scan-companion` ist das lokale Begleitprogramm für den Modus „3D scan“ der Kamera-App (`:feature-scan`). Seit #445 wird nur noch hier entwickelt, nicht mehr am Handy. Es nimmt Rohscans verschlüsselt im eigenen Netz (Heim-WLAN oder Tailscale) entgegen, entwickelt sie mit `scan-develop-worker` (`scan-sfm` + Brush) auf der PC-GPU und liefert die fertige Gaussian-Splat-`.ply` zurück an das Handy. Keine Cloud, keine fremden Server.

Die Funktion heißt **3D-Scan** und funktioniert für Häuser, Bäume und andere Motive. Technische Namen sind `scan-companion`, `scan-sfm`, `scan-develop`, `scan-develop-worker`, `libscan_develop.so`, die Ablage `scans/`, die Dateien `scan.ply`/`scan.json` und die Pfade `/scans/…`. Die früheren `room-*`-Namen sind nur noch ein klar markierter Kompatibilitäts- und Migrationspfad für vorhandene Daten.

Der aktuelle Modus ist der **Szenen-Scan** („Scene“): Erfasst wird alles Sichtbare – Innenraum, Außenbereich, Baum. Ein **Objekt-Scan** („Object“) für ein einzelnes, umrundetes Objekt ist als eigener Modus geplant; bis dahin bleibt der sichtbare Name „3D scan“.

## Bauen (Linux / macOS / Windows)

Voraussetzung: Rust-Toolchain (für `scan-develop-worker` nutzt `rust/scan-develop/rust-toolchain.toml` Rust 1.100.0; für `scan-companion` genügt Rust ≥ 1.88) und eine Vulkan-/Metal-/DX12-fähige GPU. *(Hinweis: Bisher echt gemessen nur auf Linux mit AMD Vulkan-GPU; Windows und macOS sind noch nicht am Gerät geprüft.)*

```bash
# 1. GPU-Worker (scan-sfm + Brush)
cd rust/scan-develop
cargo build --release --locked --features worker --bin scan-develop-worker

# 2. Begleitserver + lokaler Viewer
cd ../scan-companion
cargo build --release
```

Beide Binaries zusammen in einen Ordner legen (z. B. `~/.local/bin/`), dann findet `scan-companion` den `scan-develop-worker` automatisch neben sich. Der Pfad lässt sich mit `SCAN_DEVELOP_WORKER` überschreiben.

## Qualitätsstufen (#434)

Die App fragt beim Entwickeln nach der Stufe. Die Einstellungen stehen nur in `preset_args` (`rust/scan-develop`), Messwerte in [3d-scan.md](forschung/3d-scan.md).

| In der App | Name im Code | Dauer bei 300 Fotos (Falks PC) |
|---|---|---|
| Light | `FULL` | rund 1 min |
| Medium | `MEDIUM` | rund 3 min |
| Maximum | `MAXIMUM` | rund 8 min |

- Die Stufe kommt im Header `X-Preset` von `PUT /v1/jobs/<Zeitstempel>`. Fehlt er (ältere App), gilt `FULL`, ein unbekannter Name ergibt 400. `health` meldet dafür mindestens `version: 2`, erst dann bietet die App die Auswahl an.
- Nach dem Training entfernt `scan-develop` große, dichte Splats (> 20 cm, Deckkraft > 50 %), die kein ausgerichtetes Foto frei sieht (#444, Ergebnis im Lauf-Summary als `pruned=N` bzw. `pruned=skipped`). Wolken, die mindestens ein Foto frei sieht, bleiben; bereits entwickelte Scans müssen neu entwickelt werden.
- Läuft der Scan schon, hängt sich die App an und bekommt dessen Stufe (`preset` im Status). Ein fertiger, nicht abgeholter Lauf in einer anderen Stufe wird verworfen.
- Nach 90 Minuten bricht ein Lauf ab.

## Mehrere Stufen (#442)

Ein Scan hat genau einen Satz Fotos und eine Laufhistorie. Die Ordner `FULL` (Light), `MEDIUM` und `MAXIMUM` enthalten jeweils die PLY, die ausgerichteten Kamerapositionen, das Mesh und das Vorschaubild. Beim ersten Start werden ältere Ergebnisse nach der letzten erfolgreichen Stufe eingeordnet. Ohne Stufenangabe war es Light. Die PLY wird zuletzt verschoben. Die Karte öffnet die höchste vorhandene Stufe.

Im „i“ eine fehlende Stufe starten oder eine vorhandene einzeln löschen. Die Warteschlange ist dieselbe wie beim Senden vom Handy. Pro Scan läuft oder wartet höchstens ein Auftrag. Die bisherige Stufe bleibt währenddessen verfügbar. In der 3D-Ansicht wechselt „Quality“ die Stufe am selben Standort. „Compare“ lädt eine zweite Stufe rechts neben der verschiebbaren Linie. Maus, Pfeiltasten und Touch verschieben die Linie. Beide Seiten nutzen dieselbe Kamera und Ebenenauswahl. „Off“ gibt die zweite Ansicht frei. Bild, 3D-Seite, PLY und GLB exportieren die Hauptansicht, „Everything“ enthält alle Stufen.

Ab Version 4 kann das gekoppelte Handy im Qualitätsdialog vorhandene Stufen mit „Download“ abrufen. Es behält die zuletzt geladene Stufe. Die Prüfung umfasst neben der Kopplung den SHA-256-Wert der ursprünglichen `transforms.json`, damit auch nach erneutem Koppeln nur ein Handy mit dem passenden Aufnahmepaket Zugriff bekommt. Eine vom Browser gestartete Stufe ersetzt am Handy nichts von selbst.

## Warteschlange (#451)

Ab Version 3 meldet sich das Handy mit `X-Queue: 1` beim Hochladen an. Ohne diesen Header bekommt es bei belegtem PC weiter 409. Nach dem Hochladen kann das Handy offline gehen. Der PC legt den Auftrag mit den Fotos ab und entwickelt in Eingangsreihenfolge. Nach einem Neustart beginnt der unterbrochene Lauf von vorn. Die übrigen behalten ihren Platz. Abbrechen geht im Browser oder am Handy. Die App fragt beim Öffnen über `GET /v1/jobs` nur die Aufträge ihrer Kopplung ab und holt fertige Scans ab. Sie bleiben bis zur Abholung verfügbar.

`GET /v1/estimates/<Fotozahl>` und `eta_seconds` im Status enthalten die Wartezeit. Grundlage sind bis zu fünf erfolgreiche Läufe derselben Stufe in den vorhandenen `scan.json`. Fehlt sie, zählt die Zeit je Schritt der anderen Stufen. Ganz ohne erfolgreiche Läufe gibt es keine Zahl. Das Ausrichten hängt von der Zahl der Fotopaare ab. Ab der Trainingsmitte zählt das Tempo der letzten 14 Sekunden.

## Starten & Koppeln

```bash
# Handy-Port 7420 (nur privates Netz & Tailscale 100.64.0.0/10), Browser-Seite auf 7421
scan-companion serve
```

Danach am selben Computer **http://127.0.0.1:7421** öffnen und als Lesezeichen ablegen (#422):

- **Pair phone** zeigt den QR-Code (5 Minuten gültig, einmal nutzbar). In der App **3D scan** auf **Pair computer** tippen und scannen. Beim Koppeln pinnt die App den SHA-256-Fingerprint des selbstsignierten TLS-Zertifikats, es gibt kein „Trust All“. Der Link beginnt mit `scan3d://pair?…`; alte Links mit dem früheren Schema werden weiter angenommen.
- **Remove** entkoppelt ein Handy. „Seen“ zeigt, wann es sich zuletzt gemeldet hat, seit das Programm läuft.
- **Laufender Scan** ab dem ersten empfangenen Foto (#424): erst „Receiving photos“ mit Datenmenge, dann „Developing“ mit Schritt, Last und Temperatur.
- **3D-Ansicht (#425):** Innen fliegt man mit W A S D dorthin, wohin man schaut, im Vollbild hängt die Maus wie im Spiel fest (Esc beendet). Das Sichtfeld ist innen 110° (bis #441 69°) und mit „Field of view“ oder Strg + Mausrad von 90° bis 120° einstellbar, gemessen an der längeren Seite des Fensters. Der Browser merkt es sich, „Reset view“ setzt es zurück, eine geteilte Datei bringt ihr eigenes mit. „Outside“ oder Taste V zeigt den Scan als Modell von außen, „Cut height“ oder Strg + Mausrad schneidet ihn oben auf. Das Mausrad geht auf den Punkt unter dem Mauszeiger zu. Das Panel rechts zeigt alle Knöpfe und Tasten.
- **Ebenen (#428, #433)**, einzeln an und aus, auch mit den Tasten 1 bis 5: „Mesh“ ist die Oberfläche aus Tiefenkarten und Splats mit den Fotos darauf, „Splats“ die Gaussian Splats. Sind beide an (so startet die Seite), hat das Mesh Vorrang und die Splats füllen seine Lücken, etwa Fensterglas. Der Übergang ist weich (#446): Das Mesh weicht auf den letzten 20 cm vor seinem Rand den Splats, und Splats davor verblassen, wenn sie ihm näher als 30 cm kommen, statt an ihm abgeschnitten zu werden. Allein und im GLB endet das Mesh hart. „Points“ sind die gemessenen Tiefenpunkte, „Photos“ zeigt jedes Foto dort, wo es entstand, mit dem Weg der Kamera. „Heatmap“ färbt nach verschiedenen Blickwinkeln (mindestens 8° auseinander, Verdecktes zählt nicht). Die reine Fotozahl sagt nichts über die Schärfe, siehe [Messung](forschung/3d-scan.md).
- **Export (#428):** „Picture“ (auch Taste P) speichert die Ansicht bis 4K ohne Panel. „3D page to share“ ist eine HTML-Datei von rund 18 MB (12 MB ohne Mesh), die ohne Programm und Internet aufgeht und mit der aktuellen Ansicht startet. Kleine Fotos sind nur drin, wenn „Photos“ gerade an ist. „Mesh“ ist eine GLB für Blender und die meisten 3D-Programme (25 bis 40 MB), „Splats“ die ungekürzte PLY, „Everything“ der ganze Ordner als ZIP, darin jede Ebene als eigene Datei. Alle liegen im selben Koordinatensystem.
- **Scans:** Das Bild zeigt den aufgeschnittenen Scan von außen, ohne 3D-Ansicht das beste Foto. Klick öffnet die 3D-Ansicht. Das „i“ gibt dem Scan einen Namen, zeigt Größen, Dauer je Schritt, Last und Temperatur während des Laufs, bei Fehlern den Grund, und löscht den Scan.

Ohne Browser: `scan-companion pair` druckt QR-Code und Link im Terminal, `scan-companion forget` entkoppelt alle Handys, `scan-companion view <datei.ply>` zeigt eine einzelne Datei.

## Was auf dem Computer bleibt

Fotos und 3D-Scans bleiben, bis man sie auf der Seite löscht (Falks Entscheidung, 2026-12-30). Das gilt auch für Läufe mit Fehler, nicht für abgebrochene. Löschen auf der Seite ändert nichts am Handy und umgekehrt.

- Ablage: `~/.local/share/scan-companion/scans/<Zeitstempel>/` mit `capture/` (wie vom Handy: Fotos, `transforms.json` mit Aufnahmeort, Richtung und Objektivdaten je Foto, `points3d.ply` mit Tiefenpunkten, `depth.bin.gz` mit Tiefenkarten, sobald das Handy sie schickt, #431), `aligned/` (dieselben Positionen nachgerechnet, dazu die beim Ausrichten gefundenen Punkte, seit #428), `scan.ply`, `mesh.bin` (gepackte Oberfläche, etwa 4 MB), `cover.png` und `scan.json` (Name und alle Läufe mit Messwerten). Mit `--data-dir` oder `SCAN_COMPANION_DIR` liegt alles dort.
- Der Betrachter bekommt eine gepackte Fassung, etwa 9 statt 59 MB. Sie entsteht bei jedem Öffnen neu (`scan.rs`). Innen rechnet er die Farben je Blickwinkel und lässt wie Brush alles weg, dessen Mitte außerhalb des Bildes liegt (gemessen an 4 Fotostellen: 25,8 statt 21,9 dB). Von außen gilt die Grundfarbe, Splats ohne ein einziges Foto fehlen, und Boden und Wände kommen aus den Tiefenpunkten: Lang gerechnete Scans haben sonst Wolken unter dem Boden, die den Schnitt verschieben.
- **Bleibt am Handy oder geht verloren:** Abdeckung je Punkt, Uhrzeit je Foto, der Weg zwischen den Fotos und aussortierte Fotos.
- **Mesh (#433, `mesh.rs`):** Entsteht nach dem Entwickeln im Hintergrund, sonst beim ersten Öffnen, in einigen Sekunden auf dem Prozessor. Ablauf: Tiefenkarten des Handys auf die nachgerechneten Kamerapositionen schieben, je Foto eine weitere Tiefenkarte aus den fertigen Splats zeichnen (#437), Abstand je Bild an den aus Fotopaaren berechneten Punkten eichen, in einem 2,5-cm-Raster mitteln (rohe Tiefe des Handys zählt fünfzehnfach, die der Splats vierzigfach), Oberfläche herausziehen, je Quadrat 8 × 8 Farbpunkte. Feine Details liefern die drei besten Fotos, die Farbe ab etwa 8 cm Größe der Mittelwert aller Fotos, die die Stelle zeigen (#446). Sonst sieht man Linien, wo der Blick eines Fotos endet. Die Helligkeit der Fotos wird vorher aneinander angeglichen. Ohne `depth.bin.gz` (ältere App) entsteht es nur aus den Splats, mit etwas mehr Löchern. Schwach bleiben Glas, Ränder und die Farben kahler Wände.

  | Zwei echte Scans (150 / 300 Fotos) | nur Handy-Tiefe | nur Splats | beides |
  |---|---:|---:|---:|
  | mittlerer Abstand zu Messpunkten | 2,0 / 2,0 cm | 1,6 / 1,7 cm | **1,6 / 1,8 cm** |
  | 90 % liegen unter | 7,3 / 6,2 cm | 5,6 / 5,1 cm | 5,4 / 5,5 cm |
  | schwarz im Blick der Fotos | 15,7 / 7,4 % | 5,4 / 4,3 % | **3,4 / 3,2 %** |

  Einschränkung: Die Messpunkte sind aus Fotopaaren berechnet und waren zugleich Startpunkte der Splats, bevorzugen diese also. An kahlen Wänden gibt es keine.
- **Nicht eingebaut (#437):** Splats auf einer dichten Punktwolke aus den Tiefenkarten starten lassen (128.000 statt 18.000 Punkte, 15.000 Schritte, 38 zurückgehaltene Fotos): 25,61 statt 25,73 dB, Splat-Tiefe 3,5 statt 3,3 cm. Kein Gewinn.
- Erneutes Entwickeln ersetzt nur die Dateien der gewählten Stufe.
- Eine Stufe belegt etwa 60 bis 240 MB zuzüglich Mesh und Fotos. Unter 1,5 GB freiem Platz nimmt der Computer keine neuen Scans an.
- Last und Temperatur der Grafikkarte gibt es bisher nur unter Linux mit AMD (`amdgpu`), die Prozessorlast nur unter Linux. Fehlt ein Wert, zeigt die Seite ihn nicht.

## Schutz der Browser-Seite

Sie lauscht nur auf `127.0.0.1` und hat bewusst keine Anmeldung, damit die Adresse fest bleibt. Fremde Webseiten sperrt sie über `Host`, `Origin` und `Sec-Fetch-Site` aus. **Grenze:** Jedes Programm und jeder andere Benutzer auf demselben Computer kann sie öffnen, also Scans sehen, löschen und Handys koppeln. Vor einer Veröffentlichung für geteilte Computer braucht sie eine Anmeldung.

## Übernahme alter Daten und Kompatibilität (#472)

Beim ersten Start übernimmt `scan-companion` vorhandene Daten selbst; die alten Namen sind nur noch klar markierte Lesepfade:

- `~/.config/room-companion` wird zu `~/.config/scan-companion`, `~/.local/share/room-companion` zu `~/.local/share/scan-companion`. Fehlt das neue Verzeichnis, wird das alte umbenannt; gibt es beide, wandern fehlende Dateien hinüber, ohne neuere zu überschreiben.
- `rooms/` wird zu `scans/`, `room.json` zu `scan.json` und `room.ply` zu `scan.ply`, je Scan und Stufe. Alte JSON-Felder wie `room_bytes` werden beim Lesen akzeptiert; vorhandene Scans bleiben nutzbar.
- `ROOM_COMPANION_DIR`, `ROOM_COMPANION_NAME` und `ROOM_DEVELOP_WORKER` werden gelesen, solange die neuen Variablen `SCAN_COMPANION_DIR`, `SCAN_COMPANION_NAME` und `SCAN_DEVELOP_WORKER` fehlen.
- Alte API- und Viewer-Pfade `/v1/rooms/…`, `/rooms/…`, `/room/…` und `/api/rooms/…` werden auf die neuen `/v1/scans/…`, `/scans/…`, `/scan/…` und `/api/scans/…` abgebildet; alte Lesezeichen und eine noch nicht aktualisierte App funktionieren weiter.
- Auf dem Handy bleiben Dateien und Aufnahmeordner mit Präfix `Room-`, alte `roomscan://`-Kopplungslinks und alte PLY-Header (`Room scan …`) lesbar. Neu geschrieben werden `Scan-`, `scan3d://` und `3D scan …`.
- Die systemd-Unit wird nicht automatisch umbenannt: eine vorhandene `~/.config/systemd/user/room-companion.service` stoppen und durch `scan-companion.service` unten ersetzen.

## Autostart unter Linux (systemd-User-Unit)

Datei `~/.config/systemd/user/scan-companion.service`:

```ini
[Unit]
Description=3D scan companion server
After=network-online.target

[Service]
ExecStart=%h/.local/bin/scan-companion serve
Restart=on-failure
RestartSec=5

[Install]
WantedBy=default.target
```

Aktivieren:
```bash
systemctl --user daemon-reload
systemctl --user enable --now scan-companion.service
```

## Hinweis zu Android 17 (API 37)

Mit `targetSdk 36` genügt `android.permission.INTERNET` im Manifest. Beim späteren Umstieg auf `targetSdk 37` verlangt Android 17 zusätzlich die Laufzeit-Berechtigung `ACCESS_LOCAL_NETWORK` für lokale LAN-Verbindungen (sonst laufen lokale TCP-Verbindungen in einen Timeout und der Computer wirkt „offline“).
