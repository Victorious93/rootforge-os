"""Read-only inspection of a local module ZIP. Nothing is extracted or executed.

Part of #123 (archive inspection). The archive is treated as untrusted: names,
sizes, compression and module.prop are checked against fixed limits, every
entry is decompressed in memory once (bounded) so its CRC is verified, and
the scripts a root manager would run are listed, never run.
"""
from __future__ import annotations

import hashlib
import os
import re
import stat
import zipfile
import zlib
from typing import Any, Optional

MAX_ARCHIVE_BYTES = 512 * 1024 * 1024
MAX_ENTRIES = 10_000
MAX_NAME = 1024
MAX_TOTAL_UNCOMPRESSED = 1024 * 1024 * 1024
MAX_PROP_BYTES = 64 * 1024
MAX_SCRIPT_SCAN = 1024 * 1024
_CHUNK = 1024 * 1024
_ID = re.compile(r"[A-Za-z][A-Za-z0-9_.-]{0,127}")
_HEX64 = re.compile(r"[0-9a-f]{64}")

# Files a root manager runs (as root) during install, at boot or on demand.
# Magisk, KernelSU and APatch all use these names; not every manager runs
# every one (for example post-mount.sh / boot-completed.sh are KernelSU/APatch).
ROOT_SCRIPTS = (
    "META-INF/com/google/android/update-binary",
    "customize.sh",
    "post-fs-data.sh",
    "post-mount.sh",
    "service.sh",
    "boot-completed.sh",
    "action.sh",
    "uninstall.sh",
)
# Content that changes the system without being a script.
FEATURES = {
    "system.prop": "sets system properties",
    "sepolicy.rule": "adds SELinux policy rules",
}
FEATURE_DIRS = {
    "system/": "overlays /system",
    "vendor/": "overlays /vendor",
    "product/": "overlays /product",
    "system_ext/": "overlays /system_ext",
    "zygisk/": "ships Zygisk native libraries (loaded into app processes)",
    "webroot/": "ships a WebUI (HTML/JS shown by the root manager)",
}
PROP_REQUIRED = ("id", "versionCode")
PROP_EXPECTED = ("name", "version", "author", "description")


class ArchiveError(ValueError):
    """The file could not be read as a bounded, intact ZIP archive."""


def _bad_name(name: str) -> Optional[str]:
    if not name or len(name) > MAX_NAME:
        return "empty or overlong name"
    if any(ord(c) < 32 or ord(c) == 127 for c in name):
        return "control character in name"
    if "\\" in name:
        return "backslash in name"
    if name.startswith("/") or re.match(r"[A-Za-z]:", name):
        return "absolute path"
    parts = name.rstrip("/").split("/")
    if any(part in ("", ".", "..") for part in parts):
        return "empty, '.' or '..' path component"
    return None


def _entry_type(info: zipfile.ZipInfo) -> str:
    """'file', 'dir' or the special type recorded in Unix mode bits."""
    mode = info.external_attr >> 16
    if info.create_system == 3 and mode:
        kind = stat.S_IFMT(mode)
        if kind == stat.S_IFLNK:
            return "symlink"
        if kind and kind not in (stat.S_IFREG, stat.S_IFDIR):
            return "special file"
    return "dir" if info.is_dir() else "file"


def _parse_prop(data: bytes, blockers: list, warnings: list) -> dict[str, str]:
    if len(data) > MAX_PROP_BYTES:
        blockers.append("module.prop exceeds 64 KiB")
        return {}
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        blockers.append("module.prop is not UTF-8")
        return {}
    if text.startswith("\ufeff"):
        warnings.append("module.prop starts with a byte-order mark")
        text = text[1:]
    if "\r" in text:
        warnings.append("module.prop has CR (Windows) line endings")
    props: dict[str, str] = {}
    for number, line in enumerate(text.replace("\r\n", "\n").split("\n"), start=1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        key, sep, value = line.partition("=")
        if not sep or not key or key != key.strip():
            warnings.append(f"module.prop line {number} is not key=value")
            continue
        if any(ord(c) < 32 and c != "\t" for c in value) or "\x7f" in value:
            blockers.append(f"module.prop {key} has a control character")
            continue
        if key in props:
            blockers.append(f"module.prop sets {key} more than once")
            continue
        props[key] = value
    for key in PROP_REQUIRED:
        if key not in props:
            blockers.append(f"module.prop has no {key}")
    for key in PROP_EXPECTED:
        if not props.get(key, "").strip():
            warnings.append(f"module.prop has no {key}")
    if "id" in props and not _ID.fullmatch(props["id"]):
        blockers.append("module.prop id is not a valid module id")
    if "versionCode" in props:
        code = props["versionCode"]
        if not re.fullmatch(r"[0-9]{1,10}", code) or int(code) > 2**31 - 1:
            blockers.append("module.prop versionCode is not a whole number")
    update = props.get("updateJson")
    if update is not None and not update.startswith("https://"):
        warnings.append("module.prop updateJson is not an https:// address")
    return props


def inspect(path: str, *, expected_sha256: Optional[str] = None,
            catalog: Optional[dict[str, Any]] = None) -> dict[str, Any]:
    """Inspect one local module ZIP and return a JSON-ready report.

    Raises ArchiveError when the file is not a bounded, intact ZIP. Problems
    with what the archive contains are reported as blockers instead.
    """
    if expected_sha256 is not None:
        expected_sha256 = expected_sha256.strip().lower()
        if not _HEX64.fullmatch(expected_sha256):
            raise ArchiveError("--sha256 must be 64 hex digits")
    # Open the exact local file once and decline special files (including
    # FIFOs) rather than block on a stream; the same handle is hashed and read.
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0))
    try:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode):
            raise ArchiveError("archive must be a regular file")
    except BaseException:
        os.close(fd)
        raise
    with os.fdopen(fd, "rb") as stream:
        if info.st_size > MAX_ARCHIVE_BYTES:
            raise ArchiveError("archive exceeds size limit")
        digest = hashlib.sha256()
        for chunk in iter(lambda: stream.read(_CHUNK), b""):
            digest.update(chunk)
        stream.seek(0)
        try:
            with zipfile.ZipFile(stream) as archive:
                return _inspect_open(archive, digest.hexdigest(), info.st_size,
                                     expected_sha256, catalog)
        except (zipfile.BadZipFile, zipfile.LargeZipFile, NotImplementedError,
                EOFError, RuntimeError, zlib.error) as exc:
            raise ArchiveError(f"not an intact ZIP archive: {exc}") from exc


def _inspect_open(archive, sha256, size, expected_sha256, catalog):
    blockers: list[str] = []
    warnings: list[str] = []
    entries = archive.infolist()
    if len(entries) > MAX_ENTRIES:
        raise ArchiveError("archive has too many entries")
    declared = sum(item.file_size for item in entries)
    if declared > MAX_TOTAL_UNCOMPRESSED:
        raise ArchiveError("archive exceeds uncompressed size limit")

    names: set[str] = set()
    folded: dict[str, str] = {}
    files: dict[str, zipfile.ZipInfo] = {}
    for item in entries:
        name = item.filename
        problem = _bad_name(name)
        if problem:
            blockers.append(f"{name!r}: {problem}")
            continue
        clean = name.rstrip("/")
        if clean in names:
            blockers.append(f"{clean!r}: more than one entry with this name")
            continue
        names.add(clean)
        other = folded.setdefault(clean.casefold(), clean)
        if other != clean:
            warnings.append(f"{clean!r} and {other!r} differ only by letter case")
        kind = _entry_type(item)
        if kind in ("symlink", "special file"):
            blockers.append(f"{clean!r}: {kind} entry")
            continue
        if item.flag_bits & 0x1:
            blockers.append(f"{clean!r}: encrypted entry")
            continue
        if item.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            blockers.append(f"{clean!r}: compression method {item.compress_type} (only stored or deflate)")
            continue
        mode = item.external_attr >> 16 if item.create_system == 3 else 0
        if mode & (stat.S_ISUID | stat.S_ISGID):
            warnings.append(f"{clean!r}: set-user-ID or set-group-ID bit")
        if kind == "file":
            files[clean] = item

    # Decompress each file once with a running budget: this verifies every
    # CRC and size. Only module.prop is kept (bounded); scripts are scanned
    # for CRLF in their first MAX_SCRIPT_SCAN bytes as they stream past.
    prop_data: Optional[bytes] = None
    crlf: list[str] = []
    total = 0
    for name, item in files.items():
        is_prop = name == "module.prop"
        is_script = name in ROOT_SCRIPTS or name.endswith(".sh")
        buffer = bytearray()
        scanned, previous, found = 0, b"", False
        with archive.open(item) as member:
            for chunk in iter(lambda: member.read(_CHUNK), b""):
                total += len(chunk)
                if total > MAX_TOTAL_UNCOMPRESSED:
                    raise ArchiveError("archive exceeds uncompressed size limit")
                if is_prop and len(buffer) <= MAX_PROP_BYTES:
                    buffer += chunk[:MAX_PROP_BYTES + 1 - len(buffer)]
                if is_script and not found and scanned < MAX_SCRIPT_SCAN:
                    window = previous + chunk[:MAX_SCRIPT_SCAN - scanned]
                    found = b"\r\n" in window
                    previous = window[-1:]
                    scanned += len(chunk)
        if is_prop:
            prop_data = bytes(buffer)
        if found:
            crlf.append(name)

    props: dict[str, str] = {}
    if prop_data is not None:
        props = _parse_prop(prop_data, blockers, warnings)
    else:
        nested = sorted(name for name in files if name.endswith("/module.prop"))
        if nested:
            blockers.append(f"module.prop is not at the archive root (found {nested[0]!r}); "
                            "rezip from inside the module folder")
        else:
            blockers.append("no module.prop in the archive")

    scripts = [name for name in ROOT_SCRIPTS if name in files]
    for name in sorted(crlf):
        warnings.append(f"{name!r} has CR (Windows) line endings")
    features = [desc for name, desc in FEATURES.items() if name in files]
    features += [desc for prefix, desc in FEATURE_DIRS.items()
                 if any(name.startswith(prefix) or name == prefix.rstrip("/") for name in names)]

    digest_matches = None
    if expected_sha256 is not None:
        digest_matches = expected_sha256 == sha256
        if not digest_matches:
            blockers.append("archive SHA-256 does not match the expected digest")

    catalog_check = None
    if catalog is not None:
        mid = props.get("id")
        entry = catalog["modules"].get(mid) if mid else None
        catalog_check = {"snapshot_sha256": catalog["snapshot_sha256"], "found": entry is not None}
        if entry is None:
            blockers.append("module id is not a valid entry in the catalog snapshot")
        else:
            code = props.get("versionCode", "")
            same_code = code.isdigit() and int(code) == entry["versionCode"]
            same_version = props.get("version") == entry["version"]
            catalog_check.update(version_matches=same_version, version_code_matches=same_code)
            if not same_code:
                blockers.append("module.prop versionCode does not match the catalog's current release")
            if not same_version:
                warnings.append("module.prop version text does not match the catalog's current release")

    return {
        "schema": 1,
        "archive_sha256": sha256,
        "archive_bytes": size,
        "digest_matches": digest_matches,
        "entries": len(entries),
        "uncompressed_bytes": total,
        "module": {key: props[key] for key in ("id", "name", "version", "versionCode",
                                                "author", "description", "updateJson")
                   if key in props},
        "runs_as_root": scripts,
        "features": features,
        "catalog": catalog_check,
        "blockers": list(dict.fromkeys(blockers)),
        "warnings": list(dict.fromkeys(warnings)),
        "inspected_only": True,
        "scripts_executed": False,
        "install_authorized": False,
    }
