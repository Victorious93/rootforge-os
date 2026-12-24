"""Validated CLI wrapper for module scaffolding, linting, and packaging."""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from typing import List

from rootforge.core.runner import exec_script
from rootforge.core import module_archive, module_catalog, module_fetch

VALID_TARGETS = ("magisk", "kernelsu", "apatch", "zygisk", "xposed")
MODULE_ID_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9_.-]*$")


def valid_module_id(value: str) -> str:
    if not MODULE_ID_RE.fullmatch(value):
        raise argparse.ArgumentTypeError(
            f"'{value}' is not a valid module id; lint_module.sh enforces "
            "^[a-zA-Z][a-zA-Z0-9_.-]*$ (starts with a letter; letters, digits, dot, underscore, hyphen only)."
        )
    return value


def valid_display_name(value: str) -> str:
    # The name is written into module.prop, a line-oriented key=value file; a
    # newline would let the caller add keys such as a second `id=`.
    if not value.strip() or any(ord(ch) < 32 or ord(ch) == 127 for ch in value):
        raise argparse.ArgumentTypeError(
            "display name must be non-empty and contain no control characters (including newlines)."
        )
    return value


def add_parser(subparsers) -> None:
    parser = subparsers.add_parser("module", help="Scaffold, lint, build, and inspect Android module catalogs.", allow_abbrev=False)
    actions = parser.add_subparsers(dest="module_command", required=True)
    scaffold = actions.add_parser("scaffold", help="Create a module skeleton.", allow_abbrev=False)
    scaffold.add_argument("module_id", type=valid_module_id)
    scaffold.add_argument("display_name", type=valid_display_name)
    scaffold.add_argument("--target", choices=VALID_TARGETS, default="magisk")
    lint = actions.add_parser("lint", help="Lint a module directory or ZIP.", allow_abbrev=False)
    lint.add_argument("path")
    lint.add_argument("--json", action="store_true")
    build = actions.add_parser("build", help="Package a module and optionally install it.", allow_abbrev=False)
    build.add_argument("module_id", type=valid_module_id)
    build.add_argument("--install", action="store_true")
    build.add_argument("--framework", choices=("magisk", "kernelsu"), default="magisk")
    build.add_argument("--serial", default=None)
    catalog = actions.add_parser("catalog", help="Read a local repository snapshot (JSON output).", allow_abbrev=False)
    catalog.add_argument("path")
    catalog.add_argument("--search", help="Filter by module name or id, case-insensitive.")
    plan = actions.add_parser("plan", help="Resolve metadata-only dependencies (never installs).", allow_abbrev=False)
    plan.add_argument("path")
    plan.add_argument("module_id", type=valid_module_id)
    plan.add_argument("--manager", choices=module_catalog.MANAGERS, required=True)
    plan.add_argument("--api", type=int, help="Target Android API level.")
    plan.add_argument("--abi", help="One target ABI (for example arm64-v8a).")
    plan.add_argument("--device", help="Exact target model id.")
    plan.add_argument("--manager-version", type=int, help="Target root manager version code.")
    inspect = actions.add_parser("inspect", help="Check a local module ZIP without extracting or running it (JSON output).", allow_abbrev=False)
    inspect.add_argument("path")
    inspect.add_argument("--sha256", help="Expected SHA-256 of the archive; a mismatch blocks.")
    inspect.add_argument("--catalog", help="Local repository snapshot to compare module.prop against.")
    fetch = actions.add_parser("fetch", help="Download a catalog module ZIP into the offline cache (SHA-256 required; never installs).", allow_abbrev=False)
    fetch.add_argument("path", help="Local repository snapshot (modules.json).")
    fetch.add_argument("module_id", type=valid_module_id)
    fetch.add_argument("--sha256", required=True, help="Expected SHA-256 of the ZIP; repositories publish none, so it is required.")
    fetch.add_argument("--cache", help="Cache directory (default: $ROOTFORGE_HOME/module-cache).")
    refresh = actions.add_parser("refresh", help="Download a repository listing (modules.json) over https; kept only if valid.", allow_abbrev=False)
    refresh.add_argument("url", help="https:// address of the repository's modules.json.")
    refresh.add_argument("--dir", help="Directory for kept listings (default: $ROOTFORGE_HOME/module-repos).")


def dispatch(args: argparse.Namespace) -> int:
    if args.module_command == "scaffold":
        return exec_script("new_module_scaffold.sh", [args.module_id, args.display_name, args.target])
    if args.module_command == "lint":
        argv = (["--json"] if args.json else []) + [args.path]
        return exec_script("lint_module.sh", argv)
    if args.module_command == "build":
        argv: List[str] = [args.module_id]
        if args.install:
            argv.append("--install")
        argv += ["--framework", args.framework]
        if args.serial:
            argv += ["--serial", args.serial]
        return exec_script("build_magisk_module.sh", argv)
    if args.module_command in ("catalog", "plan"):
        try:
            snapshot = module_catalog.read_snapshot(args.path)
            if args.module_command == "plan":
                payload = module_catalog.plan(
                    snapshot, args.module_id, manager=args.manager, api=args.api,
                    abi=args.abi, device=args.device, manager_version=args.manager_version,
                )
            else:
                query = (args.search or "").casefold()
                payload = {**snapshot, "modules": [
                    entry for entry in snapshot["modules"].values()
                    if query in entry["id"].casefold() or query in entry["name"].casefold()
                ]}
            print(json.dumps(payload, indent=2))
            return 3 if payload.get("blockers") else 0
        except (module_catalog.CatalogError, OSError) as exc:
            print(f"rootforge: error: {exc}", file=sys.stderr)
            return 1
    if args.module_command == "inspect":
        try:
            snapshot = module_catalog.read_snapshot(args.catalog) if args.catalog else None
            payload = module_archive.inspect(args.path, expected_sha256=args.sha256, catalog=snapshot)
        except (module_archive.ArchiveError, module_catalog.CatalogError, OSError) as exc:
            print(f"rootforge: error: {exc}", file=sys.stderr)
            return 1
        print(json.dumps(payload, indent=2))
        return 3 if payload["blockers"] else 0
    if args.module_command == "fetch":
        try:
            snapshot = module_catalog.read_snapshot(args.path)
            payload = module_fetch.fetch(snapshot, args.module_id, args.sha256,
                                         cache=Path(args.cache) if args.cache else None)
        except (module_fetch.FetchError, module_catalog.CatalogError, OSError) as exc:
            print(f"rootforge: error: {exc}", file=sys.stderr)
            return 1
        print(json.dumps(payload, indent=2))
        return 3 if payload["blockers"] else 0
    if args.module_command == "refresh":
        try:
            payload = module_fetch.refresh(args.url, directory=Path(args.dir) if args.dir else None)
        except (module_fetch.FetchError, OSError) as exc:
            print(f"rootforge: error: {exc}", file=sys.stderr)
            return 1
        print(json.dumps(payload, indent=2))
        return 0
    raise AssertionError(f"unknown module command: {args.module_command!r}")
