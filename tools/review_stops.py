"""Find proper booth spots for registered stops by reading the map's own cells.

For each stop it reads the ground around the stop's point (a lot cell export
via KnoxMap's knoxlots.exe), sorts every square into road, sidewalk, open
ground, building and blocked, and ranks booth sites the way a person would
place a bus stop: booth and kerb on a sidewalk or open ground beside the road,
never in it, the bus bay on the road's edge lane, close to the town's centre.
It writes a map picture per stop (docs/stops/<id>.png) with the best site
drawn in, and prints a Lua line for each pick.

Dev tool only: the mod doesn't need it. Needs knoxlots.exe (pass --knoxlots).

    python tools/review_stops.py --map "C:/.../media/maps/Muldraugh, KY" --stops ky
"""
from __future__ import annotations

import argparse
import math
import shutil
import struct
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
SIDE = 256
NONE = 0xFFFFFFFF
R = 60   # tiles around the stop's point

# Layout, as in MapToMapBus_Booths.lua: booth NW square (x, y); facing S or E.
# Booth squares, kerb squares, and bus bay squares, relative to (x, y).
LAYOUT = {
    "S": {"booth": [(0, 0), (0, 1), (1, 0), (2, 0)], "kerb": [(1, 1), (2, 1)],
          "bay": [(dx, dy) for dx in range(-1, 4) for dy in (2, 3)], "beyond": [(dx, 4) for dx in range(-1, 4)]},
    "E": {"booth": [(0, 0), (0, 1), (0, 2), (1, 2)], "kerb": [(1, 0), (1, 1)],
          "bay": [(dx, dy) for dx in (2, 3) for dy in range(-1, 4)], "beyond": [(4, dy) for dy in range(-1, 4)]},
}


def parse_kcell(data: bytes):
    """Names, room count and the z=0 squares {(x, y): (room, [tile idx])} of a knoxlots kcell."""
    assert data[:4] == b"KCEL"
    i = 16
    min_z, levels, nnames = struct.unpack_from("<iII", data, i)
    i += 12
    names = []
    for _ in range(nnames):
        n = struct.unpack_from("<H", data, i)[0]
        i += 2
        names.append(data[i:i + n].decode("utf-8"))
        i += n
    nrooms = struct.unpack_from("<I", data, i)[0]
    i += 4
    indoors = {}   # the lot files keep rooms as rectangles, not per square
    for _ in range(nrooms):
        n = struct.unpack_from("<H", data, i)[0]
        rname = data[i + 2:i + 2 + n].decode("utf-8", "replace")
        i += 2 + n
        rz, nrect = struct.unpack_from("<iI", data, i)
        i += 8
        for _r in range(nrect):
            rx, ry, rw, rh = struct.unpack_from("<4I", data, i)
            i += 16
            if rz == 0:
                indoors.update({(x, y): rname for x in range(rx, rx + rw) for y in range(ry, ry + rh)})
        nobj = struct.unpack_from("<I", data, i)[0]
        i += 4 + 12 * nobj
    nb = struct.unpack_from("<I", data, i)[0]
    i += 4
    for _ in range(nb):
        k = struct.unpack_from("<I", data, i)[0]
        i += 4 + 4 * k
    flag = data[i]
    i += 1 + (1024 if flag == 1 else 0)
    squares = {}
    at, total = 0, levels * SIDE * SIDE
    while at < total:
        n = struct.unpack_from("<I", data, i)[0]
        i += 4
        if n == NONE:
            at += struct.unpack_from("<I", data, i)[0]
            i += 4
            continue
        room = struct.unpack_from("<I", data, i)[0]
        tiles = list(struct.unpack_from(f"<{n - 1}I", data, i + 4))
        i += 4 + 4 * (n - 1)
        z = min_z + at // (SIDE * SIDE)
        if z == 0:
            y, x = divmod(at % (SIDE * SIDE), SIDE)
            squares[(x, y)] = (indoors.get((x, y), NONE), tiles)
        at += 1
    return names, squares


ROAD = ("blends_street", "street_", "floors_exterior_street")
SIDEWALK = ("floors_exterior_street_01_16", "floors_exterior_street_01_17", "floors_exterior_street_01_18")


HOME_ROOMS = ("bedroom", "kitchen", "bathroom", "livingroom", "hall", "closet", "garage", "laundry", "storage",
              "diningroom", "empty", "basement", "attic", "office_home", "kidsbedroom", "den", "sewing", "garagestorage",
              "shed", "farmstorage", "barn", "stall", "toolshed")


def kind(room, names) -> str:
    """road, walk (sidewalk/paving), open (grass/dirt), shop, building, water, blocked."""
    if room != NONE:
        r = str(room).lower()
        return "building" if (not r or any(h in r for h in HOME_ROOMS)) else "shop"
    if not names:
        return "blocked"
    floor = names[0]
    rest = names[1:]
    if "water" in floor or floor.startswith("blends_natural_02"):
        return "water"
    for n in rest:
        if n.startswith(("vegetation_", "e_newgrass", "blends_grass", "d_plants", "f_bushes", "e_newbush", "d_generic", "d_floorleaves")):
            if n.startswith("e_") and "tree" in n:
                return "blocked"
            continue
        if n.startswith(("blends_", "floors_overlay", "overlay_", "d_streetcracks", "street_trafficlines", "street_curbs",
                         "floors_exterior_street", "d_", "trash_", "location_trafficsigns_01_0")):
            if n.startswith(("trash_", "d_trash")):
                return "blocked"
            continue
        return "blocked"   # walls, fences, poles, furniture, trees, cars...
    if floor.startswith(("blends_street", "street_")) or "traffic" in floor:
        return "road"
    if floor.startswith("floors_exterior_street"):
        return "walk"
    if floor.startswith(("blends_natural", "floors_exterior_natural", "blends_grassoverlays")):
        return "open"
    if floor.startswith(("floors_exterior", "floors_interior_tilesandwood")):
        return "walk"
    return "open"


def load_area(mapdir: Path, knox: Path, x0: int, y0: int, x1: int, y1: int, work: Path) -> dict:
    """Square kinds and tile names for a box of world squares."""
    grid = {}
    for gx in range(x0 // SIDE, x1 // SIDE + 1):
        for gy in range(y0 // SIDE, y1 // SIDE + 1):
            out = work / f"{gx}_{gy}"
            kc = out / "src" / f"cell_{gx}_{gy}.kcell"
            if not kc.exists():
                src = out / "orig"
                src.mkdir(parents=True, exist_ok=True)
                ok = True
                for name in (f"{gx}_{gy}.lotheader", f"world_{gx}_{gy}.lotpack"):
                    if not (mapdir / name).exists():
                        ok = False
                        break
                    shutil.copy2(mapdir / name, src / name)
                if not ok:
                    continue
                subprocess.run([str(knox), "export", str(src), str(out / "src"), "--keep-zombie"], check=True,
                               capture_output=True, text=True)
            names, squares = parse_kcell(kc.read_bytes())
            for (x, y), (room, tiles) in squares.items():
                wx, wy = gx * SIDE + x, gy * SIDE + y
                if x0 <= wx <= x1 and y0 <= wy <= y1:
                    nm = [names[t] for t in tiles]
                    grid[(wx, wy)] = (kind(room, nm), nm)
    return grid


def downtown(grid, box, window=56):
    """The densest town centre in a box: buildings, sidewalks and marked roads."""
    import numpy as np
    x0, y0, x1, y1 = box
    w, h = x1 - x0 + 1, y1 - y0 + 1
    a = np.zeros((h, w), dtype=np.float32)
    weight = {"shop": 3.0, "building": 0.3, "walk": 0.6}
    for (x, y), (k, names) in grid.items():
        if x0 <= x <= x1 and y0 <= y <= y1:
            v = weight.get(k, 0.0)
            if any(n.startswith(("street_trafficlines", "street_curbs")) for n in names):
                v += 0.4
            a[y - y0, x - x0] = v
    ii = np.pad(a.cumsum(0).cumsum(1), ((1, 0), (1, 0)))
    s = ii[window:, window:] - ii[:-window, window:] - ii[window:, :-window] + ii[:-window, :-window]
    j, i = np.unravel_index(int(s.argmax()), s.shape)
    return x0 + i + window // 2, y0 + j + window // 2


def spawn_box(mapsroot: Path, town: str):
    """Bounding box of a vanilla town's spawn points (its folder's spawnpoints.lua), or None."""
    import re
    f = mapsroot / town / "spawnpoints.lua"
    if not f.exists():
        return None
    pts = [(int(a), int(b)) for a, b in re.findall(r"posX[ ]*=[ ]*([0-9]+),[ ]*posY[ ]*=[ ]*([0-9]+)", f.read_text(encoding="utf-8"))]
    if not pts:
        return None
    xs, ys = [p[0] for p in pts], [p[1] for p in pts]
    return min(xs) - 40, min(ys) - 40, max(xs) + 40, max(ys) + 40


def score_site(grid, px, py, x, y, f):
    L = LAYOUT[f]
    k = lambda dx, dy: grid.get((x + dx, y + dy), ("blocked", []))[0]
    booth = [k(*p) for p in L["booth"] + L["kerb"]]
    if any(b not in ("walk", "open") for b in booth):
        return None
    bay = [k(*p) for p in L["bay"]]
    if any(b not in ("road", "walk", "open") for b in bay):
        return None
    on_road = sum(b == "road" for b in bay)
    beyond = [k(*p) for p in L["beyond"]]
    s = math.hypot(x + 1 - px, y + 1 - py)
    s -= on_road * 3                       # a bus bay on the road
    if on_road == len(bay) and all(b == "road" for b in beyond):
        s -= 10                            # and a lane beyond it: the road's edge, not a dead end
    s -= sum(b == "walk" for b in booth) * 1.5   # booth on the sidewalk
    # A curb between the kerb and the bay: a real roadside, not a car park.
    names = lambda dx, dy: grid.get((x + dx, y + dy), ("", []))[1]
    edge = L["kerb"] + L["bay"][: len(L["bay"]) // 2] if f == "E" else L["kerb"] + [p for p in L["bay"] if p[1] == 2]
    if any(n.startswith("street_curbs") for p in edge for n in names(*p)):
        s -= 8
    # Traffic lines in or beyond the bay: a through road.
    if any(n.startswith("street_trafficlines") for p in L["bay"] + L["beyond"] for n in names(*p)):
        s -= 4
    if on_road < len(bay):
        s += 25                            # a bay in a lot or a field: last resort
    return s


def best_sites(grid, px, py, n=3):
    found = []
    for y in range(py - R, py + R):
        for x in range(px - R, px + R):
            for f in ("S", "E"):
                s = score_site(grid, px, py, x, y, f)
                if s is not None:
                    found.append((s, x, y, f))
    found.sort()
    picks = []
    for s, x, y, f in found:
        if all(abs(x - q[1]) + abs(y - q[2]) > 12 for q in picks):
            picks.append((s, x, y, f))
        if len(picks) == n:
            break
    return picks


COLOURS = {"shop": (190, 90, 70), "road": (70, 70, 74), "walk": (170, 168, 160), "open": (96, 128, 72), "building": (150, 110, 80),
           "water": (60, 90, 140), "blocked": (40, 52, 36)}


def picture(grid, px, py, picks, path: Path, title: str):
    S = 5
    img = Image.new("RGB", ((2 * R) * S, (2 * R) * S + 20), (20, 20, 20))
    d = ImageDraw.Draw(img)
    for y in range(py - R, py + R):
        for x in range(px - R, px + R):
            c = COLOURS[grid.get((x, y), ("blocked", []))[0]] if (x, y) in grid else (0, 0, 0)
            d.rectangle([(x - px + R) * S, (y - py + R) * S, (x - px + R) * S + S - 1, (y - py + R) * S + S - 1], fill=c)
    for i, (_s, x, y, f) in enumerate(picks):
        L = LAYOUT[f]
        col = [(220, 40, 40), (240, 160, 40), (240, 230, 60)][i]
        for part, c in (("booth", col), ("kerb", (240, 240, 240)), ("bay", (60, 140, 230))):
            for dx, dy in L[part]:
                X, Y = (x + dx - px + R) * S, (y + dy - py + R) * S
                d.rectangle([X + 1, Y + 1, X + S - 2, Y + S - 2], fill=c if part != "bay" or i == 0 else (40, 90, 150))
    d.ellipse([R * S - 5, R * S - 5, R * S + 5, R * S + 5], outline=(255, 0, 255), width=2)
    d.text((4, 2 * R * S + 4), title, fill=(230, 230, 230))
    path.parent.mkdir(parents=True, exist_ok=True)
    img.save(path)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--map", type=Path, required=True)
    ap.add_argument("--knoxlots", type=Path, required=True)
    ap.add_argument("--stops", type=Path, required=True, help="a stops Lua file (addStop rows)")
    ap.add_argument("--town", type=int, default=250, help="search box half-size when a town has no spawn file")
    ap.add_argument("--keep", nargs="*", default=[], help="stop ids whose own point is the centre")
    ap.add_argument("--only", nargs="*", default=[], help="review only these stop ids")
    ap.add_argument("--work", type=Path, default=Path.home() / "AppData" / "Local" / "Temp" / "mtmb_review")
    args = ap.parse_args()
    import re
    rows = re.findall(r'\{\s*"([^"]+)",\s*"([^"]+)",\s*(\d+),\s*(\d+)', args.stops.read_text(encoding="utf-8"))
    work = args.work / args.map.name.replace(",", "").replace(" ", "_")
    for sid, name, sx, sy in rows:
        px, py = int(sx), int(sy)
        if args.only and sid not in args.only:
            continue
        if sid in args.keep:
            # A landmark stop (a named square, a station): its own point is the centre.
            grid = load_area(args.map, args.knoxlots, px - R - 6, py - R - 6, px + R + 6, py + R + 6, work)
            picks = best_sites(grid, px, py)
            picture(grid, px, py, picks, ROOT / "docs" / "stops" / f"{sid}.png", f"{name}  ({px},{py})")
            for p_ in picks[:1]:
                print(f'{sid}: kept {px},{py}  booth = {{ x = {p_[1]}, y = {p_[2]}, f = "{p_[3]}" }}  score {p_[0]:.1f}  alternatives {[(q[1], q[2], q[3]) for q in picks[1:]]}')
            continue
        box = spawn_box(args.map.parent, name) or (px - args.town, py - args.town, px + args.town, py + args.town)
        # A town with few spawn points has a small box: always look a fair way round the point too.
        t = args.town
        box = (min(box[0], px - t), min(box[1], py - t), max(box[2], px + t), max(box[3], py + t))
        big = load_area(args.map, args.knoxlots, box[0], box[1], box[2], box[3], work)
        px, py = downtown(big, box)
        grid = {k: v for k, v in big.items() if abs(k[0] - px) <= R + 6 and abs(k[1] - py) <= R + 6}
        if len(grid) < (2 * R) ** 2:
            grid = load_area(args.map, args.knoxlots, px - R - 6, py - R - 6, px + R + 6, py + R + 6, work)
        picks = best_sites(grid, px, py)
        picture(grid, px, py, picks, ROOT / "docs" / "stops" / f"{sid}.png", f"{name}  ({px},{py})")
        if picks:
            s, x, y, f = picks[0]
            print(f'{sid}: centre {px},{py}  booth = {{ x = {x}, y = {y}, f = "{f}" }}  score {s:.1f}  alternatives {[(p[1], p[2], p[3]) for p in picks[1:]]}')
        else:
            print(f"{sid}: NO SITE within {R}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
