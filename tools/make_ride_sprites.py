"""The ride screen's bus: the real 3D bus rendered and pixelized into sprites.

Blender renders the parked bus's model (build/bus/bus.fbx, from
tools/make_bus_model.py) in each line's skin, side-on from the ride screen's
camera (the door side, the front to the right, from about 33 degrees up), at
seven lean angles for the lane changes. Each render is shrunk to pixel-art size,
held to a small palette and given a dark outline. The sheet goes to

  MapToMapBus/42/media/MapToMapBus/ride/bus_<line>.png   (frames side by side)
  MapToMapBus/42/media/MapToMapBus/ride/bus_<line>_glass.png  (where the window panes show)
  MapToMapBus/42/media/MapToMapBus/ride/bus.txt          (frame size, angles, anchor)

The glass mask comes from a second, unlit render of the skin repainted with
every pane pure magenta, so the ride screen can light the inside of the bus at
night without touching its frames, pillars or paint.

and docs/img/ride-bus-sprites.png shows them all.

    python tools/make_ride_sprites.py      (after tools/make_bus_model.py)
"""
from __future__ import annotations

import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build" / "bus"
OUT = ROOT / "MapToMapBus" / "42" / "media" / "MapToMapBus" / "ride"
LINES = ["SlowHound", "DoxsonSprint", "Megabust", "Trailwaze"]
YAWS = [-0.30, -0.20, -0.10, 0.0, 0.10, 0.20, 0.30]     # radians; + turns the nose toward the viewer
FW, FH = 84, 44                                          # frame, in art pixels
UP = 8                                                   # render this many times larger, then shrink

RENDER = r'''
import bpy, sys, math
a = sys.argv[sys.argv.index("--") + 1:]
fbx, tex, out_prefix, yaws, fw, fh, gtex = a[0], a[1], a[2], [float(v) for v in a[3].split(",")], int(a[4]), int(a[5]), a[6]
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.fbx(filepath=fbx)
bus = [o for o in bpy.context.scene.objects if o.type == "MESH"][0]
mat = bpy.data.materials.new("Skin"); mat.use_nodes = True
nt = mat.node_tree; bsdf = nt.nodes["Principled BSDF"]
img = nt.nodes.new("ShaderNodeTexImage"); img.image = bpy.data.images.load(tex); img.interpolation = "Linear"
nt.links.new(img.outputs["Color"], bsdf.inputs["Base Color"])
bsdf.inputs["Roughness"].default_value = 0.9
bus.data.materials.clear(); bus.data.materials.append(mat)
# Centre the bus on the origin, wheels on the ground.
zmin = min((bus.matrix_world @ v.co).z for v in bus.data.vertices)
bus.location.z -= zmin
cam = bpy.data.cameras.new("cam"); cam.type = "ORTHO"; cam.ortho_scale = 9.2
co = bpy.data.objects.new("cam", cam); bpy.context.scene.collection.objects.link(co)
# From the door side (+X), the front (+Y) to the right, looking down about 33 degrees.
elev = math.radians(33)
dist = 30
co.location = (dist * math.cos(elev), 0, dist * math.sin(elev) + 1.3)
co.rotation_euler = (math.radians(90) - elev, 0, math.radians(90))
bpy.context.scene.camera = co
sun = bpy.data.lights.new("sun", "SUN"); sun.energy = 2.6
so = bpy.data.objects.new("sun", sun); so.rotation_euler = (math.radians(35), math.radians(25), math.radians(120))
bpy.context.scene.collection.objects.link(so)
w = bpy.data.worlds.new("w"); bpy.context.scene.world = w; w.color = (0.55, 0.55, 0.55)
r = bpy.context.scene.render; r.engine = "BLENDER_EEVEE"; r.film_transparent = True
r.resolution_x, r.resolution_y = fw, fh
for i, yaw in enumerate(yaws):
    bus.rotation_euler = (0, 0, yaw)
    r.filepath = f"{out_prefix}_{i}.png"
    bpy.ops.render.render(write_still=True)
# The glass pass: the magenta-paned skin, unlit, colours as painted.
for n in list(nt.nodes):
    if n.type not in ("TEX_IMAGE", "OUTPUT_MATERIAL"):
        nt.nodes.remove(n)
img.image = bpy.data.images.load(gtex); img.interpolation = "Closest"
em = nt.nodes.new("ShaderNodeEmission")
nt.links.new(img.outputs["Color"], em.inputs["Color"])
nt.links.new(em.outputs["Emission"], nt.nodes["Material Output"].inputs["Surface"])
bpy.context.scene.view_settings.view_transform = "Standard"
for i, yaw in enumerate(yaws):
    bus.rotation_euler = (0, 0, yaw)
    r.filepath = f"{out_prefix}_g{i}.png"
    bpy.ops.render.render(write_still=True)
'''


def pixelize(img: Image.Image) -> Image.Image:
    """A large render to a pixel-art frame: shrink, harden the edge, few colours, an outline."""
    small = img.resize((FW, FH), Image.BOX)
    a = small.getchannel("A").point(lambda v: 255 if v >= 110 else 0)
    rgb = small.convert("RGB")
    # A small palette: flat, readable shading like hand-made sprites.
    pal = rgb.quantize(colors=40, method=Image.MEDIANCUT, dither=Image.NONE).convert("RGB")
    out = pal.convert("RGBA")
    out.putalpha(a)
    # Dark outline on the silhouette's outer pixels.
    px = out.load()
    mask = a.load()
    for y in range(FH):
        for x in range(FW):
            if not mask[x, y]:
                continue
            edge = any(not (0 <= x + dx < FW and 0 <= y + dy < FH) or not mask[x + dx, y + dy]
                       for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)))
            if edge:
                r, g, b, _ = px[x, y]
                px[x, y] = (int(r * 0.45), int(g * 0.42), int(b * 0.42), 255)
    return out


def glass_mask(img: Image.Image, frame: Image.Image) -> Image.Image:
    """White where a window pane covers most of an art pixel (and the sprite is solid)."""
    rgb = img.convert("RGB")
    big = Image.new("L", rgb.size, 0)
    src, dst = rgb.load(), big.load()
    for y in range(rgb.height):
        for x in range(rgb.width):
            r, g, b = src[x, y]
            if r > 150 and b > 150 and g < 90:
                dst[x, y] = 255
    small = big.resize((FW, FH), Image.BOX).point(lambda v: 255 if v >= 128 else 0)
    alpha = frame.getchannel("A")
    return Image.composite(small, Image.new("L", small.size, 0), alpha)


def glass_skin(line: str) -> Path:
    """The line's skin painted again with every pane pure magenta."""
    import json
    sys.path.insert(0, str(ROOT / "tools"))
    import make_bus_model as m
    keep = m.glass
    m.glass = lambda w, h, *a, **k: Image.new("RGB", (w, h), (255, 0, 255))
    try:
        skin = m.paint_skin(line, json.loads((BUILD / "uv.json").read_text()))
    finally:
        m.glass = keep
    out = BUILD / f"glass_{line}.png"
    skin.save(out)
    return out


def main() -> int:
    fbx = BUILD / "bus.fbx"
    if not fbx.exists():
        raise SystemExit("run tools/make_bus_model.py first")
    script = BUILD / "ride_render.py"
    script.write_text(RENDER, encoding="utf-8")
    OUT.mkdir(parents=True, exist_ok=True)
    sheets = []
    for line in LINES:
        prefix = BUILD / f"ride_{line}"
        r = subprocess.run(["blender", "-b", "--factory-startup", "-P", str(script), "--", str(fbx),
                            str(BUILD / f"bus_{line}.png"), str(prefix), ",".join(map(str, YAWS)),
                            str(FW * UP), str(FH * UP), str(glass_skin(line))], capture_output=True, text=True)
        if r.returncode != 0:
            print(r.stdout[-2000:], r.stderr[-2000:])
            raise SystemExit("blender failed")
        sheet = Image.new("RGBA", (FW * len(YAWS), FH), (0, 0, 0, 0))
        for i in range(len(YAWS)):
            sheet.paste(pixelize(Image.open(f"{prefix}_{i}.png").convert("RGBA")), (i * FW, 0))
        sheet.save(OUT / f"bus_{line}.png")
        mask = Image.new("L", sheet.size, 0)
        for i in range(len(YAWS)):
            frame = sheet.crop((i * FW, 0, (i + 1) * FW, FH))
            mask.paste(glass_mask(Image.open(f"{prefix}_g{i}.png").convert("RGBA"), frame), (i * FW, 0))
        mask.save(OUT / f"bus_{line}_glass.png")
        sheets.append(sheet)
        print("sprites", line)
    # Where the bus touches the road: the lowest opaque row, and the frame's middle.
    a = sheets[0].crop((3 * FW, 0, 4 * FW, FH)).getchannel("A")
    ground = max(y for y in range(FH) if any(a.getpixel((x, y)) for x in range(FW)))
    (OUT / "bus.txt").write_text(
        f"frame {FW} {FH}\nyaws {' '.join(map(str, YAWS))}\nanchor {FW // 2} {ground}\n", encoding="utf-8")
    preview = Image.new("RGBA", (FW * len(YAWS) * 4, FH * len(LINES) * 4), (40, 42, 46, 255))
    for i, s in enumerate(sheets):
        preview.alpha_composite(s.resize((s.width * 4, s.height * 4), Image.NEAREST), (0, i * FH * 4))
    preview.save(ROOT / "docs" / "img" / "ride-bus-sprites.png")
    return 0


if __name__ == "__main__":
    sys.exit(main())
