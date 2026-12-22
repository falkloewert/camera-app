#!/usr/bin/env python3
"""Judges the acceptance facts and writes <out-dir>/report.md: one row per state, ROT / GELB / GRÜN.

Inputs in <out-dir>: device.jsonl (scripts/acceptance/run-device.sh) and ui-*.json
(scripts/acceptance/ui-walk.py). The allowed controls per mode come from the table in
docs/DESIGN-SYSTEM.md section 6.5a, the same table ControlMap is tested against.

Usage: scripts/acceptance/report.py <out-dir>
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RED, YELLOW, GREEN = "🔴", "🟡", "🟢"
SLOW_MOTION_PLAYBACK_FPS = 30
# Digital zoom beyond this on the active lens counts as visibly pixelated. Yellow, not red: Falk wants the range up to
# ZOOM_MAX although its end is digital only (#269).
DIGITAL_LIMIT = 2.5
# Slow motion detail as a share of normal video at 1x, measured like the device test (frame scaled to 480 px).
# Reference per capture rate, Google camera in the same scene on the Pixel 9 Pro (2026-12-01): 120 fps
# keeps 28 % (73 against video 261; this app 85). Below half of the reference counts as blurred. Rates
# without a reference stay yellow; add them here once measured (Google camera 1/8x for 240 fps).
SLOW_MOTION_REFERENCE = {120: 0.28}
# CameraStateReducer.MAX_ZOOM_BACK and MAX_ZOOM_FRONT.
ZOOM_MAX = {"BACK": 30.0, "FRONT": 10.0}
# Slow motion runs on the main sensor only: beyond this its detail says nothing about the capture.
SLOW_MOTION_SHARP_ZOOM = 2.0
# CaptureResult.CONTROL_AF_MODE_* and CONTROL_AF_STATE_* names.
AF_MODES = {0: "aus", 1: "auto", 2: "makro", 3: "video", 4: "foto", 5: "edof"}
AF_STATES = {0: "inaktiv", 1: "sucht", 2: "scharf", 3: "sucht", 4: "gesperrt", 5: "unscharf", 6: "unscharf"}


def control_map() -> dict[str, set[str]]:
    """Mode name -> allowed control names, parsed from DESIGN-SYSTEM.md."""
    doc = (ROOT / "docs/DESIGN-SYSTEM.md").read_text()
    table = doc.split("<!-- control-map:start -->")[1].split("<!-- control-map:end -->")[0].strip().splitlines()
    modes = re.findall(r"`(\w+)`", table[0])
    allowed = {m: set() for m in modes}
    for row in table[2:]:
        cells = [c.strip() for c in row.strip("|").split("|")]
        control = re.search(r"`(\w+)`", cells[0]).group(1)
        for mode, cell in zip(modes, cells[2:]):
            if cell == "✓":
                allowed[mode].add(control)
            elif cell == "grau":  # locked rail button (#160), tagged <CONTROL>_LOCKED
                allowed[mode].add(f"{control}_LOCKED")
    return allowed


def judge_device(row: dict, sharp_at_1x: dict, video_sharp: dict) -> tuple[str, list[str]]:
    notes, level = [], GREEN

    def flag(new, text):
        nonlocal level
        notes.append(text)
        if new == RED or (new == YELLOW and level == GREEN):
            level = new

    if "error" in row:
        return RED, [row["error"]]
    mode, zoom = row["mode"], row["zoom"]
    if row.get("bytes", 0) <= 0:
        flag(RED, "leere Datei")
    if row.get("luma") is not None and row["luma"] < 12:
        flag(RED, f"Bild schwarz (Helligkeit {row['luma']:.0f})")
    # Digital zoom on top of the active lens (its own magnification, in-sensor crops included); the Pixel
    # may stay on a wider lens in low light, that alone is fine, a big digital factor is what looks pixelated.
    got, lens_zoom = row.get("physicalKind"), row.get("physicalZoom")
    base = sharp_at_1x.get((row["lens"], mode, row.get("fps"), row.get("night")))
    if got == "ULTRA_WIDE" and zoom >= 1:
        # The Pixel picks the lens; the ultra wide cropped to 1x or more loses detail against the main sensor.
        flag(YELLOW, f"Ultraweit bei {zoom:g}× statt Hauptsensor")
    if lens_zoom:
        digital = zoom / lens_zoom
        if digital > DIGITAL_LIMIT:
            flag(YELLOW, f"{digital:.1f}× digital auf dem {got}-Sensor")
    elif not row.get("night") and row.get("physicalLenses"):
        # No active lens reported (high-speed session): the detail against 1x tells digital zoom apart.
        if base and row.get("sharpness") is not None and zoom >= 3 and row["sharpness"] < 0.1 * base:
            flag(YELLOW, f"vermutlich nur digital: Schärfe {row['sharpness']:.0f} gegen {base:.0f} bei 1×")
        else:
            flag(YELLOW, "aktives Objektiv nicht gemeldet")
    limit = ZOOM_MAX.get(row["lens"])
    if limit and (row.get("zoomMax") or 0) > limit + 0.05:
        flag(RED, f"Zoom bis {row['zoomMax']:g}× angeboten, erlaubt sind {limit:g}×")
    if mode != "PHOTO":
        dur = row.get("durationMs", 0)
        if mode == "VIDEO" and not 1300 <= dur <= 3000:
            flag(RED, f"Länge {dur} ms statt ca. 2 s")
        if mode == "SLOW_MOTION":
            video_1x = video_sharp.get((row["lens"], 1))
            reference = SLOW_MOTION_REFERENCE.get(row.get("fps"))
            if zoom <= SLOW_MOTION_SHARP_ZOOM and video_1x and row.get("sharpness") is not None:
                share = row["sharpness"] / video_1x
                if reference is None:
                    flag(YELLOW, f"{share:.0%} der Video-Schärfe (1×), keine Referenz für {row.get('fps')} fps")
                elif share < reference / 2:
                    flag(RED, f"unscharf: {share:.0%} der Video-Schärfe (1×), Google-Kamera {reference:.0%}")
                else:
                    notes.append(f"{share:.0%} der Video-Schärfe (1×), Google-Kamera {reference:.0%}")
            fps = row.get("fps") or 0
            want_ms = 2000 * fps / SLOW_MOTION_PLAYBACK_FPS
            if not 0.6 * want_ms <= dur <= 1.5 * want_ms:
                flag(RED, f"Länge {dur} ms statt ca. {want_ms:.0f} ms bei {fps} fps")
            if row.get("hasAudio"):
                flag(YELLOW, "Zeitlupe mit Tonspur")
        if mode == "TIME_LAPSE":
            want_ms = 6000 / (row.get("timeLapse") or 1)
            if not 0.4 * want_ms <= dur <= 2 * want_ms:
                flag(RED, f"Länge {dur} ms statt ca. {want_ms:.0f} ms")
    return level, notes


def describe(row: dict) -> str:
    extra = ""
    if row.get("fps"):
        extra = f" {row['fps']} fps"
    if row.get("timeLapse"):
        extra = f" {row['timeLapse']}×"
    if row.get("night"):
        extra = " Nacht"
    return f"{row['lens'].lower()} {row['mode'].lower()}{extra} @ {row.get('zoom', 0):g}×"


def facts(row: dict) -> str:
    parts = []
    if row.get("width"):
        mp = row["width"] * row["height"] / 1e6
        parts.append(f"{row['width']}×{row['height']}" + (f" ({mp:.1f} MP)" if row["mode"] == "PHOTO" else ""))
    if row.get("durationMs"):
        parts.append(f"{row['durationMs']} ms")
    if row.get("captureFps"):
        parts.append(f"capture {float(row['captureFps']):.0f} fps")
    if row.get("physicalKind"):
        parts.append(f"{row['physicalKind'].lower()} {row.get('physicalZoom') or 0:.1f}×")
    if row.get("luma") is not None:
        parts.append(f"L {row['luma']:.0f}")
    if row.get("sharpness") is not None:
        parts.append(f"Schärfe {row['sharpness']:.0f}")
    if row.get("afMode") is not None:
        parts.append(f"AF {AF_MODES.get(row['afMode'], row['afMode'])}/{AF_STATES.get(row.get('afState'), row.get('afState'))}"
                     f" {row.get('focusDiopters') or 0:.1f} dpt")
    if row.get("zoomMax"):
        parts.append(f"Zoom bis {row['zoomMax']:.1f}×")
    return ", ".join(parts)


def main():
    out = Path(sys.argv[1])
    lines = ["# Abnahme-Bericht", ""]
    counts = {RED: 0, YELLOW: 0, GREEN: 0}

    device = out / "device.jsonl"
    if device.exists():
        rows = [json.loads(line) for line in device.read_text().splitlines() if line.strip()]
        rows = [r for r in rows if r.get("kind") != "capabilities"]
        sharp = {(r["lens"], r["mode"], r.get("fps"), r.get("night")): r["sharpness"]
                 for r in rows if r.get("zoom") == 1 and r.get("sharpness")}
        video_sharp = {(r["lens"], r["zoom"]): r["sharpness"]
                       for r in rows if r.get("mode") == "VIDEO" and r.get("sharpness") and "error" not in r}
        lines += ["## Hardware (echtes Gerät)", ""]
        # A covered lens makes every row of that camera dark: the run says nothing about the app then.
        for lens in sorted({r["lens"] for r in rows}):
            lumas = [r["luma"] for r in rows if r["lens"] == lens and r.get("luma") is not None]
            if lumas and sum(v < 12 for v in lumas) > len(lumas) / 2:
                lines += [f"> {RED} **Lauf ungültig für {lens.lower()}:** {sum(v < 12 for v in lumas)} von {len(lumas)} "
                          "Aufnahmen schwarz, Kamera verdeckt oder im Dunkeln. Neu laufen lassen.", ""]
        lines += ["| | Zustand | Messwerte | Befund |", "|---|---|---|---|"]
        for r in rows:
            level, notes = judge_device(r, sharp, video_sharp)
            counts[level] += 1
            lines.append(f"| {level} | {describe(r)} | {facts(r)} | {'; '.join(notes)} |")
        lines.append("")

    allowed = control_map()
    for ui in sorted(out.glob("ui-*.json")):
        data = json.loads(ui.read_text())
        lines += [f"## Oberfläche ({data['serial']})", "", "| | Zustand | Sichtbar | Befund |", "|---|---|---|---|"]
        for s in data["states"]:
            if "error" in s:
                counts[RED] += 1
                lines.append(f"| {RED} | {s['lens']} {s['world']} | | {s['error']} |")
                continue
            shown = set(s["controls"])
            extra = shown - allowed.get(s["mode"], set())
            notes, level = [], GREEN
            if extra:
                level = RED
                notes.append("nicht erlaubt laut Landkarte: " + ", ".join(sorted(extra)))
            if "BRIGHTNESS" in allowed.get(s["mode"], set()) and "BRIGHTNESS" not in shown:
                level = level if level == RED else YELLOW
                notes.append("kein Helligkeitsregler nach Fokus-Tippen")
            counts[level] += 1
            lines.append(f"| {level} | {s['lens']} {s['mode']} | {', '.join(sorted(shown))} | {'; '.join(notes)} |")
        lines.append("")

    summary = f"**{counts[RED]} {RED} · {counts[YELLOW]} {YELLOW} · {counts[GREEN]} {GREEN}**"
    lines.insert(2, summary)
    lines.insert(3, "")
    (out / "report.md").write_text("\n".join(lines) + "\n")
    print(summary)


if __name__ == "__main__":
    main()
