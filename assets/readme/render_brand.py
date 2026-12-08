#!/usr/bin/env python3
"""Render the README banners from the checked-in launcher master (Pillow)."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import argparse

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent
ICON = ROOT / 'assets/launcher-p2/b1/b1_preview_1024.png'


def font(size, bold=False):
    base = Path('/usr/share/fonts/opensans')
    filename = 'OpenSans-SemiBold.ttf' if bold else 'OpenSans-Regular.ttf'
    candidates = [base / filename, Path('/usr/share/fonts/truetype/open-sans') / filename]
    for path in candidates:
        if path.exists():
            return ImageFont.truetype(str(path), size)
    raise SystemExit('Install Open Sans, or pass --font-dir containing OpenSans-*.ttf.')


def render(dark):
    bg, card, ink, mute, line, accent = (
        ('#101719', '#182124', '#E8EFEE', '#A0B6B8', '#30454A', '#6FC7C9')
        if dark else
        ('#F4F2EC', '#FBFAF6', '#16343F', '#536A6E', '#DADFD7', '#2E7A82')
    )
    im = Image.new('RGB', (1600, 480), bg)
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((1, 1, 1598, 478), radius=30, outline=line, width=2)
    # Quiet chart-paper rhythm; the real launcher master carries the brand.
    for x in range(1000, 1570, 48):
        for y in range(36, 440, 48):
            d.ellipse((x, y, x + 2, y + 2), fill=line)
    d.line((1050, 48, 1050, 430), fill=line, width=1)
    d.text((92, 51), 'ANDROID  /  UBUNTU  /  PERSONAL AI', font=font(19, True), fill=accent)
    d.text((88, 90), 'RikkaMinis', font=font(79, True), fill=ink)
    d.text((92, 203), 'Your AI. A real workspace.', font=font(39), fill=ink)
    d.text((94, 272), 'Models · Linux tools · Browser · Sub-agents', font=font(24), fill=mute)
    x = 94
    for label in ('Ubuntu 24.04', 'Android 8.0+', 'Bring your own model'):
        face = font(18, True)
        w = int(d.textlength(label, font=face)) + 36
        d.rounded_rectangle((x, 356, x + w, 401), radius=15, fill=card, outline=line, width=1)
        d.text((x + 18, 365), label, font=face, fill=accent)
        x += w + 14
    icon = Image.open(ICON).convert('RGBA').resize((298, 298), Image.Resampling.LANCZOS)
    mask = Image.new('L', icon.size)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 297, 297), radius=66, fill=255)
    im.paste(icon, (1160, 65), mask)
    d = ImageDraw.Draw(im)
    tag = 'UBUNTU EDITION'
    d.text((1309 - d.textlength(tag, font=font(18, True)) / 2, 392), tag,
           font=font(18, True), fill=mute)
    target = OUT / ('hero-dark.png' if dark else 'hero-light.png')
    im.save(target, optimize=True)
    print(target.name, im.size, target.stat().st_size)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--font-dir', type=Path)
    args = parser.parse_args()
    if args.font_dir:
        def font(size, bold=False):
            name = 'OpenSans-SemiBold.ttf' if bold else 'OpenSans-Regular.ttf'
            return ImageFont.truetype(str(args.font_dir / name), size)
    for dark in (False, True):
        render(dark)
