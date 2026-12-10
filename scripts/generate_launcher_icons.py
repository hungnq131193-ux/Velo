#!/usr/bin/env python3
"""
Deterministic pure-Python generator for the Velo Browser launcher icon (no external dependencies):
- Adaptive icon: app/res/mipmap-anydpi-v26/ic_launcher{,_round}.xml + vector background/foreground
- Legacy PNGs (square-rounded and round) for mdpi(48) .. xxxhdpi(192)

Mark: a white globe on a flat blue tile; two bold curved meridians form the "V" of Velo and two
shallow latitude arcs complete the globe. The PNGs are cached by a stamp of this script's source.
All geometry is in the 108x108 adaptive-icon viewport.
"""
import math
import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "res")

DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

BG = (0x15, 0x65, 0xC0)       # flat tile blue
WHITE = (0xFF, 0xFF, 0xFF)
BG_HEX = "#1565C0"

CX, CY = 54.0, 54.0
GLOBE_R = 25.0         # white globe disc
LINE_W = 3.0           # thin globe grid lines (tile colour)
ARM_W = 6.2            # the two bold meridians that form the "V"
BOTTOM = (CX, CY + GLOBE_R - 3.2)
ARMS = [
    ((CX - 12.5, CY - 20.0), (CX - 10.0, CY + 4.0)),   # (start near the upper rim, bezier control)
    ((CX + 12.5, CY - 20.0), (CX + 10.0, CY + 4.0)),
]
# Latitudes drawn as shallow arcs (perspective globe): (y at the centre, sag towards the rim)
LATITUDES = [(CY - 7.0, -3.0), (CY + 8.0, -3.6)]


def _bezier_points(p0, c, p1, n=40):
    pts = []
    for i in range(n + 1):
        t = i / float(n)
        a = (1 - t) * (1 - t)
        b = 2 * (1 - t) * t
        d = t * t
        pts.append((a * p0[0] + b * c[0] + d * p1[0], a * p0[1] + b * c[1] + d * p1[1]))
    return pts


ARM_POLYLINES = [_bezier_points(start, ctrl, BOTTOM) for start, ctrl in ARMS]


def _lat_polyline(yc, sag):
    half = GLOBE_R + 2.0
    p0 = (CX - half, yc + sag)
    p1 = (CX + half, yc + sag)
    ctrl = (CX, yc - sag)
    return _bezier_points(p0, ctrl, p1)


LAT_POLYLINES = [_lat_polyline(yc, sag) for yc, sag in LATITUDES]


def _dist_to_polyline(u, v, pts):
    best = 1e9
    for i in range(len(pts) - 1):
        ax, ay = pts[i]
        bx, by = pts[i + 1]
        dx, dy = bx - ax, by - ay
        l2 = dx * dx + dy * dy or 1e-9
        t = max(0.0, min(1.0, ((u - ax) * dx + (v - ay) * dy) / l2))
        px, py = ax + t * dx, ay + t * dy
        d = (u - px) ** 2 + (v - py) ** 2
        if d < best:
            best = d
    return math.sqrt(best)


def mark_color(u, v):
    """Colour of the mark at viewport point (u, v), or None (tile colour)."""
    if math.hypot(u - CX, v - CY) > GLOBE_R:
        return None
    for pl in ARM_POLYLINES:
        if _dist_to_polyline(u, v, pl) <= ARM_W / 2.0:
            return BG
    for pl in LAT_POLYLINES:
        if _dist_to_polyline(u, v, pl) <= LINE_W / 2.0:
            return BG
    return WHITE


def inside_badge(nx, ny, is_round):
    if is_round:
        dx = nx - 0.5
        dy = ny - 0.5
        return (dx * dx + dy * dy) <= (0.458 * 0.458)
    m = 0.06
    r = 0.22
    if nx < m or nx > 1.0 - m or ny < m or ny > 1.0 - m:
        return False
    cx = min(max(nx, m + r), 1.0 - m - r)
    cy = min(max(ny, m + r), 1.0 - m - r)
    dx = nx - cx
    dy = ny - cy
    return (dx * dx + dy * dy) <= (r * r)


def sample_pixel(nx, ny, is_round):
    if not inside_badge(nx, ny, is_round):
        return (0, 0, 0, 0)
    # The badge (88% of the PNG) shows the adaptive icon's visible 72/108 centre.
    u = CX + (nx - 0.5) / 0.88 * 72.0
    v = CY + (ny - 0.5) / 0.88 * 72.0
    c = mark_color(u, v)
    return (*(c if c is not None else BG), 255)


def encode_png(width, height, rgba_rows):
    raw = bytearray()
    for row in rgba_rows:
        raw.append(0)
        raw.extend(row)

    def chunk(tag, data):
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), 9)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")


def render_icon(size, is_round):
    ss = 4
    offsets = [(i + 0.5) / ss for i in range(ss)]
    rows = []
    for y in range(size):
        row = bytearray(size * 4)
        for x in range(size):
            ar = ag = ab = aa = 0
            for oy in offsets:
                ny = (y + oy) / size
                for ox in offsets:
                    nx = (x + ox) / size
                    r, g, b, a = sample_pixel(nx, ny, is_round)
                    if a:
                        ar += r * a
                        ag += g * a
                        ab += b * a
                        aa += a
            idx = x * 4
            if aa == 0:
                row[idx: idx + 4] = b"\x00\x00\x00\x00"
            else:
                row[idx] = min(255, ar // aa)
                row[idx + 1] = min(255, ag // aa)
                row[idx + 2] = min(255, ab // aa)
                row[idx + 3] = min(255, aa // (ss * ss))
        rows.append(row)
    return encode_png(size, size, rows)


def write_text(path, content):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)


def fmt(x):
    return ("%.2f" % x).rstrip("0").rstrip(".")


def foreground_xml():
    disc = "M%s,%s m%s,0 a%s,%s 0 1,0 %s,0 a%s,%s 0 1,0 %s,0z" % (
        fmt(CX), fmt(CY), fmt(-GLOBE_R), fmt(GLOBE_R), fmt(GLOBE_R), fmt(2 * GLOBE_R),
        fmt(GLOBE_R), fmt(GLOBE_R), fmt(-2 * GLOBE_R))

    def quad(p0, c, p1):
        return "M%s,%s Q%s,%s %s,%s" % (fmt(p0[0]), fmt(p0[1]), fmt(c[0]), fmt(c[1]), fmt(p1[0]), fmt(p1[1]))

    lats = []
    for yc, sag in LATITUDES:
        half = GLOBE_R + 2.0
        lats.append(quad((CX - half, yc + sag), (CX, yc - sag), (CX + half, yc + sag)))
    arms = [quad(st, ctrl, BOTTOM) for st, ctrl in ARMS]
    stroke = """        <path
            android:strokeColor="{c}"
            android:strokeWidth="{w}"
            android:strokeLineCap="round"
            android:pathData="{d}"/>"""
    body = "\n".join([stroke.format(c=BG_HEX, w=fmt(LINE_W), d=d) for d in lats]
                     + [stroke.format(c=BG_HEX, w=fmt(ARM_W), d=d) for d in arms])
    return """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#FFFFFF"
        android:pathData="{disc}"/>
    <group>
        <clip-path android:pathData="{disc}"/>
{body}
    </group>
</vector>
""".format(disc=disc, body=body)


def main():
    import hashlib
    with open(os.path.abspath(__file__), "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()[:16]
    stamp = os.path.join(ROOT, "scripts", ".launcher_icons.stamp")
    pngs = [os.path.join(RES, "mipmap-" + d, n) for d in DENSITIES for n in ("ic_launcher.png", "ic_launcher_round.png")]
    if os.path.isfile(stamp) and all(os.path.isfile(p) for p in pngs):
        with open(stamp, encoding="utf-8") as f:
            if f.read().strip() == digest:
                print("LAUNCHER_ICONS_UP_TO_DATE")
                return
    import hashlib
    with open(os.path.abspath(__file__), "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()[:16]
    stamp = os.path.join(ROOT, "scripts", ".launcher_icons.stamp")
    pngs = [os.path.join(RES, "mipmap-" + d, n) for d in DENSITIES for n in ("ic_launcher.png", "ic_launcher_round.png")]
    if os.path.isfile(stamp) and all(os.path.isfile(p) for p in pngs):
        with open(stamp, encoding="utf-8") as f:
            if f.read().strip() == digest:
                print("LAUNCHER_ICONS_UP_TO_DATE")
                return
    write_text(
        os.path.join(RES, "drawable", "ic_launcher_background.xml"),
        """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="%s"
        android:pathData="M0,0h108v108h-108z"/>
</vector>
""" % BG_HEX,
    )
    write_text(os.path.join(RES, "drawable", "ic_launcher_foreground.xml"), foreground_xml())
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background"/>
    <foreground android:drawable="@drawable/ic_launcher_foreground"/>
</adaptive-icon>
"""
    write_text(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher.xml"), adaptive_xml)
    write_text(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher_round.xml"), adaptive_xml)
    for dens, sz in DENSITIES.items():
        out_dir = os.path.join(RES, "mipmap-" + dens)
        os.makedirs(out_dir, exist_ok=True)
        with open(os.path.join(out_dir, "ic_launcher.png"), "wb") as f:
            f.write(render_icon(sz, is_round=False))
        with open(os.path.join(out_dir, "ic_launcher_round.png"), "wb") as f:
            f.write(render_icon(sz, is_round=True))
    write_text(stamp, digest + "\n")
    write_text(stamp, digest + "\n")
    print("LAUNCHER_ICONS_GENERATED")


if __name__ == "__main__":
    main()
