"""Download one catalog module ZIP into the offline cache, checksum required.

Part of #123 (verified downloads + offline cache). Module repositories do not
publish artifact checksums, so the caller must supply the expected SHA-256
(owner's decision, 2026-12-24). The download is streamed to a private temp
file inside the cache, hashed, then passed through module_archive.inspect;
only a matching, blocker-free archive is renamed into place. Nothing is
extracted, run or installed.
"""
from __future__ import annotations

import hashlib
import os
import re
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any, Optional
from urllib.parse import urlsplit

from rootforge.core import module_archive

TIMEOUT = 60
_CHUNK = 1024 * 1024
_HEX64 = re.compile(r"[0-9a-f]{64}")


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

    temp = base / f".partial-{os.getpid()}-{os.urandom(4).hex()}"
    fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    kept = False
    try:
        digest = hashlib.sha256()
        total = 0
        with os.fdopen(fd, "wb") as out:
            try:
                with _open(url) as response:
                    if urlsplit(response.geturl()).scheme != "https":
                        raise FetchError("download did not end on an https address")
                    length = response.headers.get("Content-Length")
                    if length and length.isdigit() and int(length) > module_archive.MAX_ARCHIVE_BYTES:
                        raise FetchError("download exceeds size limit")
                    for chunk in iter(lambda: response.read(_CHUNK), b""):
                        total += len(chunk)
                        if total > module_archive.MAX_ARCHIVE_BYTES:
                            raise FetchError("download exceeds size limit")
                        digest.update(chunk)
                        out.write(chunk)
            except (urllib.error.URLError, OSError, ValueError) as exc:
                if isinstance(exc, FetchError):
                    raise
                raise FetchError(f"download failed: {exc}") from exc
        actual = digest.hexdigest()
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

