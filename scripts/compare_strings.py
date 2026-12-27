"""Compares Mamu's string resources with the upstream tag they were merged from.

Lists, per values folder, what a merge has to look at: keys only Mamu has, upstream keys Mamu lost,
and values that differ by more than the Mamu name or take other format arguments. Formatting,
comments and order are ignored. Also lists the texts of Mamu's own that the previous release had and
this tree has not, which upstream's files cannot tell; a deliberate removal is listed too, so it does
not fail the check. Exits 1 when an upstream key is missing or arguments differ.

    python scripts/compare_strings.py [--upstream v2.13.0] [--previous v2.12.0.1] [--locales]
"""
from __future__ import annotations

import argparse
import io
import json
import pathlib
import re
import subprocess
import sys
import tarfile
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
RES = "app/src/main/res"
# Belongs to upstream's separate patch list dialog, whose place Mamu's own one takes
UNUSED = {"app_patches_compatible_versions"}


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, check=True, capture_output=True, encoding="utf-8").stdout


def resources(revision: str) -> dict[str, str]:
    """The strings.xml files at [revision] by path, read in one go."""
    archive = subprocess.run(["git", "archive", "--format=tar", revision, RES], cwd=ROOT, check=True, capture_output=True)
    with tarfile.open(fileobj=io.BytesIO(archive.stdout)) as tar:
        return {
            member.name: tar.extractfile(member).read().decode("utf-8")
            for member in tar if re.search(r"/values(-[^/]+)?/strings\.xml$", member.name)
        }


def values(xml: str) -> dict[str, str]:
    """Each string by name; plurals and arrays one entry per item."""
    found = {}
    for element in ET.fromstring(xml.lstrip("\ufeff")):
        name = element.get("name")
        children = list(element) if element.tag in ("plurals", "string-array") else []
        if not children:
            found[name] = text(element)
        for index, item in enumerate(children):
            found[f"{name}[{item.get('quantity', index)}]"] = text(item)
    return found


def text(element: ET.Element) -> str:
    return " ".join("".join(element.itertext()).replace("Morphe", "Mamu").split())


def arguments(value: str) -> list[str]:
    return sorted(re.findall(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]", value.replace("%%", "")))


def compare(ours: dict[str, str], theirs: dict[str, str]) -> dict[str, list[str]]:
    shared = [key for key in theirs if key in ours]
    return {
        "missing": [key for key in theirs if key not in ours and key not in UNUSED],
        "arguments": [key for key in shared if arguments(ours[key]) != arguments(theirs[key])],
        "changed": [key for key in shared if ours[key] != theirs[key]],
        "only Mamu": [key for key in ours if key not in theirs],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--upstream", help="tag or commit; the one in maintenance.json by default")
    parser.add_argument("--previous", help="Mamu release to look for lost texts in; the last tag by default")
    parser.add_argument("--locales", action="store_true", help="also compare every translation")
    options = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")
    config = json.loads((ROOT / "maintenance.json").read_text(encoding="utf-8"))
    revision = options.upstream or config["upstreamCommit"]
    previous = options.previous or git("describe", "--tags", "--abbrev=0", "--match", "v*.*.*.*", "--exclude", "*-*").strip()
    previous_upstream = json.loads(git("show", f"{previous}:maintenance.json"))["upstreamCommit"]
    before, before_upstream, upstream = map(resources, (previous, previous_upstream, revision))
    failed = False
    for path in upstream:
        folder = path.split("/")[-2]
        if folder != "values" and not options.locales:
            continue
        local = ROOT / path
        if not local.exists():
            print(f"{folder}: file missing")
            failed = True
            continue
        ours = values(local.read_text(encoding="utf-8"))
        result = compare(ours, values(upstream[path]))
        known = values(before_upstream.get(path, "<resources/>"))
        result[f"dropped since {previous}"] = [
            key for key in values(before.get(path, "<resources/>")) if key not in ours and key not in known
        ]
        failed |= bool(result["missing"] or result["arguments"])
        for kind, keys in result.items():
            if keys:
                print(f"{folder}: {kind} ({len(keys)}): {', '.join(keys)}")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
