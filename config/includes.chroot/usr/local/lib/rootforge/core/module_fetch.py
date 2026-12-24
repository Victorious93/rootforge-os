"""Download module ZIPs (checksum required) and repository listings.

Part of #123 (verified downloads + offline cache). Module repositories do not
publish artifact checksums, so the caller must supply the expected SHA-256
(owner's decision, 2026-12-24). The download is streamed to a private temp
file inside the cache, hashed, then passed through module_archive.inspect;
only a matching, blocker-free archive is renamed into place. Nothing is
extracted, run or installed.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional
from urllib.parse import urlsplit

from rootforge.core import module_archive, module_catalog

TIMEOUT = 60
_CHUNK = 1024 * 1024
_HEX64 = re.compile(r"[0-9a-f]{64}")
_REPO_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")


class FetchError(ValueError):
    """The download could not be completed or verified."""


def cache_root() -> Path:
    # Not under $ROOTFORGE_HOME/modules/, which holds scaffolded module
    # sources by id: a module called "cache" would collide there.
    return Path(os.environ.get("ROOTFORGE_HOME", str(Path.home() / "rootforge"))) / "module-cache"


class _HttpsOnlyRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urlsplit(newurl).scheme != "https":
            raise FetchError("redirect to a non-https address refused")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _open(url: str):
    opener = urllib.request.build_opener(_HttpsOnlyRedirect())
    request = urllib.request.Request(url, headers={"User-Agent": "rootforge-module-fetch"})
    return opener.open(request, timeout=TIMEOUT)


def _download(url: str, directory: Path, limit: int) -> tuple[Path, str, int]:
    """Stream an https URL into a new 0600 temp file in `directory`.

    Returns (temp path, SHA-256, bytes). The caller owns the temp file and
    must rename or delete it. Any failure deletes it and raises FetchError.
    """
    if urlsplit(url).scheme != "https":
        raise FetchError("only https:// addresses are fetched")
    temp = directory / f".partial-{os.getpid()}-{os.urandom(4).hex()}"
    fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        digest = hashlib.sha256()
        total = 0
        with os.fdopen(fd, "wb") as out:
            try:
                with _open(url) as response:
                    if urlsplit(response.geturl()).scheme != "https":
                        raise FetchError("download did not end on an https address")
                    length = response.headers.get("Content-Length")
                    if length and length.isdigit() and int(length) > limit:
                        raise FetchError("download exceeds size limit")
                    for chunk in iter(lambda: response.read(_CHUNK), b""):
                        total += len(chunk)
                        if total > limit:
                            raise FetchError("download exceeds size limit")
                        digest.update(chunk)
                        out.write(chunk)
            except FetchError:
                raise
            except (urllib.error.URLError, OSError, ValueError) as exc:
                raise FetchError(f"download failed: {exc}") from exc
        return temp, digest.hexdigest(), total
    except BaseException:
        try:
            os.unlink(temp)
        except FileNotFoundError:
            pass
        raise


def fetch(snapshot: dict[str, Any], module_id: str, expected_sha256: str,
          *, cache: Optional[Path] = None) -> dict[str, Any]:
    """Download module_id's current release; return the inspect report plus paths.

    Raises FetchError for network, size, digest or archive failures. A report
    whose blockers list is non-empty means the file was not kept.
    """
    expected = (expected_sha256 or "").strip().lower()
    if not _HEX64.fullmatch(expected):
        raise FetchError("--sha256 must be 64 hex digits; repositories publish no checksum, so one is required")
    entry = snapshot["modules"].get(module_id)
    if entry is None:
        raise FetchError("module id is not a valid entry in the catalog snapshot")
    url = entry["zipUrl"]  # validated by module_catalog: https, no credentials
    base = (cache or cache_root()) / module_id
    base.mkdir(parents=True, exist_ok=True, mode=0o700)
    final = base / f"{entry['versionCode']}-{expected}.zip"
    if final.is_file() and not final.is_symlink():
        report = module_archive.inspect(str(final), expected_sha256=expected, catalog=snapshot)
        if not report["blockers"]:
            return {**report, "path": str(final), "url": url, "cached": True, "downloaded_bytes": 0}

    temp, actual, total = _download(url, base, module_archive.MAX_ARCHIVE_BYTES)
    kept = False
    try:
        if actual != expected:
            raise FetchError(f"SHA-256 mismatch: expected {expected}, got {actual}; file not kept")
        try:
            report = module_archive.inspect(str(temp), expected_sha256=expected, catalog=snapshot)
        except module_archive.ArchiveError as exc:
            raise FetchError(f"downloaded file is not an intact module ZIP: {exc}") from exc
        if report["blockers"]:
            return {**report, "path": None, "url": url, "cached": False, "downloaded_bytes": total}
        os.replace(temp, final)
        kept = True
        return {**report, "path": str(final), "url": url, "cached": False, "downloaded_bytes": total}
    finally:
        if not kept:
            try:
                os.unlink(temp)
            except FileNotFoundError:
                pass



def repos_root() -> Path:
    return Path(os.environ.get("ROOTFORGE_HOME", str(Path.home() / "rootforge"))) / "module-repos"


def _write_private(path: Path, data: bytes) -> None:
    """Atomically replace `path` with `data`, mode 0600."""
    temp = path.with_name(f".partial-{os.getpid()}-{os.urandom(4).hex()}")
    fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(data)
        os.replace(temp, path)
    except BaseException:
        try:
            os.unlink(temp)
        except FileNotFoundError:
            pass
        raise


def refresh(url: str, *, directory: Optional[Path] = None) -> dict[str, Any]:
    """Download a repository listing (modules.json) and keep it only if it parses.

    A listing changes over time, so it has no fixed checksum: the checks are
    an https address (redirects only to https), the catalog size limit, and a
    full module_catalog.parse_snapshot. A failed refresh never touches the
    copy already kept. One repository id is bound to one address; a listing
    from another address claiming the same id is refused.
    """
    try:
        module_catalog._url(url)
    except module_catalog.CatalogError as exc:
        raise FetchError("repository address must be a plain https:// URL with no credentials or fragment") from exc
    base = directory or repos_root()
    base.mkdir(parents=True, exist_ok=True, mode=0o700)
    temp, sha256, total = _download(url, base, module_catalog.MAX_BYTES)
    try:
        try:
            snapshot = module_catalog.parse_snapshot(temp.read_bytes())
        except module_catalog.CatalogError as exc:
            raise FetchError(f"not a valid repository listing: {exc}; the kept copy is unchanged") from exc
        repo_id = snapshot["repository_id"]
        if not _REPO_ID.fullmatch(repo_id):
            raise FetchError("repository id is not usable as a file name; the kept copy is unchanged")
        final = base / f"{repo_id}.json"
        source_path = base / f"{repo_id}.source.json"
        previous = None
        if source_path.is_file():
            try:
                source = json.loads(source_path.read_text(encoding="utf-8"))
            except (OSError, ValueError) as exc:
                raise FetchError(f"unreadable source record {source_path.name}; remove it to refresh") from exc
            if source.get("url") != url:
                raise FetchError(f"repository id {repo_id!r} is already kept from another address; "
                                 "the kept copy is unchanged")
            previous = source.get("snapshot_sha256")
        os.replace(temp, final)
    except BaseException:
        try:
            os.unlink(temp)
        except FileNotFoundError:
            pass
        raise
    record = {"url": url, "snapshot_sha256": sha256, "bytes": total,
              "fetched_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")}
    _write_private(source_path, json.dumps(record, indent=2).encode())
    return {
        "schema": 1,
        "repository_id": repo_id,
        "repository_name": snapshot["repository_name"],
        "path": str(final),
        "url": url,
        "snapshot_sha256": sha256,
        "previous_sha256": previous,
        "changed": previous != sha256,
        "modules": len(snapshot["modules"]),
        "rejected": len(snapshot["rejected"]),
        "metadata_only": True,
    }
