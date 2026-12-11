#!/usr/bin/env python3
"""Draws Resources/FoldMirroring.icns (Fold Mirroring's app icon): an open Fold on FoldSync's blue.

Needs Pillow. The .icns holds PNG images only (ic07..ic14), which macOS 10.7+ reads.
Run from mac/: python3 scripts/make-mirroring-icon.py
"""
import io
import struct
from PIL import Image, ImageDraw, ImageFilter

S = 1024


def draw() -> Image.Image:
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    # Shadow under the squircle-ish tile (macOS icon grid: 824 px tile, 100 px margin).
    sh = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle((100, 110, 924, 934), 185, fill=(0, 0, 0, 72))
    img.alpha_composite(sh.filter(ImageFilter.GaussianBlur(14)))
    # Vertical gradient, FoldSync's palette shifted toward indigo so the two icons are told apart.
    grad = Image.new("RGBA", (S, S))
    gd = ImageDraw.Draw(grad)
    top, bottom = (106, 120, 228), (44, 46, 120)
    for y in range(S):
        t = y / (S - 1)
        gd.line([(0, y), (S, y)], fill=tuple(int(a + (b - a) * t) for a, b in zip(top, bottom)) + (255,))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((100, 100, 924, 924), 185, fill=255)
    img.paste(grad, (0, 0), mask)

    # An open Fold: two panels around a hinge, white outline, dark "screen" with a soft glow.
    fold = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(fold)
    x0, y0, x1, y1 = 262, 292, 762, 732
    d.rounded_rectangle((x0, y0, x1, y1), 56, fill=(255, 255, 255, 255))
    d.rounded_rectangle((x0 + 26, y0 + 26, x1 - 26, y1 - 26), 34, fill=(30, 34, 82, 255))
    mid = (x0 + x1) // 2
    d.line([(mid, y0 + 26), (mid, y1 - 26)], fill=(255, 255, 255, 200), width=8)
    # Two "windows" on the screen, hinting at the mirrored screen.
    d.rounded_rectangle((x0 + 62, y0 + 66, mid - 36, y1 - 66), 18, fill=(120, 150, 240, 255))
    d.rounded_rectangle((mid + 36, y0 + 66, x1 - 62, y0 + 200), 18, fill=(160, 184, 250, 255))
    d.rounded_rectangle((mid + 36, y0 + 230, x1 - 62, y1 - 66), 18, fill=(98, 124, 222, 255))
    glow = fold.filter(ImageFilter.GaussianBlur(10))
    shadow = Image.new("RGBA", (S, S), (10, 16, 60, 0))
    shadow.putalpha(glow.getchannel("A").point(lambda a: a * 90 // 255))
    img.alpha_composite(shadow, (0, 8))
    img.alpha_composite(fold)
    return img


def icns(img: Image.Image) -> bytes:
    entries = [(b"ic07", 128), (b"ic08", 256), (b"ic09", 512), (b"ic10", 1024),
               (b"ic11", 32), (b"ic12", 64), (b"ic13", 256), (b"ic14", 512)]
    body = b""
    for kind, size in entries:
        buf = io.BytesIO()
        img.resize((size, size), Image.LANCZOS).save(buf, "PNG")
        data = buf.getvalue()
        body += kind + struct.pack(">I", len(data) + 8) + data
    return b"icns" + struct.pack(">I", len(body) + 8) + body


if __name__ == "__main__":
    image = draw()
    image.save("Resources/FoldMirroring-icon.png")
    with open("Resources/FoldMirroring.icns", "wb") as f:
        f.write(icns(image))
    print("wrote Resources/FoldMirroring.icns")
