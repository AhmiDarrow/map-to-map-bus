"""The bus stop booth and the parked bus, as a PZ tile sheet.

The parked bus is the loading screen's bus (java/src/maptomapbus/Scene.java,
buildBus): same shape, liveries, stripe, boarded windows and roof luggage,
modelled again at four times the detail so it reads like the game's own
painted tiles: 32 model cells to a tile edge, about 2 screen pixels each,
muted colours, grime low on the body, rust, recessed glass with highlights,
corner shading, dark edges and a soft ground shadow.

They are scenery, not vehicles. Each object is drawn whole, then cut into one
sprite per square: a sprite holds the pixels whose model cell stands on its
square, so the game's back-to-front square order shows the whole object.

Sizes: the bus is 4.5 x 1.5 tiles and 2 tiles tall in the game's units, about
half a real bus, on a 5 x 2 footprint. The booth is 3 x 2 tiles.

Writes, under MapToMapBus/:
  common/media/texturepacks/MapToMapBus.pack   the sheet
  common/media/MapToMapBus.tiles               tile properties
  42/media/lua/shared/MapToMapBus/MapToMapBus_Tiles.lua   which sprite goes where
and docs/tiles-preview.png.

    python tools/make_tiles.py
"""
from __future__ import annotations

import math
import struct
import sys
from io import BytesIO
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parents[1]
MOD = ROOT / "MapToMapBus"
PACK_NAME = "MapToMapBus"
SHEET = "maptomapbus_01"
TILE_ID = 7642          # Springfield uses 5921-5923
CELL = (128, 256)
COLS = 8
VOX = 32                # model cells per tile edge
FLOOR_Y = 192           # the tile's back corner, in sprite pixels

# Face light, as the game's tiles are lit: tops brightest, the south-west
# (left) faces next, the south-east (right) faces darkest.
TOP, LEFT, RIGHT = 1.0, 0.86, 0.70


def rgb(c: int) -> tuple[int, int, int]:
    return (c >> 16) & 255, (c >> 8) & 255, c & 255


def mute(c, k: float = 0.18):
    """Pull a colour toward its grey, the game's washed-out palette."""
    g = sum(c) / 3
    return tuple(round(v + (g - v) * k) for v in c)


def hashn(x, y, z, seed=0):
    """Stable per-cell noise in [0, 1)."""
    s = np.sin(x * 12.9898 + y * 78.233 + z * 37.719 + seed * 4.1) * 43758.5453
    return s - np.floor(s)


def smooth(x, y, z, scale, seed=0):
    """Blotchy noise in about [0, 1] for rust and grime patches."""
    return 0.5 + 0.25 * (np.sin(x / scale + seed) * np.cos(z / scale * 1.3 + seed * 2)
                         + np.sin((y + x) / (scale * 0.7) + seed * 3) * np.cos(z / scale * 0.8))


# ---------------------------------------------------------------- models

class Model:
    """A grid of cells; each holds a material name (or nothing)."""

    def __init__(self, nx, ny, nz):
        self.shape = (nx, ny, nz)
        self.mat = np.zeros(self.shape, dtype=np.int16)   # 0 = empty
        self.names = [None]
        self.colour = {}
        self.noise = {}
        self.grime = {}

    def material(self, name, colour, noise=0.04, grime=0.0):
        if name not in self.names:
            self.names.append(name)
        self.colour[name] = colour
        self.noise[name] = noise
        self.grime[name] = grime
        return self.names.index(name)

    def id(self, name):
        return self.names.index(name)

    def box(self, x0, x1, y0, y1, z0, z1, name):
        """Fill an inclusive box (clipped to the grid). name None empties it."""
        nx, ny, nz = self.shape
        x0, y0, z0 = max(0, x0), max(0, y0), max(0, z0)
        x1, y1, z1 = min(nx - 1, x1), min(ny - 1, y1), min(nz - 1, z1)
        if x0 > x1 or y0 > y1 or z0 > z1:
            return
        self.mat[x0:x1 + 1, y0:y1 + 1, z0:z1 + 1] = 0 if name is None else self.id(name)

    def paint(self, x0, x1, y0, y1, z0, z1, name, only=None):
        """Recolour filled cells in a box (optionally only cells of material `only`)."""
        nx, ny, nz = self.shape
        sl = (slice(max(0, x0), min(nx, x1 + 1)), slice(max(0, y0), min(ny, y1 + 1)), slice(max(0, z0), min(nz, z1 + 1)))
        part = self.mat[sl]
        mask = part > 0 if only is None else np.isin(part, [self.id(o) for o in ([only] if isinstance(only, str) else only)])
        part[mask] = self.id(name)

    def where(self, fn, name, only=None):
        """Recolour filled cells where fn(x, y, z) (numpy arrays) is true."""
        x, y, z = np.indices(self.shape)
        mask = fn(x, y, z) & (self.mat > 0)
        if only is not None:
            mask &= np.isin(self.mat, [self.id(o) for o in ([only] if isinstance(only, str) else only)])
        self.mat[mask] = self.id(name)

    def limb(self, p0, p1, r0, r1, name, squash=1.0, only_empty=False):
        """Fill a tapered capsule from p0 (radius r0) to p1 (radius r1).
        squash > 1 thins it front to back (along x)."""
        p0, p1 = np.array(p0, float), np.array(p1, float)
        lo = np.floor(np.minimum(p0, p1) - max(r0, r1) - 1).astype(int).clip(0)
        hi = np.minimum(np.ceil(np.maximum(p0, p1) + max(r0, r1) + 1).astype(int), np.array(self.shape) - 1)
        x, y, z = np.meshgrid(*(np.arange(lo[i], hi[i] + 1) for i in range(3)), indexing="ij")
        pts = np.stack([x + 0.5, y + 0.5, z + 0.5], -1)
        d = p1 - p0
        t = np.clip(((pts - p0) @ d) / max(d @ d, 1e-9), 0, 1)
        near = p0 + t[..., None] * d
        off = pts - near
        off[..., 0] *= squash
        inside = np.sqrt((off ** 2).sum(-1)) <= r0 + (r1 - r0) * t
        sub = self.mat[lo[0]:hi[0] + 1, lo[1]:hi[1] + 1, lo[2]:hi[2] + 1]
        if only_empty:
            inside &= sub == 0
        sub[inside] = self.id(name)

    def carve(self, fn, name=None):
        x, y, z = np.indices(self.shape)
        mask = fn(x, y, z)
        self.mat[mask] = 0 if name is None else self.id(name)


# ---------------------------------------------------------------- the bus

LIVERIES = {  # Scene.livery: body, stripe, roof, trim
    "SlowHound": (0x8794a8, 0x34405a, 0xa9b2bf, 0x5a6577),
    "DoxsonSprint": (0xb77a4a, 0x5a2e1a, 0xc9a283, 0x865533),
    "Trailwaze": (0x6f9473, 0x28432f, 0x9cb69d, 0x4c6b50),
    "Megabust": (0xc4a556, 0x33355e, 0xd6c48e, 0x8d7637),
}
BL, BW, BH = 144, 48, 64     # 4.5 x 1.5 tiles, 2 tall
WHEELS = (30, 114)
WR, WZ = 9, 9                # wheel radius and axle height


def bus_model(line: str) -> Model:
    """+x is the front, +y the door side (the side the camera sees)."""
    body, stripe, roof, trim = (mute(rgb(c)) for c in LIVERIES[line])
    m = Model(BL + 12, BW, BH)   # room in front for the ram and its passenger
    m.material("body", body, 0.035, grime=0.22)
    m.material("stripe", stripe, 0.03, grime=0.1)
    m.material("trim", trim, 0.03, grime=0.15)
    m.material("roof", roof, 0.05, grime=0.0)
    m.material("rust", (112, 72, 44), 0.12)
    m.material("rust2", (84, 52, 34), 0.12)
    m.material("under", (28, 28, 28), 0.03)
    m.material("tyre", (30, 30, 31), 0.05)
    m.material("hub", (138, 140, 142), 0.05)
    m.material("hubdark", (84, 86, 88), 0.04)
    m.material("glass", (40, 50, 60), 0.02)
    m.material("glasshi", (92, 110, 124), 0.02)
    m.material("grille", (36, 36, 37), 0.03)
    m.material("lamp", (224, 214, 168), 0.02)
    m.material("tail", (128, 40, 34), 0.03)
    m.material("sign", (216, 164, 58), 0.03)
    m.material("signink", (60, 44, 20), 0.02)
    m.material("bumper", (60, 60, 62), 0.04)
    m.material("ply", (154, 123, 82), 0.06)
    m.material("plyline", (110, 84, 52), 0.04)
    m.material("unit", (150, 152, 148), 0.04)
    m.material("unitdark", (104, 106, 102), 0.03)
    for i, c in enumerate([(93, 82, 67), (70, 76, 64), (112, 60, 44), (78, 72, 92), (128, 112, 84)]):
        m.material(f"bag{i}", c, 0.05)
    m.material("rope", (170, 150, 104), 0.03)

    # Body shell, between the wheel arches and up to the roof.
    m.box(1, BL - 2, 1, BW - 2, 7, 56, "body")
    m.box(4, BL - 5, 6, BW - 7, 4, 6, "under")
    # Rounded roof edges along both sides and the ends.
    r = 5
    def rounded(x, y, z):
        top = 57 - r
        dy = np.maximum(np.maximum(0, (1 + r) - y), np.maximum(0, y - (BW - 2 - r)))
        dx = np.maximum(np.maximum(0, (1 + r) - x), np.maximum(0, x - (BL - 2 - r)))
        d = np.maximum(dx, dy)
        return (z > top) & (d * d + (z - top) ** 2 > r * r)
    m.carve(rounded)
    m.where(lambda x, y, z: z >= 54, "roof")
    # Wheel arches: cut the body away round each wheel, dark inside.
    for cx in WHEELS:
        arch = lambda x, y, z, cx=cx: ((x - cx) ** 2 + (z - WZ) ** 2 <= (WR + 3) ** 2) & ((y < 8) | (y > BW - 9))
        m.carve(arch)
        m.where(lambda x, y, z, cx=cx: ((x - cx) ** 2 + (z - WZ) ** 2 <= (WR + 4) ** 2) & (y >= 8) & (y <= BW - 9), "under")
        # Tyres and hubs.
        for y0, y1, face in ((2, 7, 2), (BW - 8, BW - 3, BW - 3)):
            m.carve(lambda x, y, z, cx=cx, y0=y0, y1=y1: ((x - cx) ** 2 + (z - WZ) ** 2 <= WR ** 2) & (y >= y0) & (y <= y1), "tyre")
            m.carve(lambda x, y, z, cx=cx, face=face: ((x - cx) ** 2 + (z - WZ) ** 2 <= 16) & (y == face), "hub")
            m.carve(lambda x, y, z, cx=cx, face=face: ((x - cx) ** 2 + (z - WZ) ** 2 <= 2) & (y == face), "hubdark")
    # Lower trim band and the livery stripe.
    m.where(lambda x, y, z: (z >= 7) & (z <= 10), "trim", only="body")
    m.where(lambda x, y, z: (z >= 22) & (z <= 25), "stripe", only="body")
    m.where(lambda x, y, z: (z >= 48) & (z <= 49), "trim", only="body")

    # Side windows: glass set one cell in, pillars between.
    door = (118, 134)
    boarded = (52, 75)
    def side_window(x):
        return (x >= 7) & (x <= BL - 8) & ((x - 7) % 24 > 2) & ~((x >= door[0] - 2) & (x <= door[1] + 2))
    for y_out, y_in in ((1, 2), (BW - 2, BW - 3)):
        win = lambda x, y, z, y_out=y_out: side_window(x) & (y == y_out) & (z >= 28) & (z <= 46)
        m.carve(win)
        m.carve(lambda x, y, z, y_in=y_in: side_window(x) & (y == y_in) & (z >= 28) & (z <= 46), "glass")
    # Boarded-up windows on the near side, as on the loading screen.
    m.box(boarded[0], boarded[1], BW - 2, BW - 2, 28, 46, "ply")
    m.where(lambda x, y, z: (x >= boarded[0]) & (x <= boarded[1]) & (y == BW - 2) & (z >= 28) & (z <= 46) & (z % 5 == 0), "plyline")
    # The door: two tall panes in a frame, set in.
    m.box(door[0], door[1], BW - 2, BW - 2, 8, 47, None)
    m.box(door[0], door[1], BW - 3, BW - 3, 8, 47, "trim")
    for x0, x1 in ((door[0] + 2, 125), (127, door[1] - 2)):
        m.box(x0, x1, BW - 3, BW - 3, 14, 45, "glass")
    # Front: windscreen, destination sign, grille, lamps, bumper, mirrors.
    m.box(BL - 2, BL - 2, 4, BW - 5, 30, 50, None)
    m.box(BL - 3, BL - 3, 4, BW - 5, 30, 50, "glass")
    m.box(BL - 3, BL - 3, 23, 24, 30, 50, "trim")
    m.box(BL - 2, BL - 2, 10, BW - 11, 51, 54, "sign")
    m.where(lambda x, y, z: (x == BL - 2) & (y >= 13) & (y <= BW - 14) & (z >= 52) & (z <= 53) & (y % 3 != 0), "signink", only="sign")
    m.box(BL - 2, BL - 2, 14, BW - 15, 11, 19, "grille")
    m.where(lambda x, y, z: (x == BL - 2) & (y >= 14) & (y <= BW - 15) & (z >= 11) & (z <= 19) & (z % 2 == 0), "under", only="grille")
    for y0 in (4, BW - 10):
        m.box(BL - 2, BL - 1, y0, y0 + 5, 13, 17, "lamp")
    m.box(BL - 1, BL - 1, 2, BW - 3, 7, 10, "bumper")
    for y0 in (0, BW - 1):
        m.box(BL - 4, BL - 3, y0, y0, 34, 41, "bumper")
    # Rear: window, tail lamps, bumper.
    m.box(1, 1, 6, BW - 7, 36, 50, None)
    m.box(2, 2, 6, BW - 7, 36, 50, "glass")
    for y0 in (3, BW - 8):
        m.box(1, 1, y0, y0 + 4, 13, 17, "tail")
    m.box(0, 0, 2, BW - 3, 7, 10, "bumper")
    # Glass catches the sky in diagonal streaks.
    m.where(lambda x, y, z: ((x + y - z * 2) % 23 < 3) | ((x + y - z * 2) % 23 == 6), "glasshi", only="glass")
    # Roof: luggage under ropes, the air-conditioning unit.
    bags = [(30, 41, 8, 20, 58, 62, "bag0"), (30, 39, 22, 38, 58, 61, "bag1"), (43, 54, 9, 23, 58, 63, "bag2"),
            (42, 52, 25, 39, 58, 60, "bag3"), (56, 64, 10, 36, 58, 61, "bag4"), (45, 50, 26, 34, 61, 62, "bag0")]
    for x0, x1, y0, y1, z0, z1, name in bags:
        m.box(x0, x1, y0, y1, z0, z1, name)
    for x in (36, 48, 60):
        m.where(lambda xx, y, z, x=x: (xx == x) & (z >= 58) & (y >= 8) & (y <= 39), "rope", only=[f"bag{i}" for i in range(5)])
    m.box(80, 103, 12, 35, 57, 61, "unit")
    m.where(lambda x, y, z: (x >= 82) & (x <= 101) & (y >= 14) & (y <= 33) & (z == 61) & (x % 3 == 0), "unitdark", only="unit")
    # Rust: blotches low on the body, round the arches and along the seams.
    m.where(lambda x, y, z: (z < 22) & (smooth(x, y, z, 5, seed=len(line)) > 0.86), "rust", only=["body", "trim"])
    m.where(lambda x, y, z: (smooth(x, y, z, 3, seed=len(line) + 7) > 0.93), "rust2", only=["body", "roof", "trim"])
    beat_up(m, line)
    return m


def beat_up(m: Model, line: str) -> None:
    """Years on the road after the end of the world: dents, rust, bullet
    holes, a primer patch, welded plates and mesh, a ram on the front with a
    zombie roped to it, and blood."""
    seed = len(line)
    m.material("plate", (92, 94, 90), 0.09, grime=0.2)
    m.material("rivet", (50, 50, 48), 0.02)
    m.material("primer", (128, 126, 118), 0.07, grime=0.15)
    m.material("mesh", (66, 68, 66), 0.05)
    m.material("hole", (16, 16, 16), 0.0)
    m.material("crack", (150, 166, 176), 0.02)
    m.material("ram", (66, 60, 54), 0.09)
    m.material("blood", (84, 12, 10), 0.12)
    m.material("blood2", (118, 20, 16), 0.12)
    m.material("skin", (128, 140, 110), 0.07)
    m.material("skindark", (96, 106, 84), 0.05)
    m.material("shirt", (96, 78, 64), 0.08)
    m.material("pants", (52, 56, 66), 0.06)
    m.material("hair", (40, 34, 30), 0.04)
    m.material("can", (138, 42, 32), 0.05)
    near, front = BW - 2, BL - 2
    paintable = ["body", "trim", "stripe", "rust", "rust2"]
    x, y, z = np.indices(m.shape)

    # Dents: the outer skin pushed in, low down, along the roof line, on the nose.
    skin = np.isin(m.mat, [m.id(n) for n in paintable])
    dent = skin & (((y == near) & ((z <= 21) | (z >= 50))) | ((x == front) & (z <= 28))) \
        & (smooth(x, y, z, 2.2, seed=seed + 11) > 0.84)
    m.mat[dent] = 0
    # A primer-grey repair panel, rust running down from the windows, more rust low.
    m.where(lambda x, y, z: (x >= 84) & (x <= 104) & (y >= near - 1) & (z >= 8) & (z <= 21), "primer", only=paintable)
    m.where(lambda x, y, z: (y >= near - 1) & (z >= 11) & (z <= 27) & (((x - 7) % 24 == 9) | ((x - 7) % 24 == 17))
            & (hashn(x, y, z // 3, seed) > 0.35), "rust2", only=paintable + ["primer"])
    m.where(lambda x, y, z: (z < 30) & (smooth(x, y, z, 4, seed=seed + 2) > 0.8), "rust", only=paintable)
    # A welded plate over the first window, mesh over the fourth.
    m.box(9, 31, near, near, 27, 47, "plate")
    m.where(lambda x, y, z: (y == near) & ((x == 10) | (x == 30) | (z == 28) | (z == 46)) & (x % 3 == 0) & (z % 3 == 1),
            "rivet", only="plate")
    m.where(lambda x, y, z: (y == near) & (smooth(x, y, z, 2, seed=seed + 4) > 0.75), "rust", only="plate")
    empty = m.mat == 0
    m.mat[empty & (x >= 82) & (x <= 102) & (y == near) & (z >= 28) & (z <= 46) & ((x % 3 == 0) | (z % 3 == 0))] = m.id("mesh")
    # Mesh guard over the windscreen, one headlight smashed.
    empty = m.mat == 0
    m.mat[empty & (x == front) & (y >= 4) & (y <= BW - 5) & (z >= 30) & (z <= 50) & ((y % 7 == 3) | (z % 7 == 2))] = m.id("mesh")
    m.where(lambda x, y, z: (y >= BW - 10), "hole", only="lamp")
    # A cracked side window: a star of cracks.
    dx, dz = x - 44, z - 38
    r = np.sqrt(dx * dx + dz * dz)
    a = np.arctan2(dz, dx) * 7 / np.pi
    star = (r < 10) & ((np.abs(a - np.round(a)) < 0.12) | ((r > 2.5) & (r < 3.6)))
    m.mat[star & (y == BW - 3) & np.isin(m.mat, [m.id("glass"), m.id("glasshi")])] = m.id("crack")
    # Bullet holes.
    m.where(lambda x, y, z: ((y == near) | (x == front)) & (hashn(x, y, z, seed + 5) > 0.994), "hole",
            only=paintable + ["primer", "plate"])

    # The ram: two rails and uprights welded to the bumper.
    for z0 in (5, 15):
        m.box(BL + 1, BL + 2, 2, BW - 3, z0, z0 + 1, "ram")
    for y0 in range(3, BW - 3, 6):
        m.box(BL + 1, BL + 2, y0, y0, 3, 18, "ram")
    for y0 in (6, BW - 7):
        m.box(BL, BL, y0, y0 + 1, 7, 10, "ram")
    m.where(lambda x, y, z: (x >= BL) & (smooth(x, y, z, 2, seed=seed + 9) > 0.72), "rust", only="ram")

    # The passenger: a zombie roped upright to the ram, slumped, head lolling,
    # arms hanging over the ropes. Built from tapered limbs, not blocks.
    m.material("skin", (146, 150, 128), 0.09)
    m.material("skinpale", (166, 168, 146), 0.07)
    m.material("bruise", (104, 108, 96), 0.06)
    m.material("shirt", (110, 104, 88), 0.09, grime=0.3)
    m.material("pants", (58, 64, 78), 0.07, grime=0.2)
    m.material("shoe", (40, 34, 30), 0.05)
    m.material("socket", (40, 34, 32), 0.02)
    m.material("gore", (70, 10, 10), 0.1)
    cx, cy = BL + 6.5, BW / 2
    # Legs, a little apart, knees sagging forward.
    for side in (-1, 1):
        m.limb((cx, cy + side * 2.6, 22), (cx + 1.2, cy + side * 3.4, 12), 2.3, 1.9, "pants", 1.2)
        m.limb((cx + 1.2, cy + side * 3.4, 12), (cx + 0.2, cy + side * 3.8, 3), 1.9, 1.5, "pants", 1.2)
        m.limb((cx + 0.2, cy + side * 3.8, 2), (cx + 2.2, cy + side * 3.8, 1.5), 1.5, 1.4, "shoe", 1.0)
    # One trouser leg torn away below the knee.
    m.where(lambda x, y, z: (y < cy) & (z >= 4) & (z <= 10) & (x >= BL), "skin", only="pants")
    # Torso, leaning out against the ropes, and the shoulders.
    m.limb((cx, cy, 23), (cx + 1.0, cy, 34), 4.6, 4.4, "shirt", 1.7)
    m.limb((cx + 0.8, cy - 5.5, 35), (cx + 0.8, cy + 5.5, 35), 2.4, 2.4, "shirt", 1.4)
    # Neck and a drooping head, tipped forward and to one side.
    m.limb((cx + 0.8, cy + 0.3, 36), (cx + 2.0, cy + 1.4, 38.5), 1.5, 1.4, "skin", 1.0)
    m.limb((cx + 2.6, cy + 2.0, 40.5), (cx + 2.9, cy + 2.4, 42), 3.0, 2.8, "skin", 1.05)
    # Arms: the left hangs over the chest rope, the right is hooked over the top
    # rope with the forearm dangling. Sleeves to the elbow, bare forearms.
    for (sh, el, ha) in (((cx + 0.8, cy - 6.5, 35), (cx + 2.3, cy - 12.5, 30), (cx + 3.4, cy - 14.5, 22.5)),
                         ((cx + 0.8, cy + 6.5, 35), (cx + 1.6, cy + 12.5, 33.5), (cx + 3.2, cy + 15.5, 26))):
        m.limb(sh, el, 1.8, 1.5, "shirt", 1.0)
        m.limb(el, ha, 1.4, 1.1, "skin", 1.0)
        m.limb(ha, (ha[0] + 0.6, ha[1] + (1 if ha[1] > cy else -1) * 0.6, ha[2] - 2.2), 1.3, 0.9, "skinpale", 1.0)
    x, y, z = np.indices(m.shape)
    ours = np.isin(m.mat, [m.id(n) for n in ("skin", "skinpale", "shirt", "pants")]) & (x >= BL)
    # Torn shirt hem and holes, mottled dead skin.
    hem = (m.mat == m.id("shirt")) & (z <= 25 + 2 * hashn(y, 0, 0, 3)) & (x >= BL)
    m.mat[hem] = m.id("skin")
    m.mat[(m.mat == m.id("shirt")) & (smooth(x, y, z, 1.4, seed=21) > 0.83)] = m.id("skin")
    m.mat[(m.mat == m.id("skin")) & (smooth(x, y, z, 1.2, seed=22) > 0.74)] = m.id("bruise")
    # Hair: ragged, over the back and top of the head.
    hx, hy, hz = cx + 2.75, cy + 2.2, 41.2
    head = (np.isin(m.mat, [m.id("skin"), m.id("bruise")])) & ((x - hx) ** 2 + (y - hy) ** 2 + (z - hz) ** 2 <= 16)
    m.mat[head & ((z > hz + 0.6 + hashn(x, y, 0, 4) * 1.5) | (x < hx - 1.5))] = m.id("hair")
    # Face (on the side toward the camera's view of the front): sunken eyes, a torn open mouth.
    face_x = int(round(hx + 2.6))
    for dy in (-1.3, 1.3):
        m.box(face_x - 1, face_x, int(round(hy + dy)), int(round(hy + dy)), int(round(hz + 0.5)), int(round(hz + 0.5)), "socket")
    m.box(face_x - 1, face_x, int(round(hy - 0.6)), int(round(hy + 0.6)), int(round(hz - 1.8)), int(round(hz - 1.2)), "gore")
    # Straps: around chest, waist and legs, and back to the ram.
    m.material("strap", (92, 72, 46), 0.05)
    body = np.isin(m.mat, [m.id(n) for n in ("skin", "skinpale", "bruise", "shirt", "pants")]) & (x >= BL)
    for zb in (30, 24, 10):
        m.mat[body & (z == zb)] = m.id("strap")
        m.box(BL + 3, int(cx), int(cy - 7), int(cy + 7), zb, zb, "strap") if zb != 10 else \
            m.box(BL + 3, int(cx), int(cy - 6), int(cy + 6), zb, zb, "strap")
    # Blood: down the passenger and the ram, sprayed over the nose and front quarter.
    m.where(lambda x, y, z: (x >= BL) & (smooth(x, y, z, 1.6, seed=seed + 13) > 0.7), "blood",
            only=["shirt", "pants", "ram", "skin", "bruise"])
    m.where(lambda x, y, z: (x >= BL) & (np.abs(y - (cy + 2)) <= 2.2 - (37 - z) * 0.05) & (z >= 22) & (z <= 37)
            & (hashn(x, y, z // 2, seed) > 0.25), "blood2", only=["shirt", "skin", "bruise"])
    m.where(lambda x, y, z: (x >= BL) & (z <= 20) & (hashn(x, y, 0, seed + 1) > 0.9), "blood", only=["pants", "ram", "strap"])
    m.where(lambda x, y, z: ((x >= front - 1) | ((y >= near - 1) & (x > BL - 40))) & (z < 34)
            & (smooth(x, y, z, 1.8, seed=seed + 17) > 0.72), "blood",
            only=paintable + ["bumper", "grille", "lamp", "under"])
    m.where(lambda x, y, z: (y >= near - 1) & (x > BL - 36) & (z < 20) & (hashn(x, y, z, seed + 3) > 0.93), "blood2",
            only=paintable + ["bumper"])
    # Roof: a spare tyre and a fuel can.
    d2 = (x - 70) ** 2 + (y - 30) ** 2
    m.mat[(d2 <= 36) & (d2 >= 6) & (z >= 58) & (z <= 60)] = m.id("tyre")
    m.box(70, 75, 10, 15, 58, 63, "can")


# ---------------------------------------------------------------- the booth

GLYPHS = {
    "B": ["110", "101", "110", "101", "110"],
    "U": ["101", "101", "101", "101", "111"],
    "S": ["011", "100", "010", "001", "110"],
}
# 3 x 2 tiles (96 x 64 cells), front on +y. The ticket kiosk takes the west
# tile, both rows; a shelter with a bench and a timetable takes the back row
# of the other two; the front row there is the kerb where riders wait (kept
# free, so nothing tall stands over them). A sign on the shelter roof says
# BUS over the four lines' colours.
WL, WW, WH = 96, 64, 90


def booth_model() -> Model:
    m = Model(WL, WW, WH)
    m.material("slab", (150, 148, 140), 0.05, grime=0.1)
    m.material("slabline", (120, 118, 112), 0.03)
    m.material("kerb", (176, 174, 166), 0.04, grime=0.1)
    m.material("siding", (196, 186, 158), 0.03, grime=0.18)
    m.material("sidingline", (158, 148, 124), 0.03, grime=0.18)
    m.material("skirt", (112, 88, 72), 0.06)
    m.material("trim", (62, 88, 70), 0.03)
    m.material("glass", (40, 50, 60), 0.02)
    m.material("glasshi", (92, 110, 124), 0.02)
    m.material("pane", (78, 94, 104), 0.02)
    m.material("wood", (138, 104, 66), 0.06)
    m.material("wooddark", (104, 78, 50), 0.05)
    m.material("door", (122, 58, 46), 0.04, grime=0.1)
    m.material("knob", (200, 180, 110), 0.02)
    m.material("roofing", (62, 64, 68), 0.07)
    m.material("metal", (58, 76, 64), 0.04)
    m.material("paper", (214, 210, 196), 0.03)
    m.material("paperline", (110, 110, 118), 0.02)
    m.material("sign", (232, 224, 200), 0.02)
    m.material("ink", (36, 36, 44), 0.02)
    for k, c in LIVERIES.items():
        m.material(k, mute(rgb(c[0])), 0.02)

    # Ground: a slab under it all, a raised kerb along the front.
    m.box(0, WL - 1, 0, WW - 1, 0, 1, "slab")
    m.where(lambda x, y, z: (z == 1) & ((x % 16 == 0) | (y % 16 == 0)), "slabline", only="slab")
    m.box(32, WL - 1, WW - 8, WW - 1, 0, 3, "kerb")
    m.where(lambda x, y, z: (y >= WW - 8) & (x >= 32) & (x % 12 == 0), "slabline", only="kerb")

    # The kiosk: clapboard walls on a brick skirt, a ticket window in front,
    # a door and a side window facing the shelter.
    m.box(2, 30, 4, 60, 2, 54, "siding")
    m.where(lambda x, y, z: (z % 4 == 0), "sidingline", only="siding")
    m.paint(2, 30, 4, 60, 2, 6, "skirt")
    for x0, y0 in ((2, 60), (30, 60), (30, 4)):
        m.box(x0 - (1 if x0 == 30 else 0), x0, y0 - (1 if y0 == 60 else 0), y0 + (0 if y0 == 60 else 1), 2, 54, "trim")
    m.box(8, 24, 60, 60, 22, 40, None)
    m.box(8, 24, 59, 59, 22, 40, "glass")
    m.box(7, 25, 60, 60, 41, 42, "trim")
    m.box(7, 25, 60, 61, 20, 21, "wood")
    m.box(15, 16, 59, 59, 22, 40, "trim")
    m.box(30, 30, 12, 26, 26, 40, None)
    m.box(29, 29, 12, 26, 26, 40, "glass")
    m.box(30, 30, 34, 52, 6, 44, "door")
    m.where(lambda x, y, z: (x == 30) & (y >= 36) & (y <= 50) & (z >= 8) & (z <= 42) & ((y == 36) | (y == 50) | (z == 8) | (z == 25) | (z == 42)), "wooddark", only="door")
    m.box(30, 30, 49, 49, 24, 25, "knob")
    # The west wall (the near side when the booth faces east): a window and
    # a fare board.
    m.box(2, 2, 34, 50, 26, 40, None)
    m.box(3, 3, 34, 50, 26, 40, "glass")
    m.box(2, 2, 33, 51, 41, 42, "trim")
    m.box(2, 2, 33, 51, 24, 25, "wood")
    m.box(2, 2, 12, 24, 20, 40, "paper")
    m.where(lambda x, y, z: (x == 2) & (y >= 14) & (y <= 22) & (z >= 22) & (z <= 36) & (z % 3 == 0), "paperline", only="paper")
    m.box(2, 2, 12, 24, 38, 40, "trim")
    # Kiosk roof, a little proud of the walls.
    m.box(0, 32, 2, 62, 55, 58, "roofing")
    m.paint(0, 32, 62, 62, 55, 56, "trim")
    m.paint(32, 32, 2, 62, 55, 56, "trim")

    # The shelter: four posts, glass back and end walls in frames, bench,
    # timetable, and a thin roof over the back row only.
    for x0 in (34, 92):
        for y0 in (4, 27):
            m.box(x0, x0 + 2, y0, y0 + 2, 2, 50, "metal")
    m.box(36, 91, 4, 5, 6, 46, "pane")
    m.box(92, 93, 7, 26, 6, 46, "pane")
    for x in (36, 54, 72, 90):
        m.box(x, x + 1, 4, 5, 2, 50, "metal")
    m.box(36, 91, 4, 5, 46, 47, "metal")
    m.box(36, 91, 4, 5, 6, 7, "metal")
    m.box(92, 93, 7, 26, 46, 47, "metal")
    m.where(lambda x, y, z: ((x + z) % 19 < 2), "glasshi", only="pane")
    m.box(57, 69, 6, 6, 18, 40, "paper")
    m.where(lambda x, y, z: (y == 6) & (x >= 59) & (x <= 67) & (z >= 20) & (z <= 36) & (z % 3 == 0), "paperline", only="paper")
    m.box(57, 69, 6, 6, 38, 40, "trim")
    for x0 in (42, 84):
        m.box(x0, x0 + 1, 12, 16, 2, 13, "metal")
    for y0 in (10, 13, 16):
        m.box(40, 88, y0, y0 + 1, 14, 15, "wood")
    for z0 in (19, 23):
        m.box(40, 88, 8, 9, z0, z0 + 2, "wood")
    m.box(42, 43, 8, 9, 14, 26, "metal")
    m.box(85, 86, 8, 9, 14, 26, "metal")
    m.box(32, WL - 1, 2, 31, 51, 53, "roofing")
    m.paint(32, WL - 1, 30, 31, 51, 52, "trim")

    # The sign: a board on two posts at the roof's front edge.
    for x0 in (50, 78):
        m.box(x0, x0 + 1, 27, 28, 54, 62, "metal")
    m.box(44, 84, 26, 29, 62, 87, "sign")
    m.paint(44, 84, 29, 29, 62, 62, "trim")
    m.paint(44, 84, 29, 29, 87, 87, "trim")
    m.paint(44, 44, 26, 29, 62, 87, "trim")
    m.paint(84, 84, 26, 29, 62, 87, "trim")
    x = 48
    for ch in "BUS":
        for r, row in enumerate(GLYPHS[ch]):
            for cx, bit in enumerate(row):
                if bit == "1":
                    m.box(x + cx * 3, x + cx * 3 + 2, 29, 29, 82 - r * 3, 84 - r * 3, "ink")
        x += 12
    for i, k in enumerate(("SlowHound", "DoxsonSprint", "Megabust", "Trailwaze")):
        m.box(47 + i * 9, 54 + i * 9, 29, 29, 65, 67, k)
    beat_up_booth(m)
    return m


def beat_up_booth(m: Model) -> None:
    """The booth has seen things too: a boarded ticket window, a smashed pane,
    a boarded pane, a spray tag, a bloody hand on the door, rust, litter."""
    m.material("tag", (150, 40, 44), 0.05)
    m.material("blood", (84, 12, 10), 0.12)
    m.material("rust", (112, 72, 44), 0.12)
    m.material("litter", (168, 162, 146), 0.08)
    m.material("bag", (40, 52, 40), 0.05)
    x, y, z = np.indices(m.shape)
    # Two planks nailed across the ticket window, cracked glass behind.
    planks = (y == 60) & (x >= 7) & (x <= 25) & (z >= 22) & (z <= 40) \
        & ((np.abs((x - 7) - (z - 22)) <= 1) | (np.abs((x - 7) + (z - 22) - 18) <= 1))
    m.mat[planks] = m.id("wood")
    m.where(lambda x, y, z: (y == 59) & (hashn(x, y, z, 3) > 0.88), "glasshi", only="glass")
    # A spray tag under the side window, a bloody hand on the door.
    m.where(lambda x, y, z: (x == 30) & (y >= 6) & (y <= 28) & (np.abs(z - (14 + 4 * np.sin(y / 2.2))) < 1.1), "tag",
            only=["siding", "sidingline"])
    m.where(lambda x, y, z: (x == 30) & (y >= 40) & (y <= 44) & (z >= 28) & (z <= 33) & ((y % 2 == 0) | (z <= 30)),
            "blood", only=["door", "wooddark"])
    m.where(lambda x, y, z: (x == 30) & (y == 42) & (z >= 20) & (z < 28), "blood", only=["door", "wooddark"])
    # The shelter: the last pane smashed (jagged edges left), the first boarded.
    edge = np.minimum(np.minimum(x - 73, 90 - x), np.minimum(z - 7, 46 - z))
    smash = (y >= 4) & (y <= 5) & (x >= 74) & (x <= 89) & (z >= 8) & (z <= 45) & (hashn(x, 0, z, 9) * 6 < edge) \
        & np.isin(m.mat, [m.id("pane"), m.id("glasshi")])
    m.mat[smash] = 0
    for z0 in range(9, 44, 7):
        m.box(37, 53, 6, 6, z0, z0 + 4, "wood" if z0 % 2 else "wooddark")
    for x0 in (75, 79, 84, 87):
        m.box(x0, x0, 8 + x0 % 5, 8 + x0 % 5, 2, 2, "glasshi")
    # Rust weeping from bolts and roof edges, grime on the sign.
    m.where(lambda x, y, z: smooth(x, y, z, 2.5, seed=5) > 0.8, "rust", only=["metal", "trim"])
    m.material("stain", (70, 66, 62), 0.08)
    m.where(lambda x, y, z: smooth(x, y, z, 4, seed=8) > 0.78, "stain", only="roofing")
    m.where(lambda x, y, z: (y == 29) & (z >= 62) & (z <= 70) & (hashn(x, y, z, 7) > 0.8), "rust", only="sign")
    # Litter on the slab and a trash bag by the kiosk.
    for x0, y0 in ((40, 40), (52, 47), (61, 37), (70, 50), (86, 42)):
        m.box(x0, x0 + 2, y0, y0 + 1, 2, 2, "litter")
    m.box(33, 39, 52, 58, 2, 7, "bag")
    m.box(35, 37, 54, 56, 8, 9, "bag")


# ---------------------------------------------------------------- drawing

def turned(m: Model) -> Model:
    """The model a quarter turn round: (x, y) -> (y, nx - 1 - x). Its near
    side stays near: a +y front faces +x, a +x front faces -y."""
    t = Model(m.shape[1], m.shape[0], m.shape[2])
    t.names, t.colour, t.noise, t.grime = m.names, m.colour, m.noise, m.grime
    t.mat = np.ascontiguousarray(np.transpose(m.mat, (1, 0, 2))[:, ::-1, :])
    return t


def placed(m: Model, w: int, h: int, ox: int, oy: int) -> Model:
    """The model on a w x h tile footprint, offset by (ox, oy) cells."""
    p = Model(w * VOX, h * VOX, m.shape[2])
    p.names, p.colour, p.noise, p.grime = m.names, m.colour, m.noise, m.grime
    nx, ny, _ = m.shape
    p.mat[ox:ox + nx, oy:oy + ny, :] = m.mat
    return p


def render(m: Model, w: int, h: int):
    """Draw the model whole. Returns the image, a map of which square owns
    each pixel, and the drawing origin."""
    nx, ny, nz = m.shape
    ox, oy = h * VOX * 2, FLOOR_Y
    size = ((w + h) * VOX * 2, (w + h) * VOX + FLOOR_Y + 8)
    img = Image.new("RGBA", size, (0, 0, 0, 0))
    own = Image.new("I", size, 0)
    d, do = ImageDraw.Draw(img), ImageDraw.Draw(own)

    def corner(px, py, pz):
        return ox + (px - py) * 2, oy + (px + py) - pz * 2

    occ = m.mat > 0
    pad = np.pad(occ, 1)
    # Neighbour counts of every cell, for shading inside corners.
    nb = (pad[2:, 1:-1, 1:-1].astype(np.int8) + pad[:-2, 1:-1, 1:-1] + pad[1:-1, 2:, 1:-1] + pad[1:-1, :-2, 1:-1]
          + pad[1:-1, 1:-1, 2:] + pad[1:-1, 1:-1, :-2])

    nbp = np.pad(nb, 1)
    open_x = occ & ~pad[2:, 1:-1, 1:-1]
    open_y = occ & ~pad[1:-1, 2:, 1:-1]
    open_z = occ & ~pad[1:-1, 1:-1, 2:]
    xs, ys, zs = np.nonzero(open_x | open_y | open_z)
    order = np.lexsort((xs, zs, xs + ys))
    xs, ys, zs = xs[order], ys[order], zs[order]
    mats = m.mat[xs, ys, zs]
    noise = hashn(xs, ys, zs)
    blot = smooth(xs, ys, zs, 7, seed=3)
    for i in range(len(xs)):
        x, y, z, k = int(xs[i]), int(ys[i]), int(zs[i]), int(mats[i])
        name = m.names[k]
        base = m.colour[name]
        g = m.grime[name]
        lit = 1.0 + (noise[i] - 0.5) * 2 * m.noise[name]
        if g:
            # Dirt rises from the ground and gathers in patches.
            lit *= 1.0 - g * max(0.0, 1.0 - z / 28.0) - g * 0.35 * max(0.0, blot[i] - 0.6)
        tile = (x // VOX) + (y // VOX) * w + 1
        faces = []
        if open_x[x, y, z]:
            faces.append((RIGHT, nbp[x + 2, y + 1, z + 1], [corner(x + 1, y, z), corner(x + 1, y + 1, z), corner(x + 1, y + 1, z + 1), corner(x + 1, y, z + 1)]))
        if open_y[x, y, z]:
            faces.append((LEFT, nbp[x + 1, y + 2, z + 1], [corner(x, y + 1, z), corner(x + 1, y + 1, z), corner(x + 1, y + 1, z + 1), corner(x, y + 1, z + 1)]))
        if open_z[x, y, z]:
            faces.append((TOP, nbp[x + 1, y + 1, z + 2], [corner(x, y, z + 1), corner(x + 1, y, z + 1), corner(x + 1, y + 1, z + 1), corner(x, y + 1, z + 1)]))
        for face, around, poly in faces:
            # The empty cell in front of the face: the more it is boxed in,
            # the less light reaches the face.
            ao = 1.0 - 0.06 * max(0, int(around) - 1)
            k2 = face * lit * ao
            c = tuple(max(0, min(255, round(v * k2))) for v in base)
            d.polygon(poly, fill=c + (255,))
            do.polygon(poly, fill=tile)
    return img, own, (ox, oy)


def finish(img: Image.Image, own: Image.Image, w: int, h: int, origin):
    """Dark edges, a soft ground shadow, and the cut into square sprites."""
    a = np.array(img).astype(np.float32)
    alpha = a[:, :, 3] > 0
    # Edge pixels darken, the way the game's art is inked.
    edge = alpha & ~(np.roll(alpha, 1, 0) & np.roll(alpha, -1, 0) & np.roll(alpha, 1, 1) & np.roll(alpha, -1, 1))
    a[edge, :3] *= 0.72
    # The shadow: the footprint's ground (less a margin), nudged away from
    # the light and blurred.
    ox, oy = origin
    W, H, i = w * VOX, h * VOX, 5
    g = lambda px, py: (ox + (px - py) * 2 + 6, oy + (px + py) + 3)
    shadow = Image.new("L", img.size, 0)
    ImageDraw.Draw(shadow).polygon([g(i, i), g(W - i, i), g(W - i, H - i), g(i, H - i)], fill=72)
    shadow = shadow.filter(ImageFilter.GaussianBlur(5))
    s = np.array(shadow).astype(np.float32) * (~alpha)
    out = np.zeros_like(a)
    out[:, :, 3] = s
    out[alpha] = a[alpha]
    full = out.clip(0, 255).astype(np.uint8)
    # Which square each shadow pixel lies on (the ground under it).
    own_a = np.array(own)
    yy, xx = np.indices(alpha.shape)
    gx = ((xx - ox) / 2 + (yy - oy)) / 2
    gy = ((yy - oy) - (xx - ox) / 2) / 2
    tx, ty = np.floor(gx / VOX).astype(int), np.floor(gy / VOX).astype(int)
    ground = np.where((tx >= 0) & (tx < w) & (ty >= 0) & (ty < h), tx + ty * w + 1, 0)
    owner = np.where(alpha, own_a, ground)
    sprites = {}
    for ty_ in range(h):
        for tx_ in range(w):
            t = tx_ + ty_ * w + 1
            sx = ox + (tx_ - ty_) * VOX * 2 - 64
            sy = oy + (tx_ + ty_) * VOX - FLOOR_Y
            mine = np.where((owner == t)[:, :, None], full, 0).astype(np.uint8)
            crop = Image.fromarray(mine, "RGBA").crop((sx, sy, sx + CELL[0], sy + CELL[1]))
            sub = (owner == t)[max(0, sy):sy + CELL[1], max(0, sx):sx + CELL[0]]
            # PIL fills polygon edges, so the bottom point of a square's
            # diamond is one row past its sprite: a few pixels may drop.
            if sx < 0 or sy < 0 or (owner == t).sum() - sub.sum() > 40:
                raise SystemExit(f"square {tx_},{ty_} spills out of its sprite")
            sprites[(tx_, ty_)] = crop
    return sprites, Image.fromarray(full, "RGBA")


def objects() -> list[dict]:
    """Every object and facing: footprint, solid squares, the model on it."""
    out = []
    booth = booth_model()
    out.append({"kind": "booth", "facing": "S", "w": 3, "h": 2, "model": booth,
                "solid": {(0, 0), (0, 1), (1, 0), (2, 0)}})
    out.append({"kind": "booth", "facing": "E", "w": 2, "h": 3, "model": turned(booth),
                "solid": {(0, 0), (0, 1), (0, 2), (1, 2)}})
    for line in LIVERIES:
        bus = placed(bus_model(line), 5, 2, 4, 8)
        # Along x (front east, door side south), and along y (front north,
        # door side east).
        out.append({"kind": "bus", "line": line, "facing": "E", "w": 5, "h": 2, "model": bus,
                    "solid": {(x, y) for x in range(5) for y in range(2)}})
        out.append({"kind": "bus", "line": line, "facing": "N", "w": 2, "h": 5, "model": turned(bus),
                    "solid": {(x, y) for x in range(2) for y in range(5)}})
    return out


def build():
    sprites, layout = [], []
    for obj in objects():
        img, own, origin = render(obj["model"], obj["w"], obj["h"])
        tiles, whole = finish(img, own, obj["w"], obj["h"], origin)
        obj["whole"] = whole
        parts = []
        for ty in range(obj["h"]):
            for tx in range(obj["w"]):
                spr = tiles[(tx, ty)]
                if spr.getbbox() is None:
                    continue
                i = len(sprites)
                sprites.append((spr, obj, (tx, ty)))
                parts.append((tx, ty, f"{SHEET}_{i}"))
        layout.append((obj, parts))
    return sprites, layout


# ---------------------------------------------------------------- files

def write_pack(sheet: Image.Image, count: int, path: Path) -> None:
    cw, ch = CELL
    png = BytesIO()
    sheet.save(png, format="PNG", optimize=True)
    png = png.getvalue()
    out = BytesIO()
    out.write(b"PZPK")
    out.write(struct.pack("<ii", 1, 1))
    raw = SHEET.encode()
    out.write(struct.pack("<i", len(raw)))
    out.write(raw)
    out.write(struct.pack("<ii", count, 1))
    for i in range(count):
        nb = f"{SHEET}_{i}".encode()
        out.write(struct.pack("<i", len(nb)))
        out.write(nb)
        out.write(struct.pack("<8i", (i % COLS) * cw, (i // COLS) * ch, cw, ch, 0, 0, cw, ch))
    out.write(struct.pack("<i", len(png)))
    out.write(png)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(out.getvalue())


def write_tiles(sprites, path: Path) -> None:
    rows = (len(sprites) + COLS - 1) // COLS
    buf = BytesIO()
    buf.write(b"tdef")
    buf.write(struct.pack("<ii", 1, 1))
    buf.write(SHEET.encode() + b"\n")
    buf.write((SHEET + ".png").encode() + b"\n")
    buf.write(struct.pack("<iiii", COLS, rows, 1, COLS * rows))
    for i in range(COLS * rows):
        if i >= len(sprites):
            buf.write(struct.pack("<i", 0))
            continue
        _, obj, sq = sprites[i]
        # No IsMoveAble, CanScrap, Material or PickUpTool: nothing can pick
        # it up, take it apart or scrap it.
        props = [("CustomName", "Bus Stop" if obj["kind"] == "booth" else "Bus"),
                 ("GroupName", "Map to Map Bus")]
        if sq in obj["solid"]:
            props.append(("solidtrans", ""))
        buf.write(struct.pack("<i", len(props)))
        for k, v in props:
            buf.write(k.encode() + b"\n")
            buf.write(v.encode() + b"\n")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(buf.getvalue())


def write_lua(layout, path: Path) -> None:
    lines = [
        "-- Generated by tools/make_tiles.py. Which sprite goes on which square.",
        "-- Tiles[kind][facing] (booth) or Tiles.bus[line][facing]: { w, h, parts = { {dx, dy, sprite, solid}, ... } }",
        "MapToMapBus = MapToMapBus or {}",
        f'MapToMapBus.TILE_PREFIX = "{SHEET}_"',
        "MapToMapBus.Tiles = { booth = {}, bus = {} }",
    ]
    for obj, parts in layout:
        body = ", ".join(f'{{ {tx}, {ty}, "{name}", {str((tx, ty) in obj["solid"]).lower()} }}' for tx, ty, name in parts)
        entry = f'{{ w = {obj["w"]}, h = {obj["h"]}, parts = {{ {body} }} }}'
        if obj["kind"] == "booth":
            lines.append(f'MapToMapBus.Tiles.booth.{obj["facing"]} = {entry}')
        else:
            lines.append(f'MapToMapBus.Tiles.bus.{obj["line"]} = MapToMapBus.Tiles.bus.{obj["line"]} or {{}}')
            lines.append(f'MapToMapBus.Tiles.bus.{obj["line"]}.{obj["facing"]} = {entry}')
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


def preview(layout, sprites, path: Path) -> None:
    """Each object assembled the way the game draws it, on a grass patch."""
    rng = np.random.default_rng(7)
    grass = np.array([84, 100, 66], dtype=np.float32) * (0.9 + 0.2 * rng.random((1150, 1900, 1)))
    canvas = Image.fromarray(np.dstack([grass.clip(0, 255).astype(np.uint8), np.full((1150, 1900), 255, np.uint8)]), "RGBA")
    names = {f"{SHEET}_{i}": img for i, (img, _, _) in enumerate(sprites)}
    spots = {("booth", "S"): (200, 0), ("booth", "E"): (650, 0),
             ("bus", "E"): (180, 330), ("bus", "N"): (1250, 60)}
    lines_y = {"SlowHound": 0, "DoxsonSprint": 1, "Megabust": 2, "Trailwaze": 3}
    for obj, parts in layout:
        ox, oy = spots[(obj["kind"], obj["facing"])]
        if obj["kind"] == "bus":
            k = lines_y[obj["line"]]
            ox, oy = (ox + (k % 2) * 480, oy + (k // 2) * 300) if obj["facing"] == "E" else (ox + (k % 2) * 330, oy + (k // 2) * 520)
        for tx, ty, name in sorted(parts, key=lambda p: p[0] + p[1]):
            canvas.alpha_composite(names[name], (ox + (tx - ty) * 64, oy + (tx + ty) * 32))
    path.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(path)


def main() -> int:
    sprites, layout = build()
    rows = (len(sprites) + COLS - 1) // COLS
    sheet = Image.new("RGBA", (COLS * CELL[0], rows * CELL[1]), (0, 0, 0, 0))
    for i, (img, _, _) in enumerate(sprites):
        sheet.alpha_composite(img, ((i % COLS) * CELL[0], (i // COLS) * CELL[1]))
    write_pack(sheet, len(sprites), MOD / "common" / "media" / "texturepacks" / f"{PACK_NAME}.pack")
    write_tiles(sprites, MOD / "common" / "media" / f"{PACK_NAME}.tiles")
    write_lua(layout, MOD / "42" / "media" / "lua" / "shared" / "MapToMapBus" / "MapToMapBus_Tiles.lua")
    preview(layout, sprites, ROOT / "docs" / "tiles-preview.png")
    print(f"{len(sprites)} sprites, sheet {sheet.width}x{sheet.height}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
