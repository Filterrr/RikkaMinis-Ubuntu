"""Shared builders for the seagull UI concept sheets."""
import html

# ---------------------------------------------------------------- seagull art
BIRD_PATHS = [
    "M539 526 C621 443 696 360 763 278 C725 421 648 512 557 567 Z",
    "M487 572 C470 489 423 386 310 267 C437 296 537 386 566 481 L579 544 L538 594 Z",
    "M309 648 L437 570 C494 554 546 560 590 534 C629 509 644 470 680 464 C703 459 722 467 736 484 L786 499 L735 508 C709 541 678 573 634 594 C574 619 497 620 430 618 L330 677 L343 648 L304 662 Z",
]
BIRD_GRAD = [
    ("#6F8187", "#374E58", "#536971", "#344C57"),
    ("#536B74", "#243D4A", "#3C5864", "#203844"),
    ("#425C69", "#203B49", "#324F5D", "#19323E"),
]


def bird(uid, cls="bird", mono=None, crop="250 220 580 520"):
    """The selected P2 seagull, cropped. mono=<color> flattens it."""
    defs, paths = [], []
    for i, (p, g) in enumerate(zip(BIRD_PATHS, BIRD_GRAD)):
        if mono:
            fill = mono
        else:
            gid = f"bg-{uid}-{i}"
            defs.append(
                f'<linearGradient id="{gid}" x1="0" y1="0" x2="1" y2=".15">'
                f'<stop offset="0" stop-color="{g[0]}"/><stop offset=".4" stop-color="{g[1]}"/>'
                f'<stop offset=".69" stop-color="{g[2]}"/><stop offset="1" stop-color="{g[3]}"/></linearGradient>'
            )
            fill = f"url(#{gid})"
        paths.append(f'<path d="{p}" fill="{fill}"/>')
    return (
        f'<svg class="{cls}" viewBox="{crop}" xmlns="http://www.w3.org/2000/svg">'
        f'<defs>{"".join(defs)}</defs>'
        f'<g transform="translate(512 512) scale(1.17) translate(-540 -475)">{"".join(paths)}</g></svg>'
    )


# ---------------------------------------------------------------------- icons
def ic(name, size=22, sw=1.7):
    """Minimal stroked icons, 24x24 grid."""
    p = {
        "menu": '<path d="M4 7h16M4 12h16M4 17h10"/>',
        "plus": '<path d="M12 5v14M5 12h14"/>',
        "more": '<circle cx="5" cy="12" r="1.4"/><circle cx="12" cy="12" r="1.4"/><circle cx="19" cy="12" r="1.4"/>',
        "search": '<circle cx="11" cy="11" r="6.2"/><path d="M16 16l4 4"/>',
        "send": '<path d="M12 19V5M6 11l6-6 6 6"/>',
        "mic": '<rect x="9.2" y="3" width="5.6" height="10.5" rx="2.8"/><path d="M5.5 11.5a6.5 6.5 0 0013 0M12 18v3"/>',
        "chevron": '<path d="M9 5l7 7-7 7"/>',
        "back": '<path d="M15 5l-7 7 7 7"/>',
        "close": '<path d="M6 6l12 12M18 6L6 18"/>',
        "pin": '<path d="M9 3h6l-1 6 4 4H6l4-4-1-6z"/><path d="M12 13v7"/>',
        "globe": '<circle cx="12" cy="12" r="8.4"/><path d="M3.6 12h16.8M12 3.6c2.4 2.6 3.6 5.4 3.6 8.4s-1.2 5.8-3.6 8.4c-2.4-2.6-3.6-5.4-3.6-8.4S9.6 6.2 12 3.6z"/>',
        "cpu": '<rect x="6.5" y="6.5" width="11" height="11" rx="2.5"/><path d="M10 3v3M14 3v3M10 18v3M14 18v3M3 10h3M3 14h3M18 10h3M18 14h3"/>',
        "spark": '<path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9L12 3z"/>',
        "clock": '<circle cx="12" cy="12" r="8.4"/><path d="M12 7.4V12l3.2 2"/>',
        "folder": '<path d="M3.5 7.5a2 2 0 012-2h4l2 2.4h7a2 2 0 012 2v7.6a2 2 0 01-2 2h-13a2 2 0 01-2-2z"/>',
        "terminal": '<rect x="3.2" y="4.6" width="17.6" height="14.8" rx="3"/><path d="M7.4 10l2.6 2.4-2.6 2.4M12.8 15h4"/>',
        "key": '<circle cx="8" cy="15.5" r="3.4"/><path d="M10.5 13L19 4.5M16 5.5l2.2 2.2M14 7.5l2.2 2.2"/>',
        "memory": '<path d="M12 3.6l7.4 4v8.8l-7.4 4-7.4-4V7.6z"/><path d="M12 8v8M8.4 10v4M15.6 10v4"/>',
        "palette": '<path d="M12 3.6c4.7 0 8.4 3.4 8.4 7.6 0 2.6-1.9 3.7-3.7 3.7h-1.4c-1 0-1.8.8-1.8 1.8 0 .5.2.9.2 1.4 0 1.3-1 2.3-2.3 2.3-4.5 0-8-3.7-8-8.1S7.3 3.6 12 3.6z"/><circle cx="8.6" cy="9.4" r="1"/><circle cx="12" cy="7.6" r="1"/><circle cx="15.4" cy="9.4" r="1"/>',
        "bot": '<rect x="4.4" y="7.4" width="15.2" height="11.6" rx="3.4"/><path d="M12 3.4v4M9 12.4h.01M15 12.4h.01M9.6 15.6h4.8"/>',
        "layers": '<path d="M12 3.6l8.4 4.2-8.4 4.2L3.6 7.8z"/><path d="M3.6 12.2l8.4 4.2 8.4-4.2M3.6 16.2l8.4 4.2 8.4-4.2"/>',
        "sliders": '<path d="M4 7h9M17 7h3M4 17h3M11 17h9"/><circle cx="15" cy="7" r="2"/><circle cx="9" cy="17" r="2"/>',
        "shield": '<path d="M12 3.4l7.2 2.8v5.6c0 4-3 7-7.2 8.8-4.2-1.8-7.2-4.8-7.2-8.8V6.2z"/>',
        "download": '<path d="M12 4v10M8 10.5l4 4 4-4M5 19h14"/>',
        "check": '<path d="M5 12.6l4.4 4.4L19 7.4"/>',
        "stop": '<rect x="7.4" y="7.4" width="9.2" height="9.2" rx="2"/>',
    }[name]
    return (
        f'<svg class="ic" width="{size}" height="{size}" viewBox="0 0 24 24" fill="none" '
        f'stroke="currentColor" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round">{p}</svg>'
    )


# --------------------------------------------------------------------- chrome
def statusbar():
    return (
        '<div class="statusbar"><span>9:41</span><span class="right">'
        '<span class="sig"><i></i><i></i><i></i><i></i></span>'
        '<span class="wifi"></span><span class="batt"><i></i></span></span></div>'
    )


def phone(inner, cls="", style=""):
    return (
        f'<div class="phone {cls}" style="{style}">{statusbar()}'
        f'<div class="screen">{inner}</div>'
        f'<div class="gesture"><i></i></div></div>'
    )


def slot(cap, body, sub=""):
    return f'<div class="slot"><div class="cap">{cap}</div>{body}</div>'


def head(eyebrow, title, sub, swatches):
    sw = "".join(
        f'<div class="sw"><i style="background:{c}"></i><span>{n}</span></div>' for n, c in swatches
    )
    return (
        f'<div class="pres-head"><div><div class="pres-eyebrow">{eyebrow}</div>'
        f'<h1>{title}</h1><div class="pres-sub">{sub}</div></div>'
        f'<div class="swatches">{sw}</div></div>'
    )


def page(title, css, body_cls, content):
    return f"""<!doctype html>
<html lang="zh-Hans"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{html.escape(title)}</title>
<link rel="stylesheet" href="css/base.css"><link rel="stylesheet" href="css/{css}">
</head><body class="pres {body_cls}">
{content}
</body></html>"""
