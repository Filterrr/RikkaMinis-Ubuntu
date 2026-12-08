#!/usr/bin/env python3
"""Produce public, opaque-redacted UI images from private source captures.

Originals are deliberately NOT stored in the repository. Run with a directory
containing the three named source JPEGs. Pillow is the only dependency.
"""
from pathlib import Path
import argparse
import hashlib
import json
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parent
SPECS = [
    ('chat-tasks.jpg', '1000246984.jpg', [
        (250, 235, 850, 335), (250, 350, 850, 470),
        (220, 1000, 805, 1120), (220, 1170, 980, 1305),
        (160, 1510, 1020, 1640),
        (160, 2110, 1260, 2205), (160, 2370, 1260, 2475),
        (150, 2550, 1360, 2670),
        (220, 2700, 1320, 2830),
    ]),
    ('conversations.jpg', '1000246986.jpg', [
        (1190, 0, 1440, 3168),
        (70, 455, 1110, 525),
        (285, 1300, 1000, 1495),
        (285, 1760, 1000, 1975),
        (65, 2630, 945, 2840),
    ]),
    ('settings.jpg', '1000246987.jpg', []),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_dir', type=Path)
    args = parser.parse_args()
    manifest = {'capture_date': '2026-12-07', 'kind': 'historical Android captures',
                'notice': 'Cropped by the original capture; opaque redactions added. Not a latest-build verification.',
                'images': []}
    for target, source_name, masks in SPECS:
        source = args.source_dir / source_name
        raw = source.read_bytes()
        image = Image.open(source).convert('RGB')
        assert image.size == (1440, 3168), (source_name, image.size)
        d = ImageDraw.Draw(image)
        for left, top, right, bottom in masks:
            # No blur and no translucent overlay: covered source pixels are gone.
            d.rectangle((left, top, right, bottom), fill='#E7E8E1')
        image = image.resize((720, 1584), Image.Resampling.LANCZOS)
        # New RGB image and no EXIF/ICC arguments: do not propagate metadata.
        public = Image.new('RGB', image.size)
        public.paste(image)
        public.save(OUT / target, quality=91, optimize=True, progressive=True)
        item = {'file': target, 'source_sha256': hashlib.sha256(raw).hexdigest(),
                'size': list(public.size), 'opaque_redactions_source_px': masks,
                'sha256': hashlib.sha256((OUT / target).read_bytes()).hexdigest()}
        manifest['images'].append(item)
        print(target, (OUT / target).stat().st_size)
    (OUT / 'screenshots.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n')


if __name__ == '__main__':
    main()
