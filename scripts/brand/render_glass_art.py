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

# sheet colours from back to front: (hollow, body, lip)
MODES = {
    "dark": dict(
        back=0x050814, shade=0.72, lip=0.62, glow=0.55,
        sheets=[(0x070C22, 0x14256E, 0x5C8DFF), (0x060B1F, 0x0F3A78, 0x58D0FF), (0x0B0A26, 0x2C2390, 0x9A8BFF),
                (0x070D26, 0x173AA6, 0x7DB2FF), (0x140815, 0x7A2A3C, 0xFFB08A), (0x080B22, 0x1B2A8C, 0x86A0FF),
                (0x05101F, 0x0E4C7E, 0x74E4FF), (0x0C0A28, 0x35279C, 0xB09CFF)]),
    "light": dict(
        back=0xDCE6FB, shade=0.17, lip=0.95, glow=0.75,
        sheets=[(0xC2D3F8, 0xDFE8FD, 0xFFFFFF), (0xB4DDF3, 0xD9F0FB, 0xFFFFFF), (0xCBC8F6, 0xE5E4FC, 0xFFFFFF),
                (0xB3CBFA, 0xD9E5FE, 0xFFFFFF), (0xF6C7B4, 0xFDE6DC, 0xFFFFFF), (0xBFD0FA, 0xE0E9FE, 0xFFFFFF),
                (0xACDDF0, 0xD6F0FA, 0xFFFFFF), (0xC8C6F7, 0xE6E5FD, 0xFFFFFF)]),
    "incognito": dict(
        back=0x0C0A11, shade=0.70, lip=0.50, glow=0.50,
        sheets=[(0x110E18, 0x342B47, 0xA996D8), (0x100E16, 0x2B2A44, 0x9AA3DA), (0x140E19, 0x432C52, 0xC79BE0),
                (0x100D17, 0x302A49, 0xA39ADC), (0x160D14, 0x55303F, 0xE6A5B4), (0x110E18, 0x352C50, 0xB2A2E6),
                (0x0E0F17, 0x293247, 0x9FBAD8), (0x140F1C, 0x40305A, 0xC5ABEE)]),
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
    n = 15
    for i in range(n):
        hollow, body, lip = (rgb(c) for c in m["sheets"][i % len(m["sheets"])])
        edge = (-0.14 + i * 0.178 + 0.085 * np.sin(u * (3.1 + 0.35 * np.sin(i * 1.7)) + i * 1.9)
                + 0.032 * np.sin(u * 7.3 + i * 2.6))
        # distance below the lip, corrected for the slope so that lines keep their width
        slope = np.gradient(edge, axis=1) * w * np.cos(a)
        d = (v - edge) / np.sqrt(1 + (slope * 1.1) ** 2)
        # the sheet's shadow on what lies behind it
        img *= (1 - m["shade"] * np.exp(np.minimum(d, 0) / 0.036))[..., None]
        depth = np.clip(d / 0.27, 0, 1)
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
