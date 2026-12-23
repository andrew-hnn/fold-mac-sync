#!/usr/bin/env python3
"""Packs the app icons: Resources/<name>-icon.png -> Resources/<name>.icns.

FoldSync is Bridge's icon. The PNGs are 1024 px renders of the SVGs next to them (macOS icon grid: 824 px tile,
100 px margin). The glass look uses SVG filters, so render an edited SVG in a browser, not with sips.
Needs Pillow. The .icns holds PNG images only (ic07..ic14), which macOS 10.7+ reads.
Run from mac/: python3 scripts/make-icons.py
"""
import io
import struct
from PIL import Image

NAMES = ("FoldSync", "FoldMirroring")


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
    for name in NAMES:
        with open(f"Resources/{name}.icns", "wb") as f:
            f.write(icns(Image.open(f"Resources/{name}-icon.png").convert("RGBA")))
        print(f"wrote Resources/{name}.icns")
