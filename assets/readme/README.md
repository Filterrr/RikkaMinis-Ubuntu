# README visual assets

These assets belong to the Android fork's repository homepage. They are not
screenshots of upstream iOS, and no personal source captures are checked in.

## Sources and edit policy

| Asset | Origin | Meaning |
| --- | --- | --- |
| `hero-light.png`, `hero-dark.png` | `render_brand.py` + `../launcher-p2/b1/b1_preview_1024.png` | README brand artwork, not app screenshots. |
| `chat-tasks.jpg`, `conversations.jpg`, `settings.jpg` | User-supplied Android captures from 2026-12-07 | Historical UI captures with opaque redactions and metadata removal. App/OS versions were not recorded. |
| `porcelain-night-design.jpg` | Existing Porcelain HTML design-study preview | **Not an Android screenshot**; explicitly identified as a design preview in both READMEs. Sources live under `docs/ui-porcelain/`. |

Real captures predate later UI refinements. Do not describe them as proof of
the latest build, device acceptance, or pixel-perfect design parity. In
particular the chat capture shows a test run with one failure, not a guarantee
of all-success execution. The night design includes illustrative conversation
content, not measured application statistics.

`prepare_screenshots.py` covers private titles, provider aliases, task text,
model/account labels and counts with **opaque, non-reversible solid fills**.
It then downsizes the output and writes a fresh RGB JPEG without copying EXIF
or ICC metadata. The conversation image's right-hand background is covered
because it contains another conversation. No sensitive content is retained
in an image layer or appended metadata. Source JPEGs, session exports and
conversation logs must never be added to this directory.

`screenshots.json` records output dimensions, source/output SHA-256 values and
redaction rectangles in original-image pixels. It deliberately excludes
session IDs and conversation text. It allows source provenance to be checked
privately without publishing those sources.

## Regenerate

Use Python 3 with Pillow installed. Open Sans is required for the banner
(`fonts-open-sans` on most distributions, `fonts-open-sans` /
`fonts-liberation` on Alpine if you build there). If the
fonts live elsewhere, pass their directory with `--font-dir`.

```sh
python3 assets/readme/render_brand.py
python3 assets/readme/prepare_screenshots.py /path/to/private/source-captures
```

The screenshot command expects the three original filenames listed in its
source. Do not reconstruct or retouch app text to make a capture look like a
newer app. Replace it with a new, sanitized real capture instead, update its
date and provenance, and review the full-size outputs before publishing.

For a future refresh, prefer clean demo data and capture these Android pages:
chat, conversation drawer, settings, sub-agent details, plan mode and task
overlay. Request only permissions required for the capture; do not publish
private model credentials, notification content or personal conversations.

Images are referenced using repository-relative paths so they work on GitHub
branches, forks and offline checkouts. `<picture>` selects the appropriate
banner for the reader's light/dark theme; the light image is the fallback.
