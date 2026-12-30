# Raumscan am eigenen Computer (`room-companion`, Issue #417)

`room-companion` ist das lokale Begleitprogramm für `:scan-prototype`. Es nimmt Rohscans verschlüsselt im eigenen Netz (Heim-WLAN oder Tailscale) entgegen, entwickelt sie mit `room-develop-worker` (`room-sfm` + Brush) auf der PC-GPU in rund 30 Sekunden und liefert die fertige Gaussian-Splat-`.ply` zurück an das Handy. Keine Cloud, keine fremden Server.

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

## Starten & Koppeln

```bash
# Server starten (Standard-Port 7420, erlaubt nur privates Netz & Tailscale 100.64.0.0/10)
room-companion serve

# In zweitem Terminal: Einmal-QR-Code + Link anzeigen (5 min gültig, Einmal-Nutzung)
room-companion pair
```

In der App **Room scan** auf **Computer → Pair** tippen und den QR-Code scannen (oder den kompletten `roomscan://pair?…`-Link einfügen). Beim Koppeln pinnt die App den SHA-256-Fingerprint des selbstsignierten TLS-Zertifikats – es gibt kein „Trust All“.

### Gekoppelte Geräte zurücksetzen
```bash
room-companion forget
```

### Fertige `.ply` direkt am PC im Browser ansehen
```bash
room-companion view Room-20261229-195613-604-3d.ply
```
Startet einen lokalen Viewer strikt auf `127.0.0.1` mit `Host`-Prüfung und Zufallstoken in der URL gegen DNS-Rebinding.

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
