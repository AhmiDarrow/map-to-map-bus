"""Build MapToMapBus/42/media/java/MapToMapBus.jar from java/src.

Compiles for Java 17 (as ZombieBuddy is) against ZombieBuddy.jar only; the
game's own classes are reached by reflection (see java/src/maptomapbus/Game.java).

  python tools/build_java.py [--zombiebuddy PATH]

Needs a JDK 17+ javac on PATH. ZombieBuddy.jar defaults to the Steam game folder
(set PZ_DIR to override).
"""
from __future__ import annotations

import argparse
import re
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "java" / "src"
OUT = ROOT / "MapToMapBus" / "42" / "media" / "java" / "MapToMapBus.jar"
PZ_DIR = Path(os.environ.get("PZ_DIR") or r"C:\Program Files (x86)\Steam\steamapps\common\ProjectZomboid")


def check_hook_access(classes_dir: Path) -> list[str]:
    """ZombieBuddy copies @Patch advice into the game's own classes, which live in
    another package. Everything that advice touches in our package must then be
    public: the class, and the method or field. Returns what isn't."""
    javap = shutil.which("javap")
    if not javap:
        raise FileNotFoundError("javap not found on PATH (install a JDK)")

    def dis(cls: str, flags: list[str]) -> str:
        try:
            result = subprocess.run(
                [javap, *flags, "-cp", str(classes_dir), cls],
                capture_output=True, text=True, check=True,
            )
        except subprocess.CalledProcessError as exc:
            detail = (exc.stderr or exc.stdout or "").strip()
            message = f"javap failed for {cls} (exit {exc.returncode})"
            if detail:
                message += f": {detail}"
            raise RuntimeError(message) from exc
        if not result.stdout.strip():
            raise RuntimeError(f"javap produced no output for {cls}")
        return result.stdout

    hooks = []
    for f in classes_dir.rglob("*.class"):
        if b"me/zed_0xff/zombie_buddy/Patch" in f.read_bytes():
            hooks.append(f.relative_to(classes_dir).with_suffix("").as_posix().replace("/", "."))
    refs: dict[str, set[tuple[str, str]]] = {}
    problems = []
    for hook in hooks:
        code = dis(hook, ["-c", "-p"])
        members = re.finditer(
            r'// (?:Method|Field|InterfaceMethod) (?:(maptomapbus/[\w$/]+)\.)?"?([\w$<>]+)"?:(\S+)', code
        )
        for match in members:
            owner, name, descriptor = match.groups()
            # javap omits the owner for a member of the class being disassembled.
            cls = owner.replace("/", ".") if owner else hook
            refs.setdefault(cls, set()).add((name, descriptor))
        # checkcast, instanceof, new and class literals name the class alone.
        for match in re.finditer(r"// class (maptomapbus/[\w$/]+)", code):
            refs.setdefault(match.group(1).replace("/", "."), set())
        if "invokedynamic" in code:
            problems.append(f"{hook}: advice uses invokedynamic, which the hook access check does not support")

    for cls, members in sorted(refs.items()):
        listing = dis(cls, ["-p", "-s"])
        header = next((line for line in listing.splitlines()
                       if re.search(r"\b(class|enum|interface)\s+" + re.escape(cls) + r"\b", line)), "")
        if not header.lstrip().startswith("public "):
            problems.append(f"{cls} is not public")

        # javap prints the JVM descriptor immediately below each declaration.
        visibility = {}
        for decl, descriptor in re.findall(r"^ {2}(\S[^\n]*)\n\s+descriptor: (\S+)$", listing, re.MULTILINE):
            match = re.search(r"([\w.$]+)(?:\(.*|;)$", decl)
            if match:
                name = match.group(1)
                if name == cls:
                    name = "<init>"
                visibility[name, descriptor] = decl.startswith("public ")

        for name, descriptor in sorted(members):
            member = f"{cls}.{name}:{descriptor}"
            if (name, descriptor) not in visibility:
                problems.append(f"could not resolve {member} in javap output")
            elif not visibility[name, descriptor]:
                problems.append(f"{member} is not public")
    return sorted(set(problems))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--zombiebuddy", type=Path, default=PZ_DIR / "ZombieBuddy.jar")
    args = ap.parse_args(argv)
    if not args.zombiebuddy.is_file():
        print(f"missing {args.zombiebuddy}")
        return 2
    javac = shutil.which("javac")
    if not javac:
        print("javac not found on PATH")
        return 2
    sources = sorted(str(p) for p in SRC.rglob("*.java"))
    with tempfile.TemporaryDirectory() as tmp:
        r = subprocess.run([javac, "--release", "17", "-Xlint:-options", "-encoding", "UTF-8",
                            "-cp", str(args.zombiebuddy), "-d", tmp, *sources])
        if r.returncode:
            return r.returncode
        try:
            problems = check_hook_access(Path(tmp))
        except (OSError, RuntimeError) as exc:
            print(f"Could not check Java hook access: {exc}", file=sys.stderr)
            return 1
        if problems:
            print("Hook code would fail inside the game's classes (IllegalAccessError):")
            for p in problems:
                print("  " + p)
            return 1
        OUT.parent.mkdir(parents=True, exist_ok=True)
        classes = sorted(Path(tmp).rglob("*.class"))
        # Stage outside the mod tree so an installer cannot copy a partial JAR.
        staging = ROOT / "build"
        staging.mkdir(exist_ok=True)
        fd, temp_name = tempfile.mkstemp(prefix="java-jar-", suffix=".jar", dir=staging)
        part = Path(temp_name)
        try:
            # Fixed timestamps so a rebuild of the same sources gives the same jar.
            with os.fdopen(fd, "w+b") as archive, zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as jar:
                info = zipfile.ZipInfo("META-INF/MANIFEST.MF", date_time=(1980, 1, 1, 0, 0, 0))
                jar.writestr(info, "Manifest-Version: 1.0\r\nCreated-By: map-to-map-bus build_java.py\r\n\r\n")
                for c in classes:
                    info = zipfile.ZipInfo(c.relative_to(tmp).as_posix(), date_time=(1980, 1, 1, 0, 0, 0))
                    info.compress_type = zipfile.ZIP_DEFLATED
                    jar.writestr(info, c.read_bytes())
            # Preserve readability when a different account runs the game.
            os.chmod(part, 0o644)
            os.replace(part, OUT)   # a failed build never leaves half a jar behind
        finally:
            part.unlink(missing_ok=True)
    print(f"built {OUT.relative_to(ROOT)} ({len(classes)} classes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
