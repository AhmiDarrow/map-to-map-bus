"""Read a Project Zomboid text .x mesh (DirectX 'xof 0303txt'): vertices, faces, UVs.

Only what the bus's trophy needs: the first Mesh block's positions, its
triangles/quads (split into triangles) and its MeshTextureCoords, in the
mesh's own (bind pose) coordinates.
"""
from __future__ import annotations

import re
from pathlib import Path

NUM = re.compile(r"-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?")


def _block(text: str, start: int) -> tuple[int, int]:
    """The span of the {...} block whose '{' is at or after start."""
    i = text.index("{", start)
    depth, j = 0, i
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return i + 1, j
        j += 1


def read(path: Path):
    text = Path(path).read_text(encoding="latin-1")
    m = re.search(r"^\s*Mesh\b[^{]*\{", text, re.M)
    if not m:
        raise ValueError(f"no Mesh in {path}")
    a, b = _block(text, m.start())
    body = text[a:b]
    nums = iter(NUM.findall(body[: body.find("Mesh", 1) if "MeshNormals" not in body[:200] else len(body)]))
    tokens = NUM.findall(body)
    pos = 0
    nv = int(tokens[pos]); pos += 1
    verts = []
    for _ in range(nv):
        verts.append((float(tokens[pos]), float(tokens[pos + 1]), float(tokens[pos + 2])))
        pos += 3
    nf = int(tokens[pos]); pos += 1
    faces = []
    for _ in range(nf):
        k = int(tokens[pos]); pos += 1
        idx = [int(t) for t in tokens[pos:pos + k]]
        pos += k
        for t in range(1, k - 1):
            faces.append((idx[0], idx[t], idx[t + 1]))
    uvs = None
    mt = re.search(r"MeshTextureCoords\b[^{]*\{", body)
    if mt:
        ua, ub = _block(body, mt.start())
        ut = NUM.findall(body[ua:ub])
        n = int(ut[0])
        uvs = [(float(ut[1 + 2 * i]), float(ut[2 + 2 * i])) for i in range(n)]
    return verts, faces, uvs


if __name__ == "__main__":
    import sys
    v, f, uv = read(Path(sys.argv[1]))
    xs, ys, zs = zip(*v)
    print(len(v), "verts", len(f), "tris", "uvs", len(uv or []))
    print("x", min(xs), max(xs), "y", min(ys), max(ys), "z", min(zs), max(zs))
