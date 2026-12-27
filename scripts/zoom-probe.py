"""Offline inspection for #380. Use on a stable scene with a high-contrast edge."""

import argparse
import io
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter, ImageOps


def edge_width(image):
    """Median 90–10% fall distance on high-contrast, locally flat transitions, in photo pixels."""
    pixels = np.asarray(image)
    widths = []
    for y in range(24, image.height - 56, 12):
        row = pixels[y:y + 12].mean(axis=0)
        x = 140 + np.argmax(row[140:-170] - row[170:-140])
        line = row[x - 65:x + 95]
        left, right = line[10:46], line[-46:-10]
        hi, lo = np.median(left), np.median(right)
        if hi - lo < 110 or max(np.std(left), np.std(right)) > 9:
            continue

        def cross(fraction):
            limit = lo + (hi - lo) * fraction
            j = 40 + np.argmax(line[40:120] < limit)
            if j == 40:
                return np.nan
            return j + (line[j] - limit) / (line[j - 1] - line[j])

        distance = cross(0.1) - cross(0.9)
        if distance > 0:
            widths.append(distance)
    return len(widths), np.median(widths) if widths else np.nan


def shift(view, photo):
    """Estimate translation only. Compare the central 60% of the view to the whole photo."""
    def edges(image):
        scaled = image.resize((360, 480))
        return np.asarray(scaled, dtype=float) - np.asarray(scaled.filter(ImageFilter.GaussianBlur(6)))

    a, b = edges(view), edges(photo)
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
    score = np.corrcoef(a[center].ravel(), aligned[center].ravel())[0, 1]
    return 100 * dx / w, 100 * dy / h, score


def horizontal_edge(image, box):
    """Measure a dark-to-light horizontal edge in a fixed region of the oriented original."""
    left, top, right, bottom = box
    if not (0 <= left < right <= image.width and 0 <= top < bottom <= image.height):
        raise ValueError("Edge box outside the photo")
    pixels = np.asarray(image.crop(box))
    widths = []
    # Average adjacent columns to reduce noise. Follow the edge independently in each strip.
    for x in range(0, pixels.shape[1] - 31, 32):
        col = pixels[:, x:x + 32].mean(axis=1)
        if len(col) < 180:
            break
        center = np.argmax(col[20:] - col[:-20]) + 10
        if not 80 < center < len(col) - 100:
            continue
        low = np.median(col[center - 35:center - 15])
        high = np.median(col[center + 50:center + 80])
        if high - low < 65:
            continue

        def cross(fraction):
            target = low + (high - low) * fraction
            above = np.flatnonzero(col[center - 20:center + 60] > target)
            if not above.size or above[0] == 0:
                return np.nan
            j = center - 20 + above[0]
            return j - 1 + (target - col[j - 1]) / (col[j] - col[j - 1])

        distance = cross(0.9) - cross(0.1)
        if distance > 0:
            widths.append(distance)
    return len(widths), np.median(widths) if widths else np.nan


def inspect(path, box=None):
    data = path.read_bytes()
    source = Image.open(io.BytesIO(data))
    photo = ImageOps.exif_transpose(source).convert("L")
    view = Image.open(path.with_suffix(".png")).convert("L")
    if not path.stem.endswith("A"):
        view = view.crop((216, 288, 504, 672))
    offset = data.rfind(b"\xff\xd8\xff")
    hdr = "missing"
    if offset > 0 and b"GainMap" in data and b"hdrgm" in data:
        gain = Image.open(io.BytesIO(data[offset:]))
        gain.load()
        hdr = f"{gain.width}x{gain.height}"
    dx, dy, score = shift(view, photo)
    count, width = horizontal_edge(photo, box) if box else edge_width(photo)
    print(f"{path.stem} {source.width}x{source.height} gain={hdr} "
          f"dx={dx:.2f}% dy={dy:.2f}% correlation={score:.3f} "
          f"edge_px={width:.2f} samples={count}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--horizontal", nargs=4, type=int, metavar=("LEFT", "TOP", "RIGHT", "BOTTOM"),
                        help="Measure the rising edge inside this box in oriented photo pixels.")
    args = parser.parse_args()
    folder = args.directory
    files = sorted(folder.glob("[0-9]*[ABC].jpg"), key=lambda p: int(p.stem[:-1]))
    if not files:
        parser.error("No probe photos found")
    for file in files:
        inspect(file, args.horizontal)
