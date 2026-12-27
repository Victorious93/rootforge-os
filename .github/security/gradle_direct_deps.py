#!/usr/bin/env python3
"""List a Gradle project's direct Maven dependencies for osv-scanner.

osv-scanner reads Gradle lockfiles but not version catalogs or build scripts, and most
Victorious apps have neither lockfile. This reads the coordinates that are written out
literally (version catalogs and "group:artifact:version" strings in build scripts) and
writes them in osv-scanner's own JSON format, so `osv-scanner -L osv-scanner:<file>` can
check them. Transitive dependencies are not covered.

Usage: gradle_direct_deps.py <repo-root> <output.json>
Prints the number of packages found. Writes nothing when there are none.
"""
import json
import os
import re
import sys
import tomllib

SKIP_DIRS = {".git", "node_modules", "build", ".gradle", "third_party", "external", "vendor"}
COORD = re.compile(r"""["']([A-Za-z0-9_.\-]+):([A-Za-z0-9_.\-]+):([0-9][A-Za-z0-9_.\-]*)["']""")
# plugins { id("com.android.application") version "8.7.3" } and the Groovy form.
PLUGIN_LINE = re.compile(
    r"""\bid\s*\(?\s*["']([A-Za-z0-9_.\-]+)["']\s*\)?\s*version\s*\(?\s*["']([0-9][A-Za-z0-9_.\-]*)["']""")
# plugins { kotlin("android") version "2.0.21" }
KOTLIN_PLUGIN_LINE = re.compile(
    r"""\bkotlin\s*\(\s*["'][A-Za-z0-9_.\-]+["']\s*\)\s*version\s*\(?\s*["']([0-9][A-Za-z0-9_.\-]*)["']""")
# Plugin ids whose version is the version of a known Maven artifact.
PLUGIN_ARTIFACTS = {
    "com.android.": "com.android.tools.build:gradle",
    "org.jetbrains.kotlin.": "org.jetbrains.kotlin:kotlin-gradle-plugin",
}


def walk(root):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for name in filenames:
            yield os.path.join(dirpath, name)


def plain_version(value, versions):
    """Return a concrete version string, or None for refs that can't be resolved or ranges."""
    if isinstance(value, dict):
        if "ref" in value:
            value = versions.get(value["ref"])
        else:
            value = value.get("strictly") or value.get("require") or value.get("prefer")
    if isinstance(value, dict):  # a [versions] entry written as a rich table
        value = value.get("strictly") or value.get("require") or value.get("prefer")
    if not isinstance(value, str) or not value or value[0] not in "0123456789":
        return None
    if any(ch in value for ch in "+[]()$,"):
        return None
    return value


def from_catalog(path, found):
    try:
        with open(path, "rb") as fh:
            data = tomllib.load(fh)
    except (OSError, tomllib.TOMLDecodeError) as exc:
        print(f"skipped {path}: {exc}", file=sys.stderr)
        return
    versions = data.get("versions", {})
    for entry in data.get("libraries", {}).values():
        if isinstance(entry, str):
            parts = entry.split(":")
            if len(parts) == 3:
                version = plain_version(parts[2], versions)
                if version:
                    found.add((f"{parts[0]}:{parts[1]}", version))
            continue
        if not isinstance(entry, dict):
            continue
        module = entry.get("module")
        if not module and entry.get("group") and entry.get("name"):
            module = f"{entry['group']}:{entry['name']}"
        if not module or module.count(":") != 1:
            continue
        version = plain_version(entry.get("version"), versions)
        if version:
            found.add((module, version))
    for entry in data.get("plugins", {}).values():
        if not isinstance(entry, dict):
            continue
        plugin_id = entry.get("id", "")
        version = plain_version(entry.get("version"), versions)
        for prefix, artifact in PLUGIN_ARTIFACTS.items():
            if version and plugin_id.startswith(prefix):
                found.add((artifact, version))


def from_build_script(path, found):
    try:
        with open(path, encoding="utf-8", errors="replace") as fh:
            text = fh.read()
    except OSError as exc:
        print(f"skipped {path}: {exc}", file=sys.stderr)
        return
    for group, artifact, version in COORD.findall(text):
        if "." in group and plain_version(version, {}):
            found.add((f"{group}:{artifact}", version))
    for plugin_id, version in PLUGIN_LINE.findall(text):
        for prefix, artifact in PLUGIN_ARTIFACTS.items():
            if plugin_id.startswith(prefix) and plain_version(version, {}):
                found.add((artifact, version))
    for version in KOTLIN_PLUGIN_LINE.findall(text):
        if plain_version(version, {}):
            found.add(("org.jetbrains.kotlin:kotlin-gradle-plugin", version))


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    root, out = sys.argv[1], sys.argv[2]
    found = set()
    for path in walk(root):
        name = os.path.basename(path)
        if name.endswith(".versions.toml"):
            from_catalog(path, found)
        elif name.endswith((".gradle", ".gradle.kts")):
            from_build_script(path, found)
    print(len(found))
    if not found:
        return
    packages = [
        {"package": {"name": name, "version": version, "ecosystem": "Maven"}}
        for name, version in sorted(found)
    ]
    report = {"results": [{"source": {"path": "gradle-direct-dependencies", "type": "lockfile"},
                           "packages": packages}]}
    with open(out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, indent=1)


if __name__ == "__main__":
    main()
