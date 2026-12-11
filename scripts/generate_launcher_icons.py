#!/usr/bin/env python3
"""
Velo launcher icons from the brand artwork in scripts/brand/:
- velo_logo.png          1024x1024 rounded tile (dark marble + white marble "VELO")
- velo_marble_dark.jpg   1024x1024 dark marble texture (tile background, full bleed)
- velo_wordmark.png      the "VELO" letters with alpha, cropped at (112, 392) of the 1024 design

Outputs (committed, so CI does not need Pillow):
- mipmap-<dpi>/ic_launcher.png         legacy square tile
- mipmap-<dpi>/ic_launcher_round.png   legacy round icon
- mipmap-<dpi>/ic_launcher_bg.png      adaptive background layer (108dp)
- mipmap-<dpi>/ic_launcher_fg.png      adaptive foreground layer (108dp, letters inside the safe zone)
- mipmap-anydpi-v26/ic_launcher{,_round}.xml
- drawable-nodpi/velo_logo.png         in-app brand mark (new tab page)
- assets/velo_icon.png                 pinned home-screen shortcut / update dialog icon
The work is skipped when scripts/.launcher_icons.stamp matches the brand files and outputs exist.
"""
import hashlib
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "res")
BRAND = os.path.join(ROOT, "scripts", "brand")
STAMP = os.path.join(ROOT, "scripts", ".launcher_icons.stamp")

DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
WORDMARK_ORIGIN = (112, 392)
DESIGN = 1024

ADAPTIVE_XML = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_bg"/>
    <foreground android:drawable="@mipmap/ic_launcher_fg"/>
</adaptive-icon>
"""


def outputs():
    out = []
    for d in DENSITIES:
        for n in ("ic_launcher", "ic_launcher_round", "ic_launcher_bg", "ic_launcher_fg"):
            out.append(os.path.join(RES, "mipmap-" + d, n + ".png"))
    out.append(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher.xml"))
    out.append(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher_round.xml"))
    out.append(os.path.join(RES, "drawable-nodpi", "velo_logo.png"))
    out.append(os.path.join(ROOT, "app", "assets", "velo_icon.png"))
    return out


def digest():
    h = hashlib.sha256()
    for name in sorted(os.listdir(BRAND)):
        with open(os.path.join(BRAND, name), "rb") as f:
            h.update(name.encode() + b"\0" + f.read())
    with open(os.path.abspath(__file__), "rb") as f:
        h.update(f.read())
    return h.hexdigest()[:16]


def render():
    from PIL import Image, ImageDraw

    logo = Image.open(os.path.join(BRAND, "velo_logo.png")).convert("RGBA")
    marble = Image.open(os.path.join(BRAND, "velo_marble_dark.jpg")).convert("RGBA")
    word = Image.open(os.path.join(BRAND, "velo_wordmark.png")).convert("RGBA")

    def wordmark_layer(canvas, scale, offset):
        """Letters of the 1024 design scaled by `scale` and shifted by `offset` px."""
        layer = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
        w = word.resize((max(1, round(word.width * scale)), max(1, round(word.height * scale))), Image.LANCZOS)
        x = round(WORDMARK_ORIGIN[0] * scale + offset)
        y = round(WORDMARK_ORIGIN[1] * scale + offset)
        layer.alpha_composite(w, (x, y))
        return layer

    def save(img, path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        img.save(path, optimize=True)

    for d, f in DENSITIES.items():
        folder = os.path.join(RES, "mipmap-" + d)
        legacy = round(48 * f)
        save(logo.resize((legacy, legacy), Image.LANCZOS), os.path.join(folder, "ic_launcher.png"))

        # Round: marble disc, letters at 84% of the tile size so they clear the circle.
        big = 1024
        disc = marble.copy()
        disc.alpha_composite(wordmark_layer(big, 0.84, big * 0.08))
        mask = Image.new("L", (big, big), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, big - 1, big - 1), fill=255)
        disc.putalpha(mask)
        save(disc.resize((legacy, legacy), Image.LANCZOS), os.path.join(folder, "ic_launcher_round.png"))

        # Adaptive layers (108dp): the 1024 design maps onto the visible 72dp centre.
        layer = round(108 * f)
        save(marble.resize((layer, layer), Image.LANCZOS).convert("RGB"), os.path.join(folder, "ic_launcher_bg.png"))
        big_layer = 1536  # 108/72 * 1024
        fg = wordmark_layer(big_layer, 1.0, (big_layer - DESIGN) / 2)
        save(fg.resize((layer, layer), Image.LANCZOS), os.path.join(folder, "ic_launcher_fg.png"))

    anydpi = os.path.join(RES, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    for n in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi, n), "w", encoding="utf-8") as fh:
            fh.write(ADAPTIVE_XML)

    save(logo.resize((288, 288), Image.LANCZOS), os.path.join(RES, "drawable-nodpi", "velo_logo.png"))
    save(logo.resize((256, 256), Image.LANCZOS), os.path.join(ROOT, "app", "assets", "velo_icon.png"))

    # The old vector globe icon must not linger.
    for old in ("ic_launcher_foreground.xml", "ic_launcher_background.xml"):
        p = os.path.join(RES, "drawable", old)
        if os.path.isfile(p):
            os.remove(p)


def main():
    want = digest()
    have_all = all(os.path.isfile(p) for p in outputs())
    if have_all and os.path.isfile(STAMP):
        with open(STAMP, encoding="utf-8") as fh:
            if fh.read().strip() == want:
                print("Launcher icons up to date (stamp %s)" % want)
                return 0
    try:
        import PIL  # noqa: F401
    except ImportError:
        if have_all:
            print("Pillow missing; keeping committed launcher icons")
            return 0
        print("Pillow is required to render the launcher icons", file=sys.stderr)
        return 1
    render()
    with open(STAMP, "w", encoding="utf-8") as fh:
        fh.write(want + "\n")
    print("Launcher icons rendered (stamp %s)" % want)
    return 0


if __name__ == "__main__":
    sys.exit(main())
