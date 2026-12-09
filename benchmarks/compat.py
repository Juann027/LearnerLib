"""Check public Java signatures and region-file round trips between two release JARs (JDK 21)."""
import argparse
import collections
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


def signatures(jar):
    with zipfile.ZipFile(jar) as archive:
        classes = sorted(name.removesuffix(".class").replace("/", ".") for name in archive.namelist()
                         if name.startswith("dev/chunkobservatory/api/") and name.endswith(".class"))
    output = subprocess.check_output(["javap", "-public", "-s", "-cp", jar, *classes], text=True)
    result = collections.defaultdict(set)
    owner = None
    for line in map(str.strip, output.splitlines()):
        if line.endswith("{"):
            owner = line if line.startswith("public ") else None
            if owner:
                result[owner]  # Include empty public marker interfaces and classes.
        elif owner and line not in ("", "}") and not line.startswith("Compiled from"):
            result[owner].add(line)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("older", type=Path)
    parser.add_argument("newer", type=Path)
    args = parser.parse_args()
    old, new = args.older.resolve(), args.newer.resolve()
    before, after = signatures(old), signatures(new)
    for owner, lines in before.items():
        if owner not in after or lines - after[owner]:
            raise RuntimeError(f"Public API changed: {owner}: {lines - after.get(owner, set())}")
    print(f"Public API verified: {len(before)} pre-existing public types")
    with tempfile.TemporaryDirectory() as directory:
        base = Path(directory)
        fixture = Path(__file__).parent / "src/compat/java/dev/chunkobservatory/RegionCompatibility.java"
        subprocess.run(["javac", "-cp", old, "-d", base, fixture], check=True)
        for jar, expected, add in [(old, 0, 2), (new, 2, 3), (old, 5, 0), (new, 5, 0)]:
            subprocess.run(["java", "-cp", os.pathsep.join((str(base), str(jar))),
                            "dev.chunkobservatory.RegionCompatibility", base / "world",
                            str(expected), str(add)], check=True)
    print("Region round trip verified: old writes 2, new reads 2 and adds 3, both read 5")


if __name__ == "__main__":
    main()
