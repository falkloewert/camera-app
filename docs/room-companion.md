# Raumscan am eigenen Computer (`room-companion`, Issue #417)

`room-companion` ist das lokale Begleitprogramm für `:scan-prototype`. Es nimmt Rohscans verschlüsselt im eigenen Netz (Heim-WLAN oder Tailscale) entgegen, entwickelt sie mit `room-develop-worker` (`room-sfm` + Brush) auf der PC-GPU und liefert die fertige Gaussian-Splat-`.ply` zurück an das Handy. Keine Cloud, keine fremden Server.

## Bauen (Linux / macOS / Windows)

Voraussetzung: Rust-Toolchain (für `room-develop-worker` nutzt `rust/room-develop/rust-toolchain.toml` Rust 1.100.0; für `room-companion` genügt Rust ≥ 1.88) und eine Vulkan-/Metal-/DX12-fähige GPU. *(Hinweis: Bisher echt gemessen nur auf Linux mit AMD Vulkan-GPU; Windows und macOS sind noch nicht am Gerät geprüft.)*

```bash
# 1. GPU-Worker (room-sfm + Brush)
cd rust/room-develop
cargo build --release --locked --features worker --bin room-develop-worker

# 2. Begleitserver + lokaler Viewer
cd ../room-companion
cargo build --release
```

Beide Binaries zusammen in einen Ordner legen (z. B. `~/.local/bin/`), dann findet `room-companion` den `room-develop-worker` automatisch neben sich.

## Qualitätsstufen (#434)

Die App fragt beim Entwickeln nach der Stufe. Die Einstellungen stehen nur in `preset_args` (`rust/room-develop`), Messwerte in [raumscan.md](forschung/raumscan.md).

| In der App | Name im Code | Dauer bei 300 Fotos (Falks PC) |
|---|---|---|
| Light | `FULL` | rund 1 min |
| Medium | `MEDIUM` | rund 3 min |
| Maximum | `MAXIMUM` | rund 8 min |

- Die Stufe kommt im Header `X-Preset` von `PUT /v1/jobs/<Zeitstempel>`. Fehlt er (ältere App), gilt `FULL`, ein unbekannter Name ergibt 400. `health` meldet dafür `version: 2`, erst dann bietet die App die Auswahl an.
- Läuft der Scan schon, hängt sich die App an und bekommt dessen Stufe (`preset` im Status). Ein fertiger, nicht abgeholter Lauf in einer anderen Stufe wird verworfen.
- Nach 90 Minuten bricht ein Lauf ab.

## Starten & Koppeln

```bash
# Handy-Port 7420 (nur privates Netz & Tailscale 100.64.0.0/10), Browser-Seite auf 7421
room-companion serve
```

Danach am selben Computer **http://127.0.0.1:7421** öffnen und als Lesezeichen ablegen (#422):

- **Pair phone** zeigt den QR-Code (5 Minuten gültig, einmal nutzbar). In der App **Room scan** auf **Pair computer** tippen und scannen. Beim Koppeln pinnt die App den SHA-256-Fingerprint des selbstsignierten TLS-Zertifikats, es gibt kein „Trust All“.
- **Remove** entkoppelt ein Handy. „Seen“ zeigt, wann es sich zuletzt gemeldet hat, seit das Programm läuft.
- **Laufender Scan** ab dem ersten empfangenen Foto (#424): erst „Receiving photos“ mit Datenmenge, dann „Developing“ mit Schritt, Last und Temperatur.
- **3D-Ansicht (#425):** Innen fliegt man mit W A S D dorthin, wohin man schaut, im Vollbild hängt die Maus wie im Spiel fest (Esc beendet). „Outside“ oder Taste V zeigt den Scan als Modell von außen, „Cut height“ oder Strg + Mausrad schneidet ihn oben auf. Das Mausrad geht auf den Punkt unter dem Mauszeiger zu. Das Panel rechts zeigt alle Knöpfe und Tasten.
- **Ebenen (#428, #433)**, einzeln an und aus, auch mit den Tasten 1 bis 5: „Mesh“ ist die Oberfläche aus den Tiefenkarten mit den Fotos darauf, „Splats“ die Gaussian Splats (hieß bis #433 „Room“). Sind beide an (so startet die Seite), hat das Mesh Vorrang und die Splats füllen seine Lücken, etwa Fensterglas. „Points“ sind die gemessenen Tiefenpunkte, „Photos“ zeigt jedes Foto dort, wo es entstand, mit dem Weg der Kamera. „Heatmap“ färbt nach verschiedenen Blickwinkeln (mindestens 8° auseinander, Verdecktes zählt nicht). Die reine Fotozahl sagt nichts über die Schärfe, siehe [Messung](forschung/raumscan.md).
- **Export (#428):** „Picture“ (auch Taste P) speichert die Ansicht bis 4K ohne Panel. „3D page to share“ ist eine HTML-Datei von rund 18 MB (12 MB ohne Mesh), die ohne Programm und Internet aufgeht und mit der aktuellen Ansicht startet. Kleine Fotos sind nur drin, wenn „Photos“ gerade an ist. „Mesh“ ist eine GLB für Blender und die meisten 3D-Programme (25 bis 40 MB), „Splats“ die ungekürzte PLY, „Everything“ der ganze Ordner als ZIP, darin jede Ebene als eigene Datei. Alle liegen im selben Koordinatensystem.
- **Scans:** Das Bild zeigt den aufgeschnittenen Raum von außen, ohne 3D-Raum das beste Foto. Klick öffnet die 3D-Ansicht. Das „i“ gibt dem Scan einen Namen, zeigt Größen, Dauer je Schritt, Last und Temperatur während des Laufs, bei Fehlern den Grund, und löscht den Scan.

Ohne Browser: `room-companion pair` druckt QR-Code und Link im Terminal, `room-companion forget` entkoppelt alle Handys, `room-companion view <datei.ply>` zeigt eine einzelne Datei.

## Was auf dem Computer bleibt

Fotos und 3D-Räume bleiben, bis man sie auf der Seite löscht (Falks Entscheidung, 2026-12-30). Das gilt auch für Läufe mit Fehler, nicht für abgebrochene. Löschen auf der Seite ändert nichts am Handy und umgekehrt.

- Ablage: `~/.local/share/room-companion/rooms/<Zeitstempel>/` mit `capture/` (wie vom Handy: Fotos, `transforms.json` mit Aufnahmeort, Richtung und Objektivdaten je Foto, `points3d.ply` mit Tiefenpunkten, `depth.bin.gz` mit Tiefenkarten, sobald das Handy sie schickt, #431), `aligned/` (dieselben Positionen nachgerechnet, dazu die beim Ausrichten gefundenen Punkte, seit #428), `room.ply`, `mesh.bin` (gepackte Oberfläche, etwa 4 MB), `cover.png` und `room.json` (Name und alle Läufe mit Messwerten). Mit `--data-dir` oder `ROOM_COMPANION_DIR` liegt alles dort.
- Der Betrachter bekommt eine gepackte Fassung, etwa 9 statt 59 MB. Sie entsteht bei jedem Öffnen neu (`scan.rs`). Innen rechnet er die Farben je Blickwinkel und lässt wie Brush alles weg, dessen Mitte außerhalb des Bildes liegt (gemessen an 4 Fotostellen: 25,8 statt 21,9 dB). Von außen gilt die Grundfarbe, Splats ohne ein einziges Foto fehlen, und Boden und Wände kommen aus den Tiefenpunkten: Lang gerechnete Räume haben sonst Wolken unter dem Boden, die den Schnitt verschieben.
- **Bleibt am Handy oder geht verloren:** Abdeckung je Punkt, Uhrzeit je Foto, der Weg zwischen den Fotos und aussortierte Fotos.
- **Mesh (#433, `mesh.rs`):** Entsteht nach dem Entwickeln im Hintergrund, sonst beim ersten Öffnen, in einigen Sekunden auf dem Prozessor. Nur für Scans mit `depth.bin.gz`, ohne sie ist der Knopf ausgegraut. Ablauf: Tiefenkarten auf die nachgerechneten Kamerapositionen schieben, Abstand je Bild an den aus Fotopaaren berechneten Punkten eichen, in einem 2,5-cm-Raster mitteln (rohe Tiefe zählt fünfzehnfach), Oberfläche herausziehen, je Quadrat 8 × 8 Farbpunkte aus den drei besten Fotos, deren Helligkeit vorher aneinander angeglichen wird. Gemessen an zurückgehaltenen Punkten zweier echter Scans: 2,0 cm mittlerer Abstand, 90 % unter 7,3 und 6,1 cm. Schwach bleiben kahle Wände (wellig, fleckig), Glas und Ränder.
- Erneutes Entwickeln ersetzt `room.ply` und `aligned/` erst, wenn der neue Raum fertig ist.
- Ein Scan braucht etwa 65 bis 140 MB. Unter 1,5 GB freiem Platz nimmt der Computer keine neuen Scans an.
- Last und Temperatur der Grafikkarte gibt es bisher nur unter Linux mit AMD (`amdgpu`), die Prozessorlast nur unter Linux. Fehlt ein Wert, zeigt die Seite ihn nicht.

## Schutz der Browser-Seite

Sie lauscht nur auf `127.0.0.1` und hat bewusst keine Anmeldung, damit die Adresse fest bleibt. Fremde Webseiten sperrt sie über `Host`, `Origin` und `Sec-Fetch-Site` aus. **Grenze:** Jedes Programm und jeder andere Benutzer auf demselben Computer kann sie öffnen, also Räume sehen, löschen und Handys koppeln. Vor einer Veröffentlichung für geteilte Computer braucht sie eine Anmeldung.

## Autostart unter Linux (systemd-User-Unit)

Datei `~/.config/systemd/user/room-companion.service`:

```ini
[Unit]
Description=Room scan companion server
After=network-online.target

[Service]
ExecStart=%h/.local/bin/room-companion serve
Restart=on-failure
RestartSec=5

[Install]
WantedBy=default.target
```

Aktivieren:
```bash
systemctl --user daemon-reload
systemctl --user enable --now room-companion.service
```

## Hinweis zu Android 17 (API 37)

Mit `targetSdk 36` genügt `android.permission.INTERNET` im Manifest. Beim späteren Umstieg auf `targetSdk 37` verlangt Android 17 zusätzlich die Laufzeit-Berechtigung `ACCESS_LOCAL_NETWORK` für lokale LAN-Verbindungen (sonst laufen lokale TCP-Verbindungen in einen Timeout und der Computer wirkt „offline“).
