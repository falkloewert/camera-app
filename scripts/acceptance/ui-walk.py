#!/usr/bin/env python3
"""UI part of the acceptance test: walks the installed :app-v2 through every lens x world x mode on one
device (emulator or phone) via adb, reads which controls are on screen (test tags = ControlMap names, see
docs/DESIGN-SYSTEM.md section 6.5a) and takes a screenshot of each state, also with the focus sliders and
the settings sheet open.

Usage: scripts/acceptance/ui-walk.py <adb-serial> <out-dir>
Writes <out-dir>/ui-<serial>.json and PNGs; scripts/acceptance/report.py judges them.
"""
import json
import re
import subprocess
import sys
import time
from pathlib import Path

PKG = "de.falkloewert.cameraapp.v2.debug"
# TIMER (while off) and GRID sit behind the rail's arrow (#125, #136), the walk leaves it closed. *_LOCKED: grey rail buttons (#160).
CONTROLS = {"SLOW_MOTION_RATE", "TIME_LAPSE_FACTOR", "MIC_HINT", "BRIGHTNESS", "WARMTH", "ZOOM", "LENS_SWITCH",
            "SETTINGS", "LIGHT", "NIGHT", "DUAL", "FILMCHEN", "TIMER", "GRID", "PHOTO_ASPECT", "PHOTO_RESOLUTION", "VIDEO_QUALITY",
            "LIGHT_LOCKED", "NIGHT_LOCKED", "DUAL_LOCKED"}
# Rows of the settings sheet, only on screen while it is open.
SHEET_ROWS = {"PHOTO_ASPECT", "PHOTO_RESOLUTION", "VIDEO_QUALITY"}


class Device:
    def __init__(self, serial: str, adb: str):
        self.base = [adb, "-s", serial]

    def sh(self, *args: str) -> str:
        return subprocess.run(self.base + ["shell", *args], capture_output=True, text=True, timeout=60).stdout

    def screenshot(self, path: Path):
        path.write_bytes(subprocess.run(self.base + ["exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)

    def nodes(self) -> dict[str, tuple[int, int, int, int]]:
        """Resource id (test tag) -> bounds of every tagged node on screen."""
        self.sh("uiautomator", "dump", "/sdcard/acceptance-ui.xml")
        xml = self.sh("cat", "/sdcard/acceptance-ui.xml")
        found = {}
        for m in re.finditer(r'resource-id="([^"]+)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
            found.setdefault(m.group(1), tuple(int(v) for v in m.groups()[1:]))
        return found

    def tap(self, bounds):
        x0, y0, x1, y1 = bounds
        self.sh("input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))


def walk(dev: Device, out: Path, serial: str) -> list[dict]:
    # Screen on, no notification shade over the app (a pulled-down shade hid it on the Pixel).
    dev.sh("input", "keyevent", "KEYCODE_WAKEUP")
    dev.sh("cmd", "statusbar", "collapse")
    if "isKeyguardShowing=true" in dev.sh("dumpsys", "window"):
        sys.exit("device locked: unlock it and run again")
    dev.sh("am", "force-stop", PKG)
    dev.sh("am", "start", "-n", f"{PKG}/de.falkloewert.cameraapp.v2.MainActivity")
    for _ in range(30):
        if "world_PHOTO" in dev.nodes():
            break
        time.sleep(2)
    width, height = map(int, re.search(r"(\d+)x(\d+)", dev.sh("wm", "size")).groups())
    dp = int(re.search(r"(\d+)", dev.sh("wm", "density")).group(1)) / 160
    states = []
    safe = re.sub(r"\W", "_", serial)
    for lens in ("first", "second"):
        for world in ("PHOTO", "VIDEO"):
            nodes = dev.nodes()
            if f"world_{world}" not in nodes:
                states.append({"lens": lens, "world": world, "error": "world switch not found"})
                continue
            dev.tap(nodes[f"world_{world}"])
            time.sleep(3)
            nodes = dev.nodes()
            modes = sorted((k for k in nodes if k.startswith("mode_")), key=lambda k: nodes[k][0])
            for mode_tag in modes or [None]:
                if mode_tag:
                    dev.tap(dev.nodes()[mode_tag])
                    time.sleep(3)
                mode = mode_tag[5:].upper() if mode_tag else world
                shown = sorted(k for k in dev.nodes() if k in CONTROLS)
                shot = out / f"ui-{safe}-{lens}-{mode}.png"
                dev.screenshot(shot)
                # Focus tap in the upper middle of the viewfinder, away from all controls. uiautomator waits
                # for an idle screen; the sliders stay 5 s (#112) but a dump can take that long on a slow emulator,
                # so the brightness slider (left edge, lower half) is found by its tag and nudged: every move
                # starts the hold again.
                cx, cy = width // 2, height // 3
                for _ in range(3):  # slow emulators miss the first tap now and then
                    dev.sh("input", "tap", str(cx), str(cy))
                    time.sleep(1.0)
                    slider = dev.nodes().get("BRIGHTNESS")
                    if slider:
                        sx, sy = (slider[0] + slider[2]) // 2, (slider[1] + slider[3]) // 2
                        dev.sh("input", "swipe", str(sx), str(sy), str(sx), str(sy - int(30 * dp)), "300")
                        time.sleep(0.8)
                    focus = sorted(k for k in dev.nodes() if k in CONTROLS)
                    if "BRIGHTNESS" in focus:
                        break
                focus_shot = out / f"ui-{safe}-{lens}-{mode}-focus.png"
                dev.screenshot(focus_shot)
                # The nudge lasts (#112) and would tint every later state: the badge sets it back to neutral.
                badge = dev.nodes().get("ADJUSTMENTS")
                if badge:
                    dev.tap(badge)
                shots = [shot.name, focus_shot.name]
                sheet = []
                nodes = dev.nodes()
                if "SETTINGS" in nodes:
                    # The sheet slides in slowly on the emulator; BACK without an open sheet would leave the app.
                    dev.tap(nodes["SETTINGS"])
                    for _ in range(10):
                        sheet = sorted(k for k in dev.nodes() if k in SHEET_ROWS)
                        if sheet:
                            break
                        time.sleep(1)
                    if not sheet:
                        states.append({"lens": lens, "world": world, "error": f"{mode}: settings sheet did not open"})
                    else:
                        time.sleep(2)  # let the slide-in animation end before the screenshot
                        sheet_shot = out / f"ui-{safe}-{lens}-{mode}-settings.png"
                        dev.screenshot(sheet_shot)
                        shots.append(sheet_shot.name)
                        pro_tab = dev.nodes().get("SETTINGS_TAB_PRO")
                        if pro_tab:
                            dev.tap(pro_tab)
                            time.sleep(2)
                            sheet = sorted(set(sheet) | (SHEET_ROWS & set(dev.nodes())))
                            pro_shot = out / f"ui-{safe}-{lens}-{mode}-settings-pro.png"
                            dev.screenshot(pro_shot)
                            shots.append(pro_shot.name)
                        dev.sh("input", "keyevent", "KEYCODE_BACK")
                        for _ in range(10):
                            time.sleep(1)
                            if not SHEET_ROWS & set(dev.nodes()):
                                break
                states.append({
                    "lens": lens, "world": world, "mode": mode,
                    "controls": sorted(set(shown) | set(focus) | set(sheet)),
                    "screenshots": shots,
                })
        nodes = dev.nodes()
        if lens == "first":
            if "LENS_SWITCH" not in nodes:
                break
            dev.tap(nodes["world_PHOTO"])
            time.sleep(2)
            dev.tap(dev.nodes()["LENS_SWITCH"])
            time.sleep(4)
    return states


def main():
    serial, out = sys.argv[1], Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    adb = str(Path.home() / "bin" / "adb") if (Path.home() / "bin" / "adb").exists() else "adb"
    states = walk(Device(serial, adb), out, serial)
    target = out / f"ui-{re.sub(r'[^A-Za-z0-9]', '_', serial)}.json"
    target.write_text(json.dumps({"serial": serial, "states": states}, indent=1))
    print(f"{len(states)} UI states -> {target}")


if __name__ == "__main__":
    main()
