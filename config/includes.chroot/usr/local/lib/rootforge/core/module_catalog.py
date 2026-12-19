"""Read-only MRepo-style catalog snapshots. No downloads or device operations."""
from __future__ import annotations

import hashlib
import json
import os
import re
import stat
from typing import Any
from urllib.parse import urlsplit

MAX_BYTES = 4 * 1024 * 1024
MAX_MODULES = 4096
MAX_VERSIONS = 128
MAX_LIST = 128
MAX_TEXT = 4096
MANAGERS = ("magisk", "kernelsu", "apatch")
_ID = re.compile(r"[A-Za-z][A-Za-z0-9_.-]{0,127}")


class CatalogError(ValueError):
    """A snapshot or metadata entry could not be validated."""


def _object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise CatalogError("duplicate JSON property")
        result[key] = value
    return result


def _invalid_constant(_value):
    raise CatalogError("non-finite JSON number")


def _text(value, field, *, empty=False, limit=MAX_TEXT):
    if (not isinstance(value, str) or len(value) > limit
            or (not empty and not value.strip())
            or any(ord(c) < 32 or ord(c) == 127 or 0xD800 <= ord(c) <= 0xDFFF for c in value)):
        raise CatalogError(f"invalid {field}")
    return value


def _id(value):
    if not isinstance(value, str) or not _ID.fullmatch(value):
        raise CatalogError("invalid module id")
    return value


def _integer(value, field):
    if type(value) is not int or not 0 <= value <= 2**31 - 1:
        raise CatalogError(f"invalid {field}")
    return value


def _strings(value, field, validator):
    if not isinstance(value, list) or len(value) > MAX_LIST:
        raise CatalogError(f"invalid {field} list")
    items = [validator(item) for item in value]
    if len(set(items)) != len(items):
        raise CatalogError(f"duplicate {field}")
    return items


def _url(value):
    value = _text(value, "zipUrl")
    try:
        url = urlsplit(value)
        _ = url.port
        if (url.scheme != "https" or not url.hostname or url.username is not None
                or url.password is not None or url.fragment or any(c.isspace() for c in value)
                or "\\" in value):
            raise ValueError
    except ValueError as exc:
        raise CatalogError("invalid HTTPS zipUrl") from exc
    return value


def _constraints(raw):
    result = {}
    for key in ("require", "arch", "devices"):
        if key in raw:
            validator = _id if key == "require" else lambda item: _text(item, key, limit=128)
            result[key] = _strings(raw[key], key, validator)
    return result


def _entry(raw):
    if not isinstance(raw, dict):
        raise CatalogError("module entry is not an object")
    mid = _id(raw.get("id"))
    version = _text(raw.get("version"), "version", limit=128)
    code = _integer(raw.get("versionCode"), "versionCode")
    versions = raw.get("versions")
    if not isinstance(versions, list) or not 1 <= len(versions) <= MAX_VERSIONS:
        raise CatalogError("invalid versions list")
    # The catalog's current metadata applies to the top-level version, not
    # necessarily the numerically highest historical release in versions[].
    selected = [item for item in versions if isinstance(item, dict)
                and type(item.get("versionCode")) is int and item["versionCode"] == code
                and item.get("version") == version]
    if len(selected) != 1:
        raise CatalogError("current version has no unique matching artifact")
    release = selected[0]
    result = {
        "id": mid,
        "name": _text(raw.get("name"), "name", limit=256),
        "version": version,
        "versionCode": code,
        "zipUrl": _url(release.get("zipUrl")),
        **_constraints(raw),
    }
    # A repository's verified flag isn't a cryptographic verification.
    # Nothing in a snapshot is sufficient to authorize an install.
    for key in ("minApi", "maxApi"):
        if key in raw:
            result[key] = _integer(raw[key], key)
    if ("minApi" in result and "maxApi" in result and result["minApi"] > result["maxApi"]):
        raise CatalogError("inverted Android API range")
    if "manager" in raw:
        if not isinstance(raw["manager"], dict):
            raise CatalogError("invalid manager metadata")
        result["manager"] = {}
        for manager in MANAGERS:
            if manager not in raw["manager"]:
                continue
            spec = raw["manager"][manager]
            if not isinstance(spec, dict):
                raise CatalogError("invalid manager constraint")
            entry = _constraints(spec)
            for key in ("min", "max"):
                if key in spec:
                    entry[key] = _integer(spec[key], f"manager {key}")
            if "min" in entry and "max" in entry and entry["min"] > entry["max"]:
                raise CatalogError("inverted manager version range")
            result["manager"][manager] = entry
    return result


def read_snapshot(path):
    # Open the exact local file once; never treat input as a URL, and decline
    # special files (including FIFOs) rather than block on a stream.
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0))
    with os.fdopen(fd, "rb") as stream:
        if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
            raise CatalogError("catalog must be a regular file")
        data = stream.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise CatalogError("catalog exceeds size limit")
    return parse_snapshot(data)


def parse_snapshot(data: bytes) -> dict[str, Any]:
    if len(data) > MAX_BYTES:
        raise CatalogError("catalog exceeds size limit")
    try:
        raw = json.loads(data.decode("utf-8"), object_pairs_hook=_object,
                         parse_constant=_invalid_constant)
    except (ValueError, UnicodeError, RecursionError) as exc:
        raise CatalogError("invalid catalog JSON") from exc
    if not isinstance(raw, dict) or not isinstance(raw.get("metadata"), dict):
        raise CatalogError("missing repository metadata")
    if type(raw["metadata"].get("version")) is not int or raw["metadata"]["version"] != 1:
        raise CatalogError("unsupported repository metadata version")
    rows = raw.get("modules")
    if not isinstance(rows, list) or len(rows) > MAX_MODULES:
        raise CatalogError("invalid modules list")
    modules = {}
    errors = []
    seen = set()
    # Duplicate IDs are ambiguous even if one occurrence is malformed.
    for i, row in enumerate(rows):
        mid = row.get("id") if isinstance(row, dict) else None
        if isinstance(mid, str) and _ID.fullmatch(mid):
            if mid in seen:
                raise CatalogError("duplicate module id")
            seen.add(mid)
        try:
            item = _entry(row)
        except CatalogError as exc:
            errors.append({"index": i, "id": mid if isinstance(mid, str) and _ID.fullmatch(mid) else None,
                           "reason": str(exc)})
            continue
        modules[item["id"]] = item
    return {
        "schema": 1,
        "repository_id": _text(raw.get("id"), "repository id", limit=128),
        "repository_name": _text(raw.get("name"), "repository name", limit=256),
        "snapshot_sha256": hashlib.sha256(data).hexdigest(),
        "modules": modules,
        "rejected": errors,
        "metadata_only": True,
    }


def _effective(module, specific, key):
    # MMRL documents that a top-level require/arch/devices overrides the
    # corresponding manager-specific value, including an explicit empty list.
    return module[key] if key in module else specific.get(key, [])


def plan(snapshot, module_id, *, manager, api=None, abi=None, device=None, manager_version=None):
    """Resolve a dependency closure, with declared compatibility constraints.

    This is not a transaction, a security check or even a device inventory:
    the full closure is listed even if some modules are already installed.
    """
    if manager not in MANAGERS:
        raise CatalogError("unsupported root manager")
    _id(module_id)
    if api is not None:
        _integer(api, "Android API")
    if manager_version is not None:
        _integer(manager_version, "manager version")
    for value, field in ((abi, "ABI"), (device, "device")):
        if value is not None:
            _text(value, field, limit=128)
    modules = snapshot["modules"]
    ordered, active, done = [], set(), set()
    blockers = []

    # Iterative DFS avoids a RecursionError on a long dependency chain.
    stack = [(module_id, False)]
    while stack:
        mid, leaving = stack.pop()
        if leaving:
            active.remove(mid)
            done.add(mid)
            ordered.append(modules[mid])
            continue
        if mid in done:
            continue
        if mid in active:
            blockers.append(f"{mid}: dependency cycle")
            continue
        if mid not in modules:
            blockers.append(f"{mid}: missing or rejected catalog entry")
            continue
        module = modules[mid]
        specific = module.get("manager", {}).get(manager, {})
        for value, lower, upper, label in (
            (api, module.get("minApi"), module.get("maxApi"), "Android API"),
            (manager_version, specific.get("min"), specific.get("max"), "manager version"),
        ):
            if lower is not None or upper is not None:
                if value is None:
                    blockers.append(f"{mid}: {label} required by metadata")
                elif (lower is not None and value < lower) or (upper is not None and value > upper):
                    blockers.append(f"{mid}: {label} outside declared range")
        for key, value in (("arch", abi), ("devices", device)):
            allowed = _effective(module, specific, key)
            if allowed and value not in allowed:
                blockers.append(f"{mid}: {key} missing or not in declared list")
        active.add(mid)
        stack.append((mid, True))
        stack.extend((dep, False) for dep in reversed(_effective(module, specific, "require")))
    return {
        "schema": 1,
        "snapshot_sha256": snapshot["snapshot_sha256"],
        "repository_id": snapshot["repository_id"],
        "manager": manager,
        "requested": module_id,
        "metadata_only": True,
        "install_authorized": False,
        "dependency_order": [] if blockers else ordered,
        "blockers": list(dict.fromkeys(blockers)),
    }
