"""Offline evaluation for the #380/#382 follow-up probes.

Usage:
  python3 scripts/zoom-followup.py quality DIR [DIR ...]
  python3 scripts/zoom-followup.py splits DIR [DIR ...]
  python3 scripts/zoom-followup.py align DIR [DIR ...]
  python3 scripts/zoom-followup.py heat DIR [DIR ...]

DIR are pulled probe directories (or camera app cache dirs). No paths are written to reports.
"""

import argparse
import io
import re
import statistics as st
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter, ImageOps


def edge_map(image, size=(360, 480)):
    scaled = image.convert("L").resize(size)
    return np.asarray(scaled, dtype=float) - np.asarray(scaled.filter(ImageFilter.GaussianBlur(6)))


def align_shift(reference, image):
    a, b = edge_map(reference), edge_map(image)
    h, w = a.shape
    dh, dw = h // 5, w // 5
    a[:dh] = a[-dh:] = a[:, :dw] = a[:, -dw:] = 0
    corr = np.fft.irfft2(np.fft.rfft2(b) * np.fft.rfft2(a).conj())
    dy, dx = np.unravel_index(corr.argmax(), corr.shape)
    if dy > h // 2:
        dy -= h
    if dx > w // 2:
        dx -= w
    aligned = np.roll(b, (-dy, -dx), (0, 1))
    center = np.s_[dh:-dh, dw:-dw]
    score = float(np.corrcoef(a[center].ravel(), aligned[center].ravel())[0, 1])
    return 100 * dx / w, 100 * dy / h, score


def hdr_size(data):
    offset = data.rfind(b"\xff\xd8\xff")
    if offset > 0 and b"GainMap" in data and b"hdrgm" in data:
        gain = Image.open(io.BytesIO(data[offset:]))
        gain.load()
        return f"{gain.width}x{gain.height}"
    return "missing"


def sharpness(gray):
    arr = np.asarray(gray, dtype=float)
    h, w = arr.shape
    top, bottom = h // 4, h - h // 4
    left, right = w // 4, w - w // 4
    c = arr[top:bottom, left:right]
    lap = 4 * c - np.roll(c, 1, 0) - np.roll(c, -1, 0) - np.roll(c, 1, 1) - np.roll(c, -1, 1)
    gy, gx = np.gradient(c)
    grad = np.sqrt(gx * gx + gy * gy)
    return float(np.var(lap)), float(np.mean(grad))


def parse_fields(line):
    result = {}
    m = re.search(r"\bfile=(\S+)", line)
    if m:
        result["file"] = m.group(1)
    m = re.search(r"\bvariant=([DLABC])\b", line)
    if m:
        result["variant"] = m.group(1)
    for key in ("start", "completed", "received", "save", "thermal", "thermalBefore",
                "mainUpdates", "cornerUpdates"):
        m = re.search(rf"\b{key}=(-?\d+|[A-Z])", line)
        if m:
            result[key] = m.group(1)
    for block in ("result", "ready", "still", "before"):
        m = re.search(rf"\b{block}=\[?([^\]]*)", line)
        if m:
            inside = m.group(1)
            for key in ("z", "active", "mm", "iso", "ns", "af", "ae", "awb", "focus"):
                x = re.search(rf"\b{key}=([^\s]+)", inside)
                if x:
                    result[f"{block}_{key}"] = x.group(1)
    for key in ("heat", "temp", "headroom", "battery", "uA"):
        m = re.search(rf"\b{key}=([^\s]+)", line)
        if m:
            result[key] = m.group(1)
    return result


def files_for(directory):
    txt = directory / "result.txt"
    lines = txt.read_text().splitlines() if txt.exists() else []
    shots = {}
    for line in lines:
        if " quality shot=" in line:
            fields = parse_fields(line)
            name = fields.get("file")
            if name:
                shots[name] = fields
        elif re.search(r"^\d+ \d+[A-L] ", line) or re.search(r"^\d+\.\d+ \d+[A-L] ", line):
            # CameraX ZoomProbeTest lines have "<time> <index><variant> ..."
            m = re.search(r"\s(\d+[A-Z]) frames=", line)
            if m:
                name = f"{m.group(1)}.jpg"
                shots.setdefault(name, parse_fields(line))
    return shots, lines


def quality(dirs):
    items = []
    for directory in dirs:
        shots, _ = files_for(directory)
        jpgs = sorted(directory.glob("*.jpg"))
        for path in jpgs:
            variant = path.stem[-1]
            data = path.read_bytes()
            source = Image.open(io.BytesIO(data))
            oriented = ImageOps.exif_transpose(source)
            gray_full = oriented.convert("L")
            gray = gray_full.resize((768, 1024), Image.Resampling.LANCZOS)
            brightness = float(np.asarray(gray).mean())
            fields = dict(shots.get(path.name, {}))
            fields.setdefault("variant", variant)
            fields.setdefault("file", path.name)
            fields["bytes"] = len(data)
            fields["width"], fields["height"] = oriented.size
            fields["hdr"] = hdr_size(data)
            fields["brightness"] = brightness
            fields["_gray"] = gray_full
            fields["_image"] = source
            records_sharp = sharpness(gray_full.resize((1020, 768)))
            fields["sharp_lap"], fields["sharp_grad"] = records_sharp
            if "_dir" not in fields:
                fields["_dir"] = directory.name
            items.append(fields)
    if not items:
        print("No JPEGs found")
        return
    ref = items[0]["_image"]
    for item in items:
        dx, dy, score = align_shift(ref, item["_image"])
        item["dx"], item["dy"], item["align_score"] = dx, dy, score
    print(f"files={len(items)} reference={items[0]['_dir']}/{items[0]['file']}")
    for item in items:
        print(f"{item['file']:>8} v={item['variant']} {item['width']}x{item['height']} hdr={item['hdr']} "
              f"bytes={item['bytes']} gray={item['brightness']:.1f} lap={item['sharp_lap']:.1f} "
              f"grad={item['sharp_grad']:.2f} shift=({item['dx']:+.2f}%,{item['dy']:+.2f}%) "
              f"start={item.get('start','-')} save/recv={item.get('save', item.get('received','-'))} "
              f"af={item.get('result_af', item.get('still_af','-'))} ae={item.get('result_ae','-')} "
              f"zoom={item.get('result_z', item.get('still_z','-'))} iso={item.get('result_iso', item.get('still_iso','-'))} "
              f"ns={item.get('result_ns', item.get('still_ns','-'))} thermal={item.get('thermal', item.get('thermalBefore','-'))}")
    print("\nsummary")
    variants = sorted({i["variant"] for i in items})
    for variant in variants:
        group = [i for i in items if i["variant"] == variant]
        def values(*keys):
            out = []
            for i in group:
                for key in keys:
                    v = i.get(key)
                    if v is None or str(v) in ("", "null", "None", "-"):
                        continue
                    try:
                        out.append(float(str(v).replace(",", ".")))
                    except ValueError:
                        continue
                    break
            return out
        def med(*keys):
            vals = values(*keys)
            return st.median(vals) if vals else float("nan")
        def span(*keys):
            vals = values(*keys)
            return (min(vals), max(vals)) if vals else (float("nan"), float("nan"))
        starts = values("start")
        saves = values("received", "save")
        afters = sorted({i.get("result_af", i.get("still_af", i.get("ready_af", i.get("before_af", "-")))) for i in group})
        aes = sorted({i.get("result_ae", i.get("ready_ae", i.get("before_ae", "-"))) for i in group})
        thermals = sorted({i.get("thermal", i.get("thermalBefore", "-")) for i in group})
        zooms = sorted({i.get("result_z", i.get("ready_z", i.get("before_z", "-"))) for i in group})
        print(f"{variant}: n={len(group)} hdr={sorted({i['hdr'] for i in group})} "
              f"gray={med('brightness'):.1f} lap={med('sharp_lap'):.1f} grad={med('sharp_grad'):.2f} "
              f"startMs={med('start'):.0f} ({span('start')[0]:.0f}-{span('start')[1]:.0f}) "
              f"recvMs={med('received', 'save'):.0f} ({span('received', 'save')[0]:.0f}-{span('received', 'save')[1]:.0f}) "
              f"af={afters} ae={aes} thermal={thermals} zoom={zooms} "
              f"bytes={med('bytes'):.0f}")
        if len(starts) > 1:
            print(f"   start span {min(starts):.0f}-{max(starts):.0f} ms")


def parse_split_summary(lines):
    rows = []
    for line in lines:
        if " split=" not in line:
            continue
        fields = parse_fields(line)
        pattern = re.search(r"split=(\S+)", line).group(1)
        ms = int(re.search(r"ms=(\d+)", line).group(1))
        main_n = int(re.search(r"\bmain=(\d+)", line).group(1))
        corner_n = int(re.search(r"corner=(\d+)", line).group(1))
        main_fps = float(re.search(r"mainFps=([\d.,]+)", line).group(1).replace(",", "."))
        corner_fps = float(re.search(r"cornerFps=([\d.,]+)", line).group(1).replace(",", "."))
        failures = int(re.search(r"failures=(\d+)", line).group(1))
        thermal = re.search(r"heat=(\d+)", line).group(1)
        rows.append((pattern, ms, main_n, corner_n, main_fps, corner_fps, failures, thermal, fields))
    return rows


def splits(dirs):
    for directory in dirs:
        txt = directory / "result.txt"
        lines = txt.read_text().splitlines() if txt.exists() else []
        rows = parse_split_summary(lines)
        print(f"== {directory.name}")
        if not rows:
            print("no split lines")
        for pattern, ms, main_n, corner_n, main_fps, corner_fps, failures, thermal, fields in rows:
            safe = re.sub(r"[^A-Za-z0-9]+", "_", pattern)
            def times(view):
                p = directory / f"split-{safe}-{view}.txt"
                if not p.exists():
                    return []
                return [int(x) for x in p.read_text().split() if x.strip()]
            def stats(view):
                ts = sorted(times(view))
                gaps = [b - a for a, b in zip([0] + ts, ts + [ms])]
                intervals = [b - a for a, b in zip(ts, ts[1:])]
                p95g = float(np.percentile(gaps, 95)) if gaps else float("nan")
                p95i = float(np.percentile(intervals, 95)) if intervals else float("nan")
                return (max(gaps) if gaps else 0, p95g, max(intervals) if intervals else 0, p95i)
            mg, mpg, mi, mpi = stats("main")
            cg, cpg, ci, cpi = stats("corner")
            print(f"{pattern:>8} main={main_n} corner={corner_n} fps={main_fps:.2f}/{corner_fps:.2f} "
                  f"main(maxGap={mg} p95Gap={mpg:.1f} maxInt={mi} p95Int={mpi:.1f}) "
                  f"corner(maxGap={cg} p95Gap={cpg:.1f} maxInt={ci} p95Int={cpi:.1f}) "
                  f"failures={failures} heat={thermal}")


def align(dirs):
    for directory in dirs:
        txt = directory / "result.txt"
        lines = txt.read_text().splitlines() if txt.exists() else []
        print(f"== {directory.name}")
        pairs = sorted({int(m.group(1)) for line in lines if (m := re.search(r"pair=(\d+)", line))})
        if not pairs:
            print("no pairs")
        scores = []
        shifted_scores = []
        for i in pairs:
            main = Image.open(directory / f"pair{i}-main.png").convert("L")
            corner = Image.open(directory / f"pair{i}-corner.png").convert("L")
            w, h = corner.size
            cw, ch = int(round(w * 0.4)), int(round(h * 0.4))
            left, top = (w - cw) // 2, (h - ch) // 2
            crop = corner.crop((left, top, left + cw, top + ch)).resize(main.size, Image.Resampling.BICUBIC)
            em, ec = edge_map(main), edge_map(crop)
            corr = float(np.corrcoef(em.ravel(), ec.ravel())[0, 1])
            whole = edge_map(corner.resize(main.size, Image.Resampling.BICUBIC))
            corr_whole = float(np.corrcoef(em.ravel(), whole.ravel())[0, 1])
            dx, dy, shifted = align_shift(crop, main)
            scores.append(corr)
            shifted_scores.append(shifted)
            print(f"pair={i} center40_corr={corr:.3f} shifted_corr={shifted:.3f} "
                  f"whole_corr={corr_whole:.3f} shift=({dx:+.2f}%,{dy:+.2f}%)")
        if scores:
            print(f"median center40_corr={st.median(scores):.3f} median shifted_corr={st.median(shifted_scores):.3f} "
                  f"max shifted_corr={max(shifted_scores):.3f}")


def heat(dirs):
    for directory in dirs:
        txt = directory / "result.txt"
        lines = txt.read_text().splitlines() if txt.exists() else []
        print(f"== {directory.name}")
        start_line = next((l for l in lines if "heat start" in l or "start zoom=" in l), None)
        if start_line:
            print(start_line.split(" ", 1)[1] if " " in start_line else start_line)
        max_heat, max_temp, first_warm, end_temp, start_temp, battery0, battery1 = -1, None, None, None, None, None, None
        saved = stopped = None
        for line in lines:
            h = re.search(r"heat=(\d+)", line)
            if h:
                max_heat = max(max_heat, int(h.group(1)))
                if int(h.group(1)) >= 1 and first_warm is None:
                    t = re.search(r"\bt=(\d+)", line)
                    first_warm = (int(t.group(1)) if t else line.split(" ")[0])
            temp = re.search(r"temp=(-?\d+|null)", line)
            if temp and temp.group(1) != "null":
                v = int(temp.group(1)) / 10.0
                if start_temp is None:
                    start_temp = v
                end_temp = v
                max_temp = v if max_temp is None else max(max_temp, v)
            bat = re.search(r"battery=(\d+)", line)
            if bat:
                v = int(bat.group(1))
                if battery0 is None:
                    battery0 = v
                battery1 = v
            if "heat shotAt=" in line:
                saved = "saved=yes" in line
                stopped = re.search(r"overviewStopped=(\w+)", line).group(1) if "overviewStopped=" in line else None
            if "heat summary" in line or " summary " in line or "start zoom=" in line:
                print(line.split(" ", 1)[1] if not line[0].isdigit() else re.sub(r"^\d+\s+", "", line))
            if "afterClose" in line:
                print(re.sub(r"^\d+\s+", "", line))
        print(f"maxHeat={max_heat} firstWarmAt={first_warm} temp={start_temp}->{end_temp} maxTemp={max_temp} "
              f"battery={battery0}->{battery1} shotSaved={saved} overviewStopped={stopped}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["quality", "splits", "align", "heat"])
    parser.add_argument("dirs", nargs="+", type=Path)
    args = parser.parse_args()
    {"quality": quality, "splits": splits, "align": align, "heat": heat}[args.mode](args.dirs)
