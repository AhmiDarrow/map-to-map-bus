"""Blender script: builds the parked bus's 3D model and exports it.

Run by tools/make_bus_model.py:  blender -b --factory-startup -P tools/bus_model_blender.py -- <out.fbx> <uv.json>

The bus is built in metres, front toward +X, its left side toward +Y, up +Z,
the ground at Z = 0, centred on the origin. Every face is mapped onto one
2048 x 2048 texture sheet that tools/make_bus_model.py paints:

  side panels  (looking at the side)   left (+Y) and right (-Y) halves
  roof, front, rear                    their own regions
  everything else                      small swatches (tyre, chrome, ram...)

The layout is written to <uv.json> so the painter and the model agree.
"""
import json
import math
import sys

import bmesh
import bpy
from mathutils import Vector

args = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else ["bus.fbx", "uv.json"]
OUT, UVJSON = args[0], args[1]
ZOMBIE = json.load(open(args[2])) if len(args) > 2 else None   # the trophy's meshes (tools/make_bus_model.py)

# ---------------------------------------------------------------- dimensions (metres)
L, W = 6.8, 2.45          # length, width
Z0, Z1 = 0.42, 2.95        # body bottom (skirt), roof top
WHEEL_R, WHEEL_W = 0.48, 0.32
AXLES = (-2.25, 2.0)       # rear, front axle x
RAKE = 0.22                # windscreen leans back this much at the top

# ---------------------------------------------------------------- texture sheet layout (pixels)
TEX = 2048
S = 190                    # pixels per metre on the big panels
REG = {
    # name: (u0, v0, width px, height px)  v from the top of the image
    "side_left": (24, 24, int(L * S), int((Z1 - Z0) * S)),
    "side_right": (24, 24 + int((Z1 - Z0) * S) + 24, int(L * S), int((Z1 - Z0) * S)),
    "roof": (24, 48 + 2 * int((Z1 - Z0) * S) + 24, int(L * S), int(W * S)),
    "front": (int(L * S) + 72, 24, int(W * S), int((Z1 - Z0) * S)),
    "rear": (int(L * S) + 72, 48 + int((Z1 - Z0) * S), int(W * S), int((Z1 - Z0) * S)),
}
SW = 96   # swatch size
SWATCHES = ["tyre", "hub", "chrome", "bumper", "ram", "under", "unit", "bag1", "bag2", "bag3", "can", "glass", "mirror", "lamp", "tail", "strap", "spike", "blood", "wire"]
y0 = REG["roof"][1] + REG["roof"][3] + 24
REG["zbody"] = (1400, 1040, 512, 512)      # the trophy's skin and shirt
REG["zpants"] = (1400, 1576, 256, 256)     # its trousers
for i, name in enumerate(SWATCHES):
    REG["sw_" + name] = (24 + (i % 12) * (SW + 16), y0 + (i // 12) * (SW + 16), SW, SW)

# ---------------------------------------------------------------- scene
bpy.ops.wm.read_factory_settings(use_empty=True)
ROLES = ["body"] + SWATCHES + ["zbody", "zpants"]


def bevel(obj, width, segments, angle_deg=35):
    """Round an object's hard edges (a bevel limited to edges sharper than angle)."""
    mod = obj.modifiers.new("round", "BEVEL")
    mod.width, mod.segments, mod.limit_method = width, segments, "ANGLE"
    mod.angle_limit = math.radians(angle_deg)
    mod.harden_normals = False
    bpy.context.view_layer.objects.active = obj
    bpy.ops.object.modifier_apply(modifier=mod.name)


def new_object(name):
    mesh = bpy.data.meshes.new(name)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    bm = bmesh.new()
    return obj, mesh, bm, bm.faces.layers.int.new("role")


def box(bm, layer, x0, x1, y0, y1, z0, z1, role="body", top_shift=0.0):
    """A closed box; top_shift moves the top face's +X edge back (a raked front)."""
    v = [bm.verts.new(p) for p in (
        (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
        (x0, y0, z1), (x1 - top_shift, y0, z1), (x1 - top_shift, y1, z1), (x0, y1, z1))]
    for f in [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4), (2, 3, 7, 6), (1, 2, 6, 5), (3, 0, 4, 7)]:
        face = bm.faces.new([v[i] for i in f])
        face[layer] = ROLES.index(role)


def cylinder_y(bm, layer, cx, cz, r, y0, y1, cap_role, n=36):
    """A wheel along Y: tread all round, hub caps on both ends."""
    ring0 = [bm.verts.new((cx + r * math.cos(2 * math.pi * k / n), y0, cz + r * math.sin(2 * math.pi * k / n))) for k in range(n)]
    ring1 = [bm.verts.new((cx + r * math.cos(2 * math.pi * k / n), y1, cz + r * math.sin(2 * math.pi * k / n))) for k in range(n)]
    for k in range(n):
        f = bm.faces.new([ring0[k], ring0[(k + 1) % n], ring1[(k + 1) % n], ring1[k]])
        f[layer] = ROLES.index("tyre")
    for ring, flip in ((ring0, True), (ring1, False)):
        f = bm.faces.new(list(reversed(ring)) if flip else ring)
        f[layer] = ROLES.index(cap_role)


# 1. The body shell alone, a closed box with a raked front, cut for the wheels.
body, bmesh_body, bm, layer = new_object("Bus")
box(bm, layer, -L / 2, L / 2, -W / 2, W / 2, Z0, Z1, "body", top_shift=RAKE)
bm.normal_update()
bm.to_mesh(bmesh_body)
bm.free()
bevel(body, 0.12, 4)          # a bus is rounded at every edge and corner
for ax in AXLES:
    bpy.ops.mesh.primitive_cylinder_add(vertices=28, radius=WHEEL_R + 0.1, depth=W + 0.6, location=(ax, 0, WHEEL_R),
                                        rotation=(math.pi / 2, 0, 0))
    cutter = bpy.context.active_object
    mod = body.modifiers.new("arch", "BOOLEAN")
    mod.operation, mod.object, mod.solver = "DIFFERENCE", cutter, "EXACT"
    bpy.context.view_layer.objects.active = body
    bpy.ops.object.modifier_apply(modifier=mod.name)
    bpy.data.objects.remove(cutter, do_unlink=True)

# 2. Everything else, as its own object.
parts, parts_mesh, bm, layer = new_object("Parts")
B = lambda *a, **k: box(bm, layer, *a, **k)
B(-L / 2 + 0.1, L / 2 - RAKE - 0.08, -W / 2 + 0.1, W / 2 - 0.1, Z1, Z1 + 0.06, "body")        # roof cap
B(L / 2 - 0.02, L / 2 + 0.18, -W / 2 + 0.05, W / 2 - 0.05, 0.38, 0.62, "bumper")
B(-L / 2 - 0.16, -L / 2 + 0.02, -W / 2 + 0.05, W / 2 - 0.05, 0.38, 0.62, "bumper")
for z in (0.48, 0.92):                                                                      # the ram
    B(L / 2 + 0.22, L / 2 + 0.32, -W / 2 + 0.1, W / 2 - 0.1, z, z + 0.08, "ram")
for k in range(5):
    y = -W / 2 + 0.22 + k * (W - 0.44) / 4
    B(L / 2 + 0.22, L / 2 + 0.32, y - 0.04, y + 0.04, 0.3, 1.08, "ram")
for side in (-1, 1):                                                                        # mirrors
    ya, yb = sorted((side * (W / 2), side * (W / 2 + 0.28)))
    B(L / 2 - RAKE - 0.3, L / 2 - RAKE - 0.24, ya, yb, 1.9, 1.94, "chrome")
    ym = side * (W / 2 + 0.3)
    B(L / 2 - RAKE - 0.32, L / 2 - RAKE - 0.22, ym - 0.06, ym + 0.06, 1.62, 2.02, "mirror")
B(-L / 2 + 0.3, L / 2 - 0.3, -W / 2 + 0.25, W / 2 - 0.25, 0.24, Z0 - 0.01, "under")         # underbody
for ax in AXLES:                                                                            # wheel wells
    B(ax - WHEEL_R - 0.1, ax + WHEEL_R + 0.1, -W / 2 + 0.34, W / 2 - 0.34, Z0, WHEEL_R + 0.62, "under")
B(0.4, 1.8, -0.65, 0.65, Z1 + 0.06, Z1 + 0.34, "unit")                                       # roof: AC unit
for x0, x1, y0_, y1_, h, role in ((-2.6, -1.9, -0.9, -0.2, 0.36, "bag1"), (-2.6, -1.95, 0.05, 0.85, 0.3, "bag2"),
                                  (-1.8, -1.15, -0.85, 0.0, 0.42, "bag3"), (-1.8, -1.2, 0.15, 0.9, 0.28, "bag1"),
                                  (-1.05, -0.45, -0.8, 0.6, 0.32, "bag2")):
    B(x0, x1, y0_, y1_, Z1 + 0.06, Z1 + 0.06 + h, role)
B(-0.35, 0.05, 0.6, 0.95, Z1 + 0.06, Z1 + 0.48, "can")
for ax in AXLES:                                                                            # wheels
    for side in (-1, 1):
        ya, yb = sorted((side * (W / 2 - 0.04), side * (W / 2 - 0.04 - WHEEL_W)))
        cylinder_y(bm, layer, ax, WHEEL_R, WHEEL_R, ya, yb, "hub")
bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))   # the wheels were wound inward
bm.normal_update()
bm.to_mesh(parts_mesh)
bm.free()
bevel(parts, 0.025, 2, 50)    # soften the parts' edges too

# The trophy: the game's own zombie body (T-pose, arms out) and its trousers,
# strapped upright across the ram, facing out. Its UVs are the game's, moved
# into the trophy's corner of the sheet when the sheet is mapped.
def smoothstep(e0, e1, x):
    t = max(0.0, min(1.0, (x - e0) / (e1 - e0)))
    return t * t * (3 - 2 * t)


def rot(p, pivot, axis, ang):
    """Rotate point p about pivot, around a coordinate axis (0 x, 1 y, 2 z), by ang radians."""
    v = [p[i] - pivot[i] for i in range(3)]
    c, s_ = math.cos(ang), math.sin(ang)
    i, j = [(1, 2), (2, 0), (0, 1)][axis]
    vi, vj = v[i], v[j]
    v[i], v[j] = vi * c - vj * s_, vi * s_ + vj * c
    return tuple(v[k] + pivot[k] for k in range(3))


def pose(p):
    """The game's T-pose body, slumped against the ropes. In the file's own
    coordinates: x across (arms), y up (feet 0, head about 0.98), z forward."""
    x, y, z = p
    # Arms hang down from the shoulders and a little forward.
    if abs(x) > 0.11 and y > 0.6:
        side = 1 if x > 0 else -1
        w = smoothstep(0.11, 0.19, abs(x))
        pivot = (side * 0.14, 0.80, 0.0)
        p = rot(p, pivot, 2, -side * math.radians(64) * w)
        p = rot(p, pivot, 0, -math.radians(18) * w)
    # The upper body sags forward into the ropes.
    w = smoothstep(0.5, 0.62, y)
    p = rot(p, (0, 0.55, 0), 0, -math.radians(8) * w)
    # The head lolls forward and to one side.
    w = smoothstep(0.83, 0.88, y)
    p = rot(p, (0, 0.86, 0.0), 0, -math.radians(28) * w)
    p = rot(p, (0, 0.86, 0.0), 2, math.radians(14) * w)
    # Knees give a little.
    w = smoothstep(0.32, 0.22, y)
    p = rot(p, (0, 0.27, 0.0), 0, math.radians(7) * w)
    return p


trophy, trophy_mesh, bm, layer = new_object("Trophy")
BODY_PTS = []   # the posed body, for fitting the ropes to it
B = lambda *a, **k: box(bm, layer, *a, **k)
zsrc = bm.loops.layers.uv.new("zsrc")
if ZOMBIE:
    ZS = 1.75 / ZOMBIE["height"]        # the game's body is about a metre tall in its file
    fx = L / 2 + 0.34 + 0.12 * ZS        # its back against the ram, facing out to the road
    for part, role in (("body", "zbody"), ("pants", "zpants")):
        mesh_d = ZOMBIE[part]
        vs = []
        for x0, y0_, z0 in mesh_d["verts"]:
            # The game's body faces -Z in its file: turn it round (mirrored
            # across, to keep its sides) so forward is +z, then pose it.
            x, y, z = pose((-x0, y0_, -z0))
            vs.append(bm.verts.new((fx + z * ZS, x * ZS, 0.2 + y * ZS)))
            if part == "body":
                BODY_PTS.append(vs[-1].co.copy())
        for tri in mesh_d["faces"]:
            try:
                f = bm.faces.new([vs[i] for i in tri])
            except ValueError:
                continue   # a duplicate face in the source
            f[layer] = ROLES.index(role)
            for loop, i in zip(f.loops, tri):
                u, v = mesh_d["uvs"][i]
                loop[zsrc].uv = (u, v)
bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
bm.normal_update()
bm.to_mesh(trophy_mesh)
bm.free()
# The game's body is low in polygons: one level of smoothing rounds it out.
sub = trophy.modifiers.new("smooth", "SUBSURF")
sub.levels = sub.render_levels = 1
sub.uv_smooth = "PRESERVE_BOUNDARIES"
bpy.context.view_layer.objects.active = trophy
bpy.ops.object.modifier_apply(modifier=sub.name)

# The ropes, kept crisp (not smoothed with the body).
ropes, ropes_mesh, bm, layer = new_object("Ropes")
B = lambda *a, **k: box(bm, layer, *a, **k)
HANDS = []
if ZOMBIE:
    # Straps across chest, waist and knees, and round the wrists to the ram's ends.
    # Ropes: thin bands round chest, waist and knees, tied back to the ram's
    # end posts; a wrap round each wrist, tied to a post up from the ram.
    # Wrists: where the posed hands hang, tied to a post up from the ram.
    for side in (-1, 1):
        hx, hy, hz = pose((side * 0.42, 0.80, 0.0))
        wy, wz = hx * ZS, 0.2 + hy * ZS
        wx = fx + hz * ZS
        ya, yb = sorted((wy - 0.05, wy + 0.05))
        B(wx - 0.05, wx + 0.03, ya, yb, wz + 0.04, wz + 0.07, "strap")
        B(L / 2 + 0.24, L / 2 + 0.3, ya, yb, 0.5, wz + 0.05, "ram")
        HANDS.append((wy, wz))
    # Spikes: rebar welded to the ram, driven through him and out the front,
    # the last length of each wet with blood.
    def front_at(y, z):
        near = [q for q in BODY_PTS if abs(q.y - y) < 0.07 and abs(q.z - z) < 0.07]
        return max(q.x for q in near) if near else L / 2 + 0.6

    def spike(y, z, out, r0=0.03, n=8):
        x0 = L / 2 + 0.28                 # welded to the ram
        xf = front_at(y, z)               # where it comes out of him
        x1 = xf + out                     # the point
        rings = []
        for x, r in ((x0, r0), (xf, r0 * 0.75), (x1, 0.0)):
            rings.append([bm.verts.new((x, y + r * math.cos(2 * math.pi * k / n), z + r * math.sin(2 * math.pi * k / n)))
                          for k in range(n)] if r > 0 else [bm.verts.new((x, y, z))])
        for seg, role in ((0, "spike"), (1, "blood")):
            a, b = rings[seg], rings[seg + 1]
            for k in range(n):
                if len(b) == 1:
                    f = bm.faces.new([a[k], a[(k + 1) % n], b[0]])
                else:
                    f = bm.faces.new([a[k], a[(k + 1) % n], b[(k + 1) % n], b[k]])
                f[layer] = ROLES.index(role)
        cap = bm.faces.new(list(reversed(rings[0])))
        cap[layer] = ROLES.index("spike")
        return xf

    def blood_run(y, z, xf, length, width=0.05):
        """A wound and the blood running from it down his front."""
        x = xf + 0.006
        B(x - 0.004, x, y - width, y + width, z - 0.05, z + 0.05, "blood")
        B(x - 0.004, x, y - width * 0.4, y + width * 0.4, z - length, z, "blood")

    LIFT = 0.12   # he hangs on them, feet off the ground
    for y, z, out, r0 in ((0.0, 1.22 + LIFT, 0.42, 0.05), (-0.14, 0.96 + LIFT, 0.34, 0.045), (0.2, 1.44 + LIFT, 0.3, 0.04),
                          (0.11, 0.64 + LIFT, 0.28, 0.04), (-0.12, 0.62 + LIFT, 0.22, 0.035)):
        xf = spike(y, z, out, r0)
        blood_run(y, z, xf, 0.25 + 0.25 * (z > 1.0), 0.07)
    # Through each hand, pinning it to its post.
    for wy, wz in HANDS:
        xf = spike(wy, wz, 0.2, 0.03)
        blood_run(wy, wz, xf, 0.18, 0.04)
    # Barbed wire: wrapped round him at chest, stomach, hips and knees (arms
    # in with the body), each wrap run back to the ram's posts and twisted on.
    def tube(points, r=0.011, n=5, role="wire"):
        rings = []
        for i, pt in enumerate(points):
            a = Vector(points[max(i - 1, 0)])
            b = Vector(points[min(i + 1, len(points) - 1)])
            t = (b - a).normalized() if (b - a).length > 1e-6 else Vector((0, 0, 1))
            u = t.cross(Vector((0, 0, 1)))
            if u.length < 1e-3:
                u = t.cross(Vector((1, 0, 0)))
            u.normalize()
            v = t.cross(u)
            rings.append([bm.verts.new(Vector(pt) + r * (math.cos(2 * math.pi * k / n) * u + math.sin(2 * math.pi * k / n) * v))
                          for k in range(n)])
        for ra, rb in zip(rings, rings[1:]):
            for k in range(n):
                f = bm.faces.new([ra[k], ra[(k + 1) % n], rb[(k + 1) % n], rb[k]])
                f[layer] = ROLES.index(role)

    def barbs(points, every=4, size=0.035):
        for i in range(0, len(points), every):
            x, y, z = points[i]
            for dx, dy, dz in ((1, 0.6, 0.4), (-0.3, 1, -0.6)):
                d = Vector((dx, dy, dz)).normalized() * size
                tube([Vector((x, y, z)) - d, Vector((x, y, z)) + d], 0.005, 4)

    def wrap(zc, extra=0.03, turns=1.0, wobble=0.035):
        """One wrap round the body (and arms) at height zc, ends run back to the ram."""
        near = [q for q in BODY_PTS if abs(q.z - zc) < 0.07]
        if not near:
            return
        x0, x1 = min(q.x for q in near), max(q.x for q in near)
        y0, y1 = min(q.y for q in near), max(q.y for q in near)
        cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
        rx, ry = (x1 - x0) / 2 + extra, (y1 - y0) / 2 + extra
        steps = int(36 * turns)
        loop = []
        for i in range(steps + 1):
            th = 2 * math.pi * turns * i / steps - math.pi / 2
            loop.append((cx + rx * math.cos(th), cy + ry * math.sin(th), zc + wobble * math.sin(3 * th) + 0.02 * i / steps))
        post_x = L / 2 + 0.27
        left = [(post_x, -0.62, zc + 0.04), ((post_x + cx) / 2, (cy - ry) - 0.08, zc + 0.02)]
        right = [((post_x + cx) / 2, (cy + ry) + 0.08, zc + 0.05), (post_x, 0.62, zc + 0.07)]
        path = left + loop + right
        tube(path)
        barbs(path)
        # Twisted round the post where it's tied off.
        for py in (-0.62, 0.62):
            twist = [(post_x + 0.05 * math.cos(a), py + 0.05 * math.sin(a), zc + 0.01 * a) for a in
                     [k * math.pi / 6 for k in range(13)]]
            tube(twist, 0.009)

    for zc in (1.38, 1.08, 0.82, 0.5):
        wrap(zc)
    # Round each forearm, down to its post.
    for wy, wz in HANDS:
        arm = [(fx + 0.02 + 0.06 * math.cos(a), wy + 0.06 * math.sin(a), wz + 0.12 + 0.025 * a) for a in
               [k * math.pi / 6 for k in range(25)]]
        arm.append((L / 2 + 0.27, wy, wz + 0.2))
        tube(arm)
        barbs(arm, 5)

    # Blood run down onto the ram and the bumper below him.
    for y in (-0.2, 0.05, 0.18):
        B(L / 2 + 0.31, L / 2 + 0.33, y - 0.03, y + 0.03, 0.4, 1.0, "blood")
bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
bm.normal_update()
bm.to_mesh(ropes_mesh)
bm.free()

# 3. One mesh: the cut shell and the parts.
bpy.ops.object.select_all(action="DESELECT")
body.select_set(True)
parts.select_set(True)
trophy.select_set(True)
ropes.select_set(True)
bpy.context.view_layer.objects.active = body
bpy.ops.object.join()
obj, mesh = body, body.data
for uvl in list(mesh.uv_layers):
    if uvl.name != "zsrc":
        mesh.uv_layers.remove(uvl)
bm = bmesh.new()
bm.from_mesh(mesh)
role_layer = bm.faces.layers.int.get("role")
# Faces the arch cut made inside the shell are wheel well, not paintwork.
for f in bm.faces:
    if ROLES[f[role_layer]] != "body":
        continue
    c = f.calc_center_median()
    if any(math.hypot(c.x - ax, c.z - WHEEL_R) < WHEEL_R + 0.13 for ax in AXLES) and abs(f.normal.y) < 0.9:
        f[role_layer] = ROLES.index("under")

# ---------------------------------------------------------------- UVs
uv = bm.loops.layers.uv.new("UVMap")
zsrc = bm.loops.layers.uv.get("zsrc")


def to_uv(region, a, b, a0, a1, b0, b1, flip_a=False):
    """Map (a, b) in [a0, a1] x [b0, b1] into a region; b runs up the image."""
    u0, v0, w, h = REG[region]
    ta = (a - a0) / (a1 - a0)
    if flip_a:
        ta = 1 - ta
    tb = (b - b0) / (b1 - b0)
    px = u0 + ta * w
    py = v0 + (1 - tb) * h
    return (px / TEX, 1 - py / TEX)


for f in bm.faces:
    role = ROLES[f[role_layer]]
    n = f.normal
    ax_ = max(range(3), key=lambda i: abs(n[i]))
    for loop in f.loops:
        x, y, z = loop.vert.co
        if role == "body":
            if ax_ == 1:   # sides: x along, z up
                if n[1] > 0:
                    loop[uv].uv = to_uv("side_left", x, z, -L / 2, L / 2, Z0, Z1, flip_a=True)
                else:
                    loop[uv].uv = to_uv("side_right", x, z, -L / 2, L / 2, Z0, Z1)
            elif ax_ == 2 and n[2] > 0:   # roof
                loop[uv].uv = to_uv("roof", x, y, -L / 2, L / 2, -W / 2, W / 2)
            elif ax_ == 0 and n[0] > 0:   # front, looking at it: +Y on the right
                loop[uv].uv = to_uv("front", y, z, -W / 2, W / 2, Z0, Z1)
            elif ax_ == 0:                 # rear
                loop[uv].uv = to_uv("rear", y, z, -W / 2, W / 2, Z0, Z1, flip_a=True)
            else:
                loop[uv].uv = to_uv("sw_under", 0.5, 0.5, 0, 1, 0, 1)
        elif role in ("zbody", "zpants"):
            u, v = loop[zsrc].uv
            u0, v0, w, h = REG[role]
            loop[uv].uv = ((u0 + u * w) / TEX, 1 - (v0 + v * h) / TEX)
        elif role == "hub":
            # Wheel faces: the swatch is painted as a whole wheel; map it round
            # the axle so the tyre, rim and hub land in the right rings.
            ax = min(AXLES, key=lambda q: abs(q - x))
            loop[uv].uv = to_uv("sw_hub", 0.5 + 0.48 * (x - ax) / WHEEL_R, 0.5 + 0.48 * (z - WHEEL_R) / WHEEL_R, 0, 1, 0, 1)
        else:
            # Swatch parts: project onto the face's plane, tile inside the swatch.
            a, b = ((y, z) if ax_ == 0 else (x, z) if ax_ == 1 else (x, y))
            fa, fb = (a * 2.0) % 1.0, (b * 2.0) % 1.0
            loop[uv].uv = to_uv("sw_" + role, 0.08 + 0.84 * fa, 0.08 + 0.84 * fb, 0, 1, 0, 1)

if zsrc is not None:
    bm.loops.layers.uv.remove(zsrc)
bm.to_mesh(mesh)
bm.free()

mat = bpy.data.materials.new("BusSkin")
mesh.materials.clear()
mesh.materials.append(mat)
bpy.ops.object.select_all(action="DESELECT")
obj.select_set(True)
bpy.context.view_layer.objects.active = obj
# Smooth shading on the curves, crisp creases where panels meet.
bpy.ops.object.shade_smooth_by_angle(angle=math.radians(40))

# ---------------------------------------------------------------- the game's axes
# The game wants the front toward +Y, the left side toward -X, up +Z, and the
# mesh centred on its origin (the vehicle script lifts it by half its height).
from mathutils import Matrix
mesh.transform(Matrix.Rotation(math.pi / 2, 4, "Z"))
xs = [v.co.x for v in mesh.vertices]
ys = [v.co.y for v in mesh.vertices]
zs = [v.co.z for v in mesh.vertices]
centre = Vector(((max(xs) + min(xs)) / 2, (max(ys) + min(ys)) / 2, (max(zs) + min(zs)) / 2))
mesh.transform(Matrix.Translation(-centre))
bbox = (max(xs) - min(xs), max(ys) - min(ys), max(zs) - min(zs))
# Its shaders read a second UV set: the same map again.
uv2 = mesh.uv_layers.new(name="UVMap2")
for i, d in enumerate(mesh.uv_layers["UVMap"].data):
    uv2.data[i].uv = d.uv
mesh.uv_layers.active_index = 0

with open(UVJSON, "w") as fh:
    json.dump({"tex": TEX, "S": S, "L": L, "W": W, "Z0": Z0, "Z1": Z1, "axles": AXLES, "wheel_r": WHEEL_R,
               "rake": RAKE, "regions": REG, "bbox": bbox, "centre_z": centre.z}, fh, indent=1)

bpy.ops.export_scene.fbx(filepath=OUT, use_selection=True, object_types={"MESH"}, apply_unit_scale=True,
                         apply_scale_options="FBX_SCALE_NONE", global_scale=1.0, axis_forward="-Z", axis_up="Y",
                         bake_space_transform=False, mesh_smooth_type="OFF", use_mesh_modifiers=True,
                         add_leaf_bones=False, bake_anim=False, path_mode="STRIP", embed_textures=False)
print("exported", OUT)
