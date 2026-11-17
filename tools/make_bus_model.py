"""The parked bus as a 3D vehicle model: build it, paint its four liveries, preview it.

    python tools/make_bus_model.py            build, paint, preview
    python tools/make_bus_model.py --preview  only re-render the preview

Blender builds and exports the mesh (tools/bus_model_blender.py, FBX) and the
texture sheet layout; this paints one 2048 x 2048 skin per line in the game's
muted, worn style; a preview renders the bus at the game's camera angle beside
a person-sized figure (docs/img/bus-model-preview.png) to check its size.

Writes into the mod:
  common/media/models_X/vehicles/M2M_Bus.fbx
  common/media/textures/Vehicles/M2M_Bus_<line>.png, M2M_Bus_mask.png, M2M_Bus_lights.png
  42/media/scripts/vehicles/M2M_Bus.txt   (sizes from the model)

Size: the game's vehicles are smaller than life in tiles (its step van is
about 1.6 x 1.7 x 4.2 tiles), so the bus is scaled by K to about 5 tiles long,
1.8 wide and 2.2 tall: a head taller and a good deal longer than the step van,
and under one storey.
"""
from __future__ import annotations

import argparse
import json
import math
import random
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "build" / "bus"
PZ = Path("C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid/media")
sys.path.insert(0, str(Path(__file__).resolve().parent))
import pz_xmesh  # noqa: E402

# Each line's trophy: the game's zombie skin, a T-shirt (tint) and trousers.
TROPHY = {
    "SlowHound": ("M_ZedBody03_level2", (200, 196, 180), "TrousersMesh_Black"),
    "DoxsonSprint": ("M_ZedBody01_level2", (150, 46, 40), "TrousersMesh_Denim"),
    "Megabust": ("M_ZedBody02_level3", (190, 186, 170), "TrousersMesh_DenimLight"),
    "Trailwaze": ("M_ZedBody04_level2", (78, 98, 62), "TrousersMesh_CamoGreen"),
}
MOD = ROOT / "MapToMapBus"
K = 5.0 / 6.8        # metres of model -> tiles in game
SKIN_PX = 1024
LINES = {  # body, stripe, roof, trim, sign text
    "SlowHound": ((135, 148, 168), (52, 64, 90), (169, 178, 191), (90, 101, 119), "SLOW HOUND"),
    "DoxsonSprint": ((183, 122, 74), (90, 46, 26), (201, 162, 131), (134, 85, 51), "DOXSON SPRINT"),
    "Megabust": ((196, 165, 86), (51, 53, 94), (214, 196, 142), (141, 118, 55), "MEGABUST"),
    "Trailwaze": ((111, 148, 115), (40, 67, 47), (156, 182, 157), (76, 107, 80), "TRAILWAZE"),
}


def mute(c, k=0.22):
    g = sum(c) / 3
    return tuple(int(v + (g - v) * k) for v in c)


def shade(c, k):
    return tuple(max(0, min(255, int(v * k))) for v in c)


def font(size, bold=True):
    for f in (("arialbd.ttf" if bold else "arial.ttf"), "DejaVuSans-Bold.ttf"):
        try:
            return ImageFont.truetype(f, size)
        except OSError:
            continue
    return ImageFont.load_default()


def noise_layer(size, scale, seed, amount):
    """Soft blotchy noise in [-amount, amount], for paint wear and grime."""
    rnd = random.Random(seed)
    small = Image.new("L", (max(2, size[0] // scale), max(2, size[1] // scale)))
    small.putdata([rnd.randint(0, 255) for _ in range(small.width * small.height)])
    big = small.resize(size, Image.BICUBIC).filter(ImageFilter.GaussianBlur(scale / 3))
    return big, amount


def wear(img, seed, grime=0.35):
    """Grime that gathers low down and in streaks, plus fine speckle."""
    w, h = img.size
    rnd = random.Random(seed)
    over = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(over)
    # Dirt rising from the road.
    for y in range(h):
        a = int(110 * grime * max(0.0, (y / h - 0.55) / 0.45) ** 1.6)
        d.line([(0, y), (w, y)], fill=(58, 48, 36, a))
    # Rain streaks down from the roof line and window corners.
    for _ in range(int(w / 9)):
        x = rnd.randint(0, w)
        y0 = rnd.randint(0, h // 3)
        d.line([(x, y0), (x + rnd.randint(-3, 3), y0 + rnd.randint(h // 5, h // 2))], fill=(50, 44, 36, rnd.randint(14, 36)),
               width=rnd.randint(1, 3))
    # Blotches.
    blot, _ = noise_layer(img.size, 24, seed, 1)
    blot = blot.point(lambda v: max(0, v - 150) * 2)
    img = Image.composite(Image.new("RGB", img.size, (70, 60, 48)), img, blot.point(lambda v: int(v * 0.35 * grime)))
    img = Image.alpha_composite(img.convert("RGBA"), over).convert("RGB")
    # Speckle.
    px = img.load()
    for _ in range(w * h // 40):
        x, y = rnd.randrange(w), rnd.randrange(h)
        k = rnd.uniform(0.86, 1.1)
        px[x, y] = shade(px[x, y], k)
    return img


def rust(img, seed, amount, low_bias=True):
    w, h = img.size
    rnd = random.Random(seed)
    d = ImageDraw.Draw(img)
    for _ in range(amount):
        x = rnd.randint(0, w)
        y = int(h * (rnd.uniform(0.55, 1.0) if low_bias and rnd.random() < 0.75 else rnd.uniform(0, 1)))
        r = rnd.randint(3, 12)
        for _ in range(rnd.randint(3, 9)):
            dx, dy = rnd.randint(-r, r), rnd.randint(-r, r)
            rr = rnd.randint(2, max(3, r // 2))
            col = rnd.choice([(118, 70, 40), (96, 56, 32), (136, 84, 46)])
            d.ellipse([x + dx - rr, y + dy - rr, x + dx + rr, y + dy + rr], fill=col)
        # A weep of rust running down.
        if rnd.random() < 0.6:
            d.line([(x, y), (x + rnd.randint(-2, 2), y + rnd.randint(10, 40))], fill=(110, 66, 38), width=2)
    return img


def bullet_holes(img, seed, n):
    rnd = random.Random(seed)
    d = ImageDraw.Draw(img)
    w, h = img.size
    for _ in range(n):
        x, y = rnd.randint(10, w - 10), rnd.randint(int(h * 0.2), int(h * 0.9))
        d.ellipse([x - 4, y - 4, x + 4, y + 4], fill=(140, 140, 136))
        d.ellipse([x - 2, y - 2, x + 2, y + 2], fill=(18, 18, 18))
    return img


def blood(img, seed, box, n, drip=True):
    rnd = random.Random(seed)
    d = ImageDraw.Draw(img)
    x0, y0, x1, y1 = box
    for _ in range(n):
        x, y = rnd.randint(x0, x1), rnd.randint(y0, y1)
        r = rnd.randint(2, 9)
        col = rnd.choice([(96, 14, 12), (78, 10, 10), (118, 22, 18)])
        d.ellipse([x - r, y - r, x + r, y + r], fill=col)
        if drip and rnd.random() < 0.5:
            d.line([(x, y), (x, y + rnd.randint(8, 50))], fill=col, width=max(1, r // 3))
    return img


def glass(w, h, seed, mesh=False, cracked=False):
    g = Image.new("RGB", (w, h), (34, 44, 54))
    d = ImageDraw.Draw(g)
    for y in range(h):   # sky reflected at the top
        k = 1.25 - 0.45 * y / max(1, h)
        d.line([(0, y), (w, y)], fill=shade((44, 56, 68), k))
    rnd = random.Random(seed)
    for _ in range(2):   # streaks of reflection
        x = rnd.randint(-h, w)
        d.polygon([(x, 0), (x + w // 7, 0), (x + w // 7 - h // 2, h), (x - h // 2, h)], fill=(78, 94, 108))
    if cracked:
        cx, cy = rnd.randint(w // 4, 3 * w // 4), rnd.randint(h // 4, 3 * h // 4)
        for k in range(9):
            a = k * 2 * math.pi / 9 + rnd.uniform(-0.2, 0.2)
            L_ = rnd.randint(min(w, h) // 3, min(w, h))
            d.line([(cx, cy), (cx + L_ * math.cos(a), cy + L_ * math.sin(a))], fill=(160, 176, 186), width=1)
    if mesh:
        for x in range(0, w, 10):
            d.line([(x, 0), (x, h)], fill=(70, 72, 70), width=2)
        for y in range(0, h, 10):
            d.line([(0, y), (w, y)], fill=(70, 72, 70), width=2)
    return g


def plywood(w, h, seed):
    p = Image.new("RGB", (w, h), (150, 118, 78))
    d = ImageDraw.Draw(p)
    rnd = random.Random(seed)
    for y in range(0, h, 22):
        d.line([(0, y), (w, y)], fill=(108, 82, 52), width=2)
        for x in (6, w - 8):
            d.ellipse([x - 2, y + 9, x + 2, y + 13], fill=(60, 56, 52))
    for _ in range(w * h // 60):
        x, y = rnd.randrange(w), rnd.randrange(h)
        p.putpixel((x, y), shade(p.getpixel((x, y)), rnd.uniform(0.85, 1.08)))
    return p


def plate(w, h, seed):
    p = Image.new("RGB", (w, h), (92, 94, 90))
    d = ImageDraw.Draw(p)
    for x in range(8, w, 18):
        for y in (6, h - 8):
            d.ellipse([x - 2, y - 2, x + 2, y + 2], fill=(52, 52, 50))
    return rust(p, seed, 6, low_bias=False)


# ---------------------------------------------------------------- panels

def paint_side(spec, region, S, Z0, L, door_side, seed):
    body, stripe, roof, trim, _ = spec
    u0, v0, w, h = region
    img = Image.new("RGB", (w, h), body)
    d = ImageDraw.Draw(img)
    z = lambda m: int(h - (m - Z0) * S)          # metres above ground -> row
    xpx = lambda m: int(m * S)                    # metres from the front -> column
    # Lower skirt, livery stripe, belt line, roof line.
    d.rectangle([0, z(0.82), w, h], fill=shade(trim, 0.95))
    d.rectangle([0, z(1.30), w, z(1.18)], fill=stripe)
    d.rectangle([0, z(1.42), w, z(1.38)], fill=shade(trim, 0.9))
    d.rectangle([0, 0, w, z(2.7)], fill=shade(body, 1.06))
    d.line([(0, z(2.7)), (w, z(2.7))], fill=shade(trim, 0.8), width=3)
    # Window band: glass in frames, pillars between; the door near the front
    # on the door side.
    top, bot = z(2.5), z(1.48)
    x = xpx(0.35)
    win_w = xpx(0.86)
    k = 0
    door = (xpx(0.25), xpx(1.25)) if door_side else None
    while x + win_w < w - xpx(0.2):
        if door and x < door[1]:
            x = door[1] + xpx(0.12)
            continue
        if k == 2 and not door_side:
            img.paste(plywood(win_w, bot - top, seed + k), (x, top))
        elif k == 3 and not door_side:
            img.paste(plate(win_w, bot - top, seed + k), (x, top))
        else:
            img.paste(glass(win_w, bot - top, seed + k, mesh=(k == 4), cracked=(k == 1)), (x, top))
        d.rectangle([x - 3, top - 3, x + win_w + 3, bot + 3], outline=shade(trim, 0.7), width=3)
        x += win_w + xpx(0.12)
        k += 1
    if door:
        dx0, dx1 = door
        d.rectangle([dx0, z(2.5), dx1, h - 4], fill=shade(trim, 0.85), outline=shade(trim, 0.6), width=4)
        half = (dx0 + dx1) // 2
        for a, b in ((dx0 + 8, half - 4), (half + 4, dx1 - 8)):
            img.paste(glass(b - a, z(0.95) - z(2.45), seed + 31, mesh=True), (a, z(2.45)))
        d.line([(half, z(2.5)), (half, h - 4)], fill=shade(trim, 0.55), width=4)
    # Wheel arches darkened (the mesh is cut there).
    img = rust(img, seed, 26)
    img = bullet_holes(img, seed + 1, 7)
    # Primer patch.
    d = ImageDraw.Draw(img)
    d.rectangle([xpx(3.1), z(1.1), xpx(3.9), z(0.6)], fill=(130, 128, 120))
    img = blood(img, seed + 2, (0, z(1.2), xpx(1.6), h), 26)
    return wear(img, seed + 3)


def paint_front(spec, region, S, Z0, W, rake, seed):
    body, stripe, roof, trim, sign = spec
    u0, v0, w, h = region
    img = Image.new("RGB", (w, h), body)
    d = ImageDraw.Draw(img)
    z = lambda m: int(h - (m - Z0) * S)
    # Windscreen behind a mesh guard, the destination sign above.
    img.paste(glass(w - 40, z(1.5) - z(2.55), seed, mesh=True), (20, z(2.55)))
    d.rectangle([w // 2 - 4, z(2.55), w // 2 + 4, z(1.5)], fill=shade(trim, 0.7))
    d.rectangle([24, z(2.86), w - 24, z(2.62)], fill=(30, 26, 20))
    f = font(int((z(2.62) - z(2.86)) * 0.62))
    tw = d.textlength(sign, font=f)
    d.text(((w - tw) / 2, z(2.86) + 4), sign, font=f, fill=(232, 176, 60))
    # Stripe, grille, lamps (one smashed), the number plate.
    d.rectangle([0, z(1.30), w, z(1.18)], fill=stripe)
    d.rectangle([w // 2 - 120, z(1.08), w // 2 + 120, z(0.7)], fill=(40, 40, 40))
    for y in range(z(1.08), z(0.7), 8):
        d.line([(w // 2 - 118, y), (w // 2 + 118, y)], fill=(70, 70, 70), width=2)
    for cx, broken in ((60, False), (w - 60, True)):
        d.ellipse([cx - 32, z(1.05), cx + 32, z(0.8)], fill=(26, 24, 22) if broken else (226, 216, 170), outline=(120, 120, 120), width=4)
    d.rectangle([w // 2 - 50, z(0.66), w // 2 + 50, z(0.5)], fill=(226, 222, 210), outline=(60, 60, 60), width=2)
    img = rust(img, seed, 12)
    img = blood(img, seed + 4, (0, z(1.4), w, h), 60)
    return wear(img, seed + 5)


def paint_rear(spec, region, S, Z0, W, seed):
    body, stripe, roof, trim, sign = spec
    u0, v0, w, h = region
    img = Image.new("RGB", (w, h), body)
    d = ImageDraw.Draw(img)
    z = lambda m: int(h - (m - Z0) * S)
    img.paste(glass(w - 80, z(1.8) - z(2.5), seed + 7, cracked=True), (40, z(2.5)))
    d.rectangle([0, z(1.30), w, z(1.18)], fill=stripe)
    d.rectangle([w // 2 - 140, z(1.1), w // 2 + 140, z(0.6)], fill=shade(trim, 0.8))   # engine hatch
    for y in range(z(1.0), z(0.7), 9):
        d.line([(w // 2 - 120, y), (w // 2 + 120, y)], fill=shade(trim, 0.55), width=3)
    for cx in (40, w - 40):
        d.rectangle([cx - 18, z(1.05), cx + 18, z(0.75)], fill=(140, 40, 34))
    f = font(30)
    t = sign
    d.text(((w - d.textlength(t, font=f)) / 2, z(1.62)), t, font=f, fill=shade(stripe, 1.0))
    img = rust(img, seed + 8, 14)
    return wear(img, seed + 9)


def paint_roof(spec, region, seed):
    body, stripe, roof, trim, _ = spec
    u0, v0, w, h = region
    img = Image.new("RGB", (w, h), shade(roof, 0.95))
    d = ImageDraw.Draw(img)
    for x in range(0, w, 70):
        d.line([(x, 0), (x, h)], fill=shade(roof, 0.86), width=2)   # panel seams
    img = rust(img, seed + 10, 10, low_bias=False)
    return wear(img, seed + 11, grime=0.5)


SWATCH = {
    "tyre": (28, 28, 30), "hub": (138, 140, 142), "chrome": (170, 172, 170), "bumper": (58, 58, 60),
    "ram": (78, 70, 62), "under": (24, 24, 24), "unit": (150, 152, 148), "bag1": (93, 82, 67),
    "bag2": (70, 76, 64), "bag3": (112, 60, 44), "can": (150, 44, 34), "strap": (120, 98, 64), "spike": (72, 62, 54), "wire": (84, 82, 78), "blood": (92, 12, 10), "glass": (40, 50, 60),
    "mirror": (30, 30, 30), "lamp": (226, 216, 170), "tail": (140, 40, 34),
}


def paint_skin(line, layout):
    spec = tuple(mute(c) if isinstance(c, tuple) else c for c in LINES[line])
    R, S = layout["regions"], layout["S"]
    tex = Image.new("RGB", (layout["tex"], layout["tex"]), (40, 40, 40))
    seed = sum(map(ord, line))
    tex.paste(paint_side(spec, R["side_left"], S, layout["Z0"], layout["L"], False, seed), tuple(R["side_left"][:2]))
    # The panels are painted with the front on the left; the right side's
    # region has the front on its right, so it is mirrored.
    right = paint_side(spec, R["side_right"], S, layout["Z0"], layout["L"], True, seed + 50)
    tex.paste(right.transpose(Image.FLIP_LEFT_RIGHT), tuple(R["side_right"][:2]))
    tex.paste(paint_front(spec, R["front"], S, layout["Z0"], layout["W"], layout["rake"], seed + 100), tuple(R["front"][:2]))
    tex.paste(paint_rear(spec, R["rear"], S, layout["Z0"], layout["W"], seed + 150), tuple(R["rear"][:2]))
    tex.paste(paint_roof(spec, R["roof"], seed + 200), tuple(R["roof"][:2]))
    paint_trophy(tex, line, R)
    for name, col in SWATCH.items():
        u0, v0, w, h = R["sw_" + name]
        sw = Image.new("RGB", (w, h), col)
        if name == "ram":
            sw = blood(rust(sw, seed + 300, 6, False), seed + 301, (0, 0, w, h), 10)
        elif name == "wire":
            sw = rust(sw, seed + 502, 5, False)
        elif name == "spike":
            sw = rust(sw, seed + 500, 8, False)
        elif name == "blood":
            sw = blood(sw, seed + 501, (0, 0, w, h), 30)
        elif name == "unit":
            dd = ImageDraw.Draw(sw)
            for y in range(6, h, 9):
                dd.line([(6, y), (w - 6, y)], fill=(104, 106, 102), width=3)
        elif name.startswith("bag"):
            dd = ImageDraw.Draw(sw)
            dd.line([(0, h // 2), (w, h // 2)], fill=(170, 150, 104), width=4)   # strap
        elif name == "hub":
            # A whole wheel: tread ring, steel rim, dark hub with nuts.
            sw = Image.new("RGB", (w, h), (28, 28, 30))
            dd = ImageDraw.Draw(sw)
            c = w / 2
            dd.ellipse([c - w * 0.47, c - w * 0.47, c + w * 0.47, c + w * 0.47], fill=(34, 34, 36))
            dd.ellipse([c - w * 0.29, c - w * 0.29, c + w * 0.29, c + w * 0.29], fill=(120, 122, 120))
            dd.ellipse([c - w * 0.22, c - w * 0.22, c + w * 0.22, c + w * 0.22], fill=(92, 94, 92))
            dd.ellipse([c - w * 0.09, c - w * 0.09, c + w * 0.09, c + w * 0.09], fill=(50, 50, 50))
            for k in range(8):
                ang = k * math.pi / 4
                x_, y_ = c + w * 0.15 * math.cos(ang), c + w * 0.15 * math.sin(ang)
                dd.ellipse([x_ - 2, y_ - 2, x_ + 2, y_ + 2], fill=(150, 150, 146))
            sw = rust(sw, seed + 400, 3, False)
        elif name == "tyre":
            dd = ImageDraw.Draw(sw)
            for x in range(0, w, 8):
                dd.line([(x, 0), (x, h)], fill=(40, 40, 42), width=2)
        tex.paste(wear(sw, seed + hash(name) % 1000, grime=0.2), (u0, v0))
    return tex


def zombie_json(path):
    """The game's male body and trousers, for the Blender script."""
    out = {}
    for part, f in (("body", PZ / "models_X/Skinned/MaleBody.x"), ("pants", PZ / "models_X/Skinned/Clothes/Bob_Trousers.x")):
        v, faces, uvs = pz_xmesh.read(f)
        out[part] = {"verts": v, "faces": faces, "uvs": uvs}
    ys = [p[1] for p in out["body"]["verts"]]
    out["height"] = max(ys) - min(ys)
    path.write_text(json.dumps(out))
    return path


def paint_trophy(tex, line, R):
    """The trophy's skin with its T-shirt and blood, and its trousers, into the sheet."""
    skin_name, shirt_tint, pants_name = TROPHY[line]
    u0, v0, w, h = R["zbody"]
    skin = Image.open(PZ / "textures/Body" / f"{skin_name}.png").convert("RGBA").resize((w, h), Image.LANCZOS)
    shirt = Image.open(PZ / "textures/Clothes/shirt_tshirt_textures/tshirt_white.png").convert("RGBA").resize((w, h), Image.LANCZOS)
    tint = Image.new("RGBA", (w, h), shirt_tint + (255,))
    shirt_rgb = Image.composite(Image.blend(shirt, tint, 0.55), shirt, Image.new("L", (w, h), 255))
    shirt_rgb.putalpha(shirt.getchannel("A"))
    body = Image.alpha_composite(skin, shirt_rgb).convert("RGB")
    body = blood(body, sum(map(ord, line)) + 600, (w // 4, h // 6, 3 * w // 4, 5 * h // 6), 70)
    tex.paste(wear(body, 7, grime=0.4), (u0, v0))
    u0, v0, w, h = R["zpants"]
    pants = Image.open(PZ / "textures/Clothes/trousers_mesh" / f"{pants_name}.png").convert("RGB").resize((w, h), Image.LANCZOS)
    tex.paste(wear(blood(pants, 9, (0, 0, w, h), 25), 8, grime=0.5), (u0, v0))


def blender(script, *args):
    r = subprocess.run(["blender", "-b", "--factory-startup", "-P", str(script), "--", *map(str, args)],
                       capture_output=True, text=True)
    if r.returncode != 0 or "Error" in r.stdout[-2000:]:
        print(r.stdout[-3000:], r.stderr[-2000:])
        raise SystemExit("blender failed")
    return r.stdout


PREVIEW = r'''
import bpy, sys, math
a = sys.argv[sys.argv.index("--") + 1:]
fbx, tex, out = a[0], a[1], a[2]
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.fbx(filepath=fbx)
bus = [o for o in bpy.context.scene.objects if o.type == "MESH"][0]
bus.location.z = float(a[3])
mat = bpy.data.materials.new("Skin"); mat.use_nodes = True
nt = mat.node_tree; bsdf = nt.nodes["Principled BSDF"]
img = nt.nodes.new("ShaderNodeTexImage"); img.image = bpy.data.images.load(tex); img.interpolation = "Linear"
nt.links.new(img.outputs["Color"], bsdf.inputs["Base Color"]); bsdf.inputs["Roughness"].default_value = 0.85
bus.data.materials.clear(); bus.data.materials.append(mat)
# A person for scale: 1.8 m.
bpy.ops.mesh.primitive_cylinder_add(radius=0.22, depth=1.8, location=(1.9, 4.4, 0.9))
person = bpy.context.active_object
pm = bpy.data.materials.new("P"); pm.diffuse_color = (0.6, 0.3, 0.2, 1); person.data.materials.append(pm)
bpy.ops.mesh.primitive_plane_add(size=40, location=(0, 0, 0))
ground = bpy.context.active_object
gm = bpy.data.materials.new("G"); gm.use_nodes = True
gm.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.28, 0.28, 0.27, 1)
ground.data.materials.append(gm)
cam = bpy.data.cameras.new("cam"); cam.type = "ORTHO"; cam.ortho_scale = 11
co = bpy.data.objects.new("cam", cam); bpy.context.scene.collection.objects.link(co)
# The game's view: from the south-east, 2:1 isometric (about 30 degrees down).
co.location = (20, 20, 16.33); co.rotation_euler = (math.radians(60), 0, math.radians(135))
bpy.context.scene.camera = co
sun = bpy.data.lights.new("sun", "SUN"); sun.energy = 3.5
so = bpy.data.objects.new("sun", sun); so.rotation_euler = (math.radians(40), math.radians(-20), math.radians(-60))
bpy.context.scene.collection.objects.link(so)
bpy.context.scene.world = bpy.data.worlds.new("w"); bpy.context.scene.world.color = (0.35, 0.35, 0.35)
r = bpy.context.scene.render; r.engine = "BLENDER_EEVEE"; r.resolution_x, r.resolution_y = 1400, 900
r.filepath = out
bpy.ops.render.render(write_still=True)
# A close-up of the trophy on the front.
cam.ortho_scale = 4.0
co.location = (20, 22.8, 17.1)
r.filepath = out.replace(".png", "-front.png")
bpy.ops.render.render(write_still=True)
'''


def write_script(layout):
    """The vehicle script, sized from the model. A prop: no wheels, seats,
    doors, engine or tank, so nobody can enter, drive, loot or tow it, and the
    game never makes a key for it."""
    bw, bl, bh = (v * K for v in layout["bbox"])          # model box: width, length, height (tiles)
    w, h, l = layout["W"] * K, layout["Z1"] * K, layout["L"] * K   # the body itself
    skins = "\n".join(
        "        skin\n        {\n            texture = Vehicles/M2M_Bus_" + line + ",\n        }" for line in LINES)
    text = f"""module Base
{{
    /* Map to Map Bus: the parked bus. Generated by tools/make_bus_model.py. */
    model M2M_BusBody
    {{
        mesh = vehicles/M2M_Bus,
        shader = vehicle_norandom_multiuv,
        static = true,
        invertX = false,
        scale = {0.01 * K:.6f},
    }}

    vehicle M2M_Bus
    {{
        neverSpawnKey = true,
        isSmallVehicle = false,
        mass = 2500,
        model
        {{
            file = M2M_BusBody,
            scale = 1.0,
            offset = 0.0 {bh / 2:.4f} 0.0,
        }}
{skins}
        textureMask = Vehicles/M2M_Bus_mask,
        textureLights = Vehicles/M2M_Bus_lights,
        textureRust = Vehicles/Veh_Rust,
        textureDamage1Overlay = Vehicles/Veh_Blood_Mask,
        textureDamage2Overlay = Vehicles/Veh_Blood_Hvy,
        textureDamage1Shell = Vehicles/Veh_Damage1,
        textureDamage2Shell = Vehicles/Veh_Damage2,
        extents = {w:.4f} {h:.4f} {l:.4f},
        physicsChassisShape = {w:.4f} {h:.4f} {l:.4f},
        centerOfMassOffset = 0.0 {h / 2:.4f} 0.0,
        shadowExtents = {w + 0.1:.4f} {bl + 0.1:.4f},
        shadowOffset = 0.0 0.0,
    }}
}}
"""
    out = MOD / "42" / "media" / "scripts" / "vehicles" / "M2M_Bus.txt"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(text, encoding="utf-8", newline="\n")
    print(f"script: body {w:.2f} x {h:.2f} x {l:.2f} tiles; model box {bw:.2f} x {bh:.2f} x {bl:.2f}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", action="store_true")
    args = ap.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    fbx, uvj = OUT / "bus.fbx", OUT / "uv.json"
    if not args.preview:
        blender(ROOT / "tools" / "bus_model_blender.py", fbx, uvj, zombie_json(OUT / "trophy.json"))
        layout = json.loads(uvj.read_text())
        tex_dir = MOD / "common" / "media" / "textures" / "Vehicles"
        tex_dir.mkdir(parents=True, exist_ok=True)
        for line in LINES:
            skin = paint_skin(line, layout)
            skin.save(OUT / f"bus_{line}.png", optimize=True)
            skin.resize((SKIN_PX, SKIN_PX), Image.LANCZOS).save(tex_dir / f"M2M_Bus_{line}.png", optimize=True)
            print("painted", line)
        # No window glow and no light mask: solid black, so the shader binds ours.
        for name in ("mask", "lights"):
            Image.new("RGB", (512, 512), (0, 0, 0)).save(tex_dir / f"M2M_Bus_{name}.png")
        model_dir = MOD / "common" / "media" / "models_X" / "vehicles"
        model_dir.mkdir(parents=True, exist_ok=True)
        (model_dir / "M2M_Bus.fbx").write_bytes(fbx.read_bytes())
        write_script(json.loads(uvj.read_text()))
    layout = json.loads(uvj.read_text())
    pv = OUT / "preview.py"
    pv.write_text(PREVIEW, encoding="utf-8")
    shot = ROOT / "docs" / "img" / "bus-model-preview.png"
    blender(pv, fbx, OUT / "bus_Megabust.png", shot, layout["bbox"][2] / 2)
    # Each line's trophy, side by side (docs/img/trophies.png).
    fronts = []
    for line in LINES:
        one = OUT / f"preview_{line}.png"
        blender(pv, fbx, OUT / f"bus_{line}.png", one, layout["bbox"][2] / 2)
        fronts.append(Image.open(str(one).replace(".png", "-front.png")).crop((560, 0, 1260, 620)))
    sheet = Image.new("RGB", (700 * len(fronts), 620))
    for i, im in enumerate(fronts):
        sheet.paste(im, (700 * i, 0))
    sheet.save(ROOT / "docs" / "img" / "trophies.png")
    print("preview", shot)
    return 0


if __name__ == "__main__":
    sys.exit(main())
