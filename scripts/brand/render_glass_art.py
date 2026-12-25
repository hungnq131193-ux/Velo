#!/usr/bin/env python3
"""Paints the picture behind Velo's glass (app/res/drawable-nodpi/velo_glass_*.webp).

Overlapping sheets of liquid, each with a lit lip and a shadow on the sheet below: a lens only shows when
there are sharp curved lines behind it to bend. Run by hand after changing the picture: needs numpy + Pillow.
"""
import os
import sys

import numpy as np
from PIL import Image

W, H, SS = 720, 1600, 2
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "res", "drawable-nodpi")

# One calm family of colours per picture (1.3.8): neighbours differ in depth, hardly in hue, and only the thin
# lit lips are crisp, so the eye rests while a lens still has lines to bend.
# sheet colours from back to front: (hollow, body, lip)
MODES = {
    "dark": dict(
        back=0x0A0F1B, shade=0.46, lip=0.58, glow=0.34,
        sheets=[(0x0C1322, 0x1A2B4C, 0x86A9E8), (0x0D1525, 0x20345A, 0x93B6F0), (0x0C1424, 0x1B3050, 0x86B4E4),
                (0x0E1528, 0x232F58, 0x9BADEE), (0x0C1322, 0x182A48, 0x84A8E2)]),
    "light": dict(
        back=0xE6EDF9, shade=0.105, lip=0.95, glow=0.70,
        sheets=[(0xD3DEF3, 0xECF2FC, 0xFFFFFF), (0xCBD9F2, 0xE6EEFB, 0xFFFFFF), (0xD0E0F2, 0xEAF3FB, 0xFFFFFF),
                (0xD2DAF3, 0xEBEFFC, 0xFFFFFF), (0xCDDBF1, 0xE8F0FB, 0xFFFFFF)]),
    "incognito": dict(
        back=0x0E0C14, shade=0.46, lip=0.46, glow=0.32,
        sheets=[(0x13111B, 0x2A2539, 0xA79CCB), (0x14121D, 0x302B42, 0xB1A6D6), (0x12111A, 0x272638, 0x9F9FCB),
                (0x15121D, 0x322A41, 0xB4A4D2), (0x13111B, 0x282437, 0xA69BCA)]),
}


def rgb(c):
    return np.array([c >> 16 & 255, c >> 8 & 255, c & 255], np.float32) / 255


def paint(mode):
    m = MODES[mode]
    w, h = W * SS, H * SS
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    x = (x + .5) / w
    y = (y + .5) / w
    # sheets sweep up to the right
    a = np.deg2rad(-31)
    u = x * np.cos(a) + y * np.sin(a)
    v = -x * np.sin(a) + y * np.cos(a)
    img = np.empty((h, w, 3), np.float32)
    img[:] = rgb(m["back"])
    n = 10
    for i in range(n):
        hollow, body, lip = (rgb(c) for c in m["sheets"][i % len(m["sheets"])])
        edge = (-0.16 + i * 0.262 + 0.105 * np.sin(u * (3.1 + 0.35 * np.sin(i * 1.7)) + i * 1.9)
                + 0.022 * np.sin(u * 6.1 + i * 2.6))
        # distance below the lip, corrected for the slope so that lines keep their width
        slope = np.gradient(edge, axis=1) * w * np.cos(a)
        d = (v - edge) / np.sqrt(1 + (slope * 1.1) ** 2)
        # the sheet's shadow on what lies behind it
        img *= (1 - m["shade"] * np.exp(np.minimum(d, 0) / 0.050))[..., None]
        depth = np.clip(d / 0.40, 0, 1)
        run = 0.5 + 0.5 * np.sin(u * 2.4 + i * 1.15)
        col = body + (hollow - body) * (depth ** 0.62)[..., None]
        # light gathers under the lip, then a crisp line runs along it
        col = col + (lip - col) * (m["glow"] * np.exp(-np.maximum(d, 0) / 0.020) * (0.25 + 0.75 * run))[..., None]
        line = np.exp(-((d - 0.0034) / 0.0024) ** 2) * (0.30 + 0.70 * run)
        col = col + (np.minimum(lip * 0.6 + 0.4, 1) - col) * (m["lip"] * line)[..., None]
        # a second, thinner reflection deeper in the sheet
        inner = np.exp(-((d - 0.052 - 0.014 * np.sin(u * 5 + i)) / 0.0045) ** 2) * run * run
        col = col + (lip - col) * (0.30 * m["lip"] * inner)[..., None]
        cover = np.clip(d * w + 0.5, 0, 1)[..., None]
        img = img + (col - img) * cover
    img = img.reshape(H, SS, W, SS, 3).mean((1, 3))
    img += np.random.default_rng(7).uniform(-.5, .5, img.shape) / 255  # no banding
    return Image.fromarray((np.clip(img, 0, 1) * 255 + .5).astype(np.uint8))


for name in sys.argv[1:] or MODES:
    p = os.path.join(OUT, "velo_glass_%s.webp" % name)
    paint(name).save(p, quality=82, method=6)
    print(p, os.path.getsize(p))
