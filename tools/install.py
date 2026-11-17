"""Copy the MapToMapBus mod folder into a Project Zomboid mods folder.

  python tools/install.py                 install to ~/Zomboid/mods/MapToMapBus
  python tools/install.py --dest PATH     install to PATH (a mod folder, e.g. inside a Workshop item)
  python tools/install.py --check         list files that differ; exit 1 if any
  python tools/install.py --force         copy even while the game runs
  python tools/install.py --prune         also delete files the mod no longer has (a renamed
                                          Lua file left behind would still load)

Copies only what differs; deletes nothing unless --prune. Exit codes: 0 done / in sync,
1 drift or extra files (--check), 3 game running.
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "MapToMapBus"
DEFAULT_DEST = Path.home() / "Zomboid" / "mods" / "MapToMapBus"


def pz_running() -> bool:
    if os.name != "nt":
        return False
    out = subprocess.run(["tasklist", "/FI", "IMAGENAME eq ProjectZomboid64.exe", "/FO", "CSV", "/NH"],
                         capture_output=True, text=True, check=False).stdout or ""
    for line in out.splitlines():
        cols = [c.strip('"') for c in line.split('","')]
        # A stub process left by Steam holds well under 1 MB; the game holds gigabytes.
        if cols and cols[0].lower().startswith("projectzomboid64") and len(cols) >= 5:
            kb = "".join(ch for ch in cols[4] if ch.isdigit())
            if not kb or int(kb) > 1024:
                return True
    return False


def files() -> list[Path]:
    return [p for p in sorted(SRC.rglob("*")) if p.is_file() and p.name != ".gitkeep"]


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dest", type=Path, default=DEFAULT_DEST)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--prune", action="store_true")
    args = ap.parse_args(argv)
    dest: Path = args.dest
    if not args.check and not args.force and pz_running():
        print("REFUSED: Project Zomboid is running. Quit it or pass --force.")
        return 3
    drift = 0
    for src in files():
        rel = src.relative_to(SRC)
        dst = dest / rel
        data = src.read_bytes()
        if dst.is_file() and dst.read_bytes() == data:
            continue
        drift += 1
        if args.check:
            print(f"DRIFT {rel.as_posix()}")
            continue
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(data)
        print(f"copied {rel.as_posix()}")
    wanted = {f.relative_to(SRC) for f in files()}
    extras = sorted(p.relative_to(dest) for p in dest.rglob("*") if p.is_file() and p.relative_to(dest) not in wanted) \
        if dest.is_dir() else []
    for rel in extras:
        if args.prune and not args.check:
            (dest / rel).unlink()
            print(f"removed {rel.as_posix()} (no longer in the mod)")
        else:
            print(f"EXTRA {rel.as_posix()} (not in the mod; --prune removes it)")
    if args.check:
        return 1 if drift or extras else 0
    (dest / "common").mkdir(parents=True, exist_ok=True)  # B42 wants the folder even when empty
    print(f"done, {drift} file(s) copied to {dest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
