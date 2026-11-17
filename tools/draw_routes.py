"""Draw the route map for the README (docs/img/routes.png) from the stop lists.

Kentucky on the left, Springfield on the right, each laid out from its stops'
own map coordinates. Local lines run from each map's hub to their towns; the
express arcs over the top between the hubs; the Megabust arcs underneath
between the link towns.

    python tools/draw_routes.py [path to SpringfieldBusStops.lua]
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
KY = ROOT / "MapToMapBus/42/media/lua/shared/MapToMapBus/Stops/Vanilla_Kentucky.lua"
SGF = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT.parent / "springfield-pz" / "tools" / "SpringfieldBusStops.lua"
OUT = ROOT / "docs/img/routes.png"

COL = {"SlowHound": (120, 150, 200), "Trailwaze": (110, 170, 115), "Megabust": (215, 180, 80), "DoxsonSprint": (215, 120, 70)}
BG, INK, DIM = (28, 30, 34), (232, 230, 222), (160, 160, 152)
W, H = 1500, 820


def stops(path: Path):
    out = []
    pattern = r'^\t\{ "([a-z_]+)",\s+"([^"]+)",\s+(\d+), (\d+), \{([^}]*)\}(.*)\},$'
    for m in re.finditer(pattern, path.read_text(encoding="utf-8"), re.M):
        sid, name, x, y, lines, rest = m.groups()
        out.append({"id": sid, "name": name.split(" - ")[-1].replace(", KY", "").replace(", MO", ""),
                    "x": int(x), "y": int(y), "lines": re.findall(r'"(\w+)"', lines), "hub": rest.strip().endswith("true")})
    return out


def font(size):
    for f in ("arialbd.ttf", "arial.ttf", "DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(f, size)
        except OSError:
            continue
    return ImageFont.load_default()


def layout(ss, box):
    x0, y0, x1, y1 = box
    xs, ys = [s["x"] for s in ss], [s["y"] for s in ss]
    k = min((x1 - x0) / max(1, max(xs) - min(xs)), (y1 - y0) / max(1, max(ys) - min(ys)))
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    mx, my = (max(xs) + min(xs)) / 2, (max(ys) + min(ys)) / 2
    for s in ss:
        s["p"] = (cx + (s["x"] - mx) * k, cy + (s["y"] - my) * k)


def arc(d, a, b, cy, col, width, dashed=True):
    """A quadratic curve from a to b whose middle control point sits at height cy."""
    (ax, ay), (bx, by) = a, b
    cx = (ax + bx) / 2
    pts = [((1 - t) ** 2 * ax + 2 * (1 - t) * t * cx + t * t * bx, (1 - t) ** 2 * ay + 2 * (1 - t) * t * cy + t * t * by)
           for t in [i / 80 for i in range(81)]]
    for i in range(0, 80, 2 if dashed else 1):
        d.line([pts[i], pts[i + 1]], fill=col, width=width)


def main() -> int:
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    big, mid, small = font(30), font(20), font(15)
    ky, sg = stops(KY), stops(SGF)
    layout(ky, (80, 190, 560, 660))
    layout(sg, (860, 190, 1290, 660))
    d.text((80, 30), "Kentucky (vanilla)", font=big, fill=INK)
    d.text((860, 30), "Springfield, Missouri", font=big, fill=INK)
    groups = [ky, sg]
    hubs = [next(s for s in g if s["hub"]) for g in groups]
    links = [next(s for s in g if "Megabust" in s["lines"]) for g in groups]
    # Local lines: hub to each town on them.
    for g, hub in zip(groups, hubs):
        for s in g:
            if s is hub:
                continue
            for line in (l for l in s["lines"] if l in ("SlowHound", "Trailwaze")):
                d.line([hub["p"], s["p"]], fill=COL[line], width=3)
    arc(d, hubs[0]["p"], hubs[1]["p"], 10, COL["DoxsonSprint"], 6)
    arc(d, links[0]["p"], links[1]["p"], 820, COL["Megabust"], 4)

    placed = []

    def free(box):
        return all(box[2] < b[0] or box[0] > b[2] or box[3] < b[1] or box[1] > b[3] for b in placed)

    for g in groups:
        for s in g:
            x, y = s["p"]
            r = 13 if s["hub"] else 7
            ring = COL["Megabust"] if "Megabust" in s["lines"] else INK
            d.ellipse([x - r, y - r, x + r, y + r], fill=BG, outline=ring, width=4 if s["hub"] else 3)
            placed.append((x - r, y - r, x + r, y + r))
    for g in groups:
        for s in g:
            x, y = s["p"]
            r = 13 if s["hub"] else 7
            label = s["name"] + ("  (hub)" if s["hub"] else "")
            f = mid if s["hub"] else small
            w, h = d.textlength(label, font=f), (24 if s["hub"] else 18)
            box = None
            for ox, oy in ((r + 6, -h / 2), (-r - 6 - w, -h / 2), (-w / 2, r + 4), (-w / 2, -r - 4 - h), (r + 6, r), (r + 6, -r - h)):
                cand = (x + ox - 3, y + oy - 2, x + ox + w + 3, y + oy + h)
                if free(cand) and 8 < cand[0] and cand[2] < W - 8:
                    box = cand
                    break
            box = box or (x + r + 3, y - h / 2 - 2, x + r + w + 9, y + h / 2)
            placed.append(box)
            d.rectangle(box, fill=BG)
            d.text((box[0] + 3, box[1] + 1), label, font=f, fill=INK if s["hub"] else DIM)

    ly = 770
    items = [("Doxson Sprint: express, hub to hub", "DoxsonSprint", True), ("Megabust: link towns, between maps", "Megabust", True),
             ("Slow Hound: local", "SlowHound", False), ("Trailwaze: local", "Trailwaze", False)]
    x = 80
    for text, line, dash in items:
        for i in range(0, 50, 12 if dash else 50):
            d.line([(x + i, ly + 10), (x + min(50, i + (8 if dash else 50)), ly + 10)], fill=COL[line], width=5)
        d.text((x + 60, ly), text, font=small, fill=INK)
        x += 60 + d.textlength(text, font=small) + 40
    OUT.parent.mkdir(parents=True, exist_ok=True)
    img.save(OUT, optimize=True)
    print(f"wrote {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
