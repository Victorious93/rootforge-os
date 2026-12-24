"""Hermetic tests for checksum-required module downloads (#123). No network."""
import argparse
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from rootforge.core import module, module_archive, module_catalog, module_fetch as fetcher

PROP = (b"id=example\nname=Example\nversion=v1\nversionCode=1\n"
        b"author=Someone\ndescription=Test module\n")


def zip_bytes(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        for name, data in files.items():
            zf.writestr(name, data)
    return buf.getvalue()


def snapshot_bytes(url="https://example.invalid/example.zip"):
    return json.dumps({"id": "t", "name": "T", "metadata": {"version": 1}, "modules": [
        {"id": "example", "name": "Example", "version": "v1", "versionCode": 1,
         "versions": [{"version": "v1", "versionCode": 1, "zipUrl": url}]}]}).encode()


class FakeResponse(io.BytesIO):
    def __init__(self, data, *, url="https://example.invalid/example.zip", length=None):
        super().__init__(data)
        self._url = url
        self.headers = {"Content-Length": str(len(data) if length is None else length)}

    def geturl(self):
        return self._url


class ModuleFetchTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.cache = Path(self._tmp.name) / "cache"
        self.snap = module_catalog.parse_snapshot(snapshot_bytes())
        self.good = zip_bytes({"module.prop": PROP, "service.sh": b"echo hi\n"})
        self.digest = hashlib.sha256(self.good).hexdigest()

    def tearDown(self):
        self._tmp.cleanup()

    def files(self):
        return sorted(p.relative_to(self.cache).as_posix() for p in self.cache.rglob("*") if p.is_file())

    def run_fetch(self, body, digest=None, **resp):
        with patch.object(fetcher, "_open", return_value=FakeResponse(body, **resp)) as opened:
            result = fetcher.fetch(self.snap, "example", digest or self.digest, cache=self.cache)
        return result, opened

    def test_matching_download_is_inspected_and_kept(self):
        result, opened = self.run_fetch(self.good)
        opened.assert_called_once_with("https://example.invalid/example.zip")
        self.assertEqual(result["blockers"], [])
        self.assertEqual(self.files(), [f"example/1-{self.digest}.zip"])
        self.assertEqual(Path(result["path"]).read_bytes(), self.good)
        self.assertEqual(os.stat(result["path"]).st_mode & 0o777, 0o600)
        self.assertFalse(result["install_authorized"])
        self.assertTrue(result["digest_matches"])

    def test_cached_copy_is_reused_without_network(self):
        self.run_fetch(self.good)
        with patch.object(fetcher, "_open", side_effect=AssertionError("network used")):
            result = fetcher.fetch(self.snap, "example", self.digest, cache=self.cache)
        self.assertTrue(result["cached"])

    def test_digest_is_required_and_mismatch_keeps_nothing(self):
        for bad in ("", "abc", "g" * 64):
            with self.subTest(bad=bad), self.assertRaisesRegex(fetcher.FetchError, "64 hex digits"):
                fetcher.fetch(self.snap, "example", bad, cache=self.cache)
        with self.assertRaisesRegex(fetcher.FetchError, "SHA-256 mismatch"):
            self.run_fetch(self.good, digest="0" * 64)
        self.assertEqual(self.files(), [])

    def test_blocked_or_broken_archive_is_not_kept(self):
        bad = zip_bytes({"module.prop": PROP, "../escape.sh": b"x"})
        result, _ = self.run_fetch(bad, digest=hashlib.sha256(bad).hexdigest())
        self.assertIsNone(result["path"])
        self.assertTrue(result["blockers"])
        self.assertEqual(self.files(), [])
        html = b"<html>error page</html>"
        with self.assertRaisesRegex(fetcher.FetchError, "not an intact module ZIP"):
            self.run_fetch(html, digest=hashlib.sha256(html).hexdigest())
        self.assertEqual(self.files(), [])

    def test_version_mismatch_with_catalog_blocks(self):
        other = zip_bytes({"module.prop": PROP.replace(b"versionCode=1", b"versionCode=2")})
        result, _ = self.run_fetch(other, digest=hashlib.sha256(other).hexdigest())
        self.assertTrue(any("versionCode" in b for b in result["blockers"]))
        self.assertEqual(self.files(), [])

    def test_size_limit_and_non_https_final_address(self):
        with patch.object(module_archive, "MAX_ARCHIVE_BYTES", 10):
            with self.assertRaisesRegex(fetcher.FetchError, "size limit"):
                self.run_fetch(self.good)
            with self.assertRaisesRegex(fetcher.FetchError, "size limit"):
                self.run_fetch(self.good, length=5)
        with self.assertRaisesRegex(fetcher.FetchError, "https"):
            self.run_fetch(self.good, url="http://example.invalid/example.zip")
        self.assertEqual(self.files(), [])

    def test_network_error_is_a_fetch_error(self):
        import urllib.error
        with patch.object(fetcher, "_open", side_effect=urllib.error.URLError("down")):
            with self.assertRaisesRegex(fetcher.FetchError, "download failed"):
                fetcher.fetch(self.snap, "example", self.digest, cache=self.cache)
        self.assertEqual(self.files(), [])

    def test_redirect_to_http_is_refused(self):
        handler = fetcher._HttpsOnlyRedirect()
        import urllib.request
        req = urllib.request.Request("https://example.invalid/a.zip")
        with self.assertRaisesRegex(fetcher.FetchError, "non-https"):
            handler.redirect_request(req, None, 302, "Found", {}, "http://example.invalid/a.zip")
        self.assertIsNotNone(handler.redirect_request(req, None, 302, "Found", {}, "https://cdn.example.invalid/a.zip"))

    def test_unknown_module(self):
        with self.assertRaisesRegex(fetcher.FetchError, "not a valid entry"):
            fetcher.fetch(self.snap, "absent", self.digest, cache=self.cache)

    def test_cli_requires_sha256_and_reports(self):
        parser = argparse.ArgumentParser()
        module.add_parser(parser.add_subparsers(dest="command", required=True))
        snap_path = Path(self._tmp.name) / "modules.json"
        snap_path.write_bytes(snapshot_bytes())
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            parser.parse_args(["module", "fetch", str(snap_path), "example"])
        argv = ["module", "fetch", str(snap_path), "example", "--sha256", self.digest, "--cache", str(self.cache)]
        with patch.object(module, "exec_script") as script, \
                patch.object(fetcher, "_open", return_value=FakeResponse(self.good)), \
                contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(module.dispatch(parser.parse_args(argv)), 0)
        script.assert_not_called()
        self.assertFalse(json.loads(out.getvalue())["install_authorized"])
        argv[5] = "0" * 64
        with patch.object(fetcher, "_open", return_value=FakeResponse(self.good)), \
                contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(module.dispatch(parser.parse_args(argv)), 1)
        self.assertIn("SHA-256 mismatch", err.getvalue())


class RepoRefreshTest(unittest.TestCase):
    URL = "https://example.invalid/json/modules.json"

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name) / "repos"

    def tearDown(self):
        self._tmp.cleanup()

    def refresh(self, body, url=None, **resp):
        with patch.object(fetcher, "_open", return_value=FakeResponse(body, url=url or self.URL, **resp)):
            return fetcher.refresh(url or self.URL, directory=self.dir)

    def names(self):
        return sorted(p.name for p in self.dir.iterdir()) if self.dir.exists() else []

    def test_valid_listing_is_kept_with_source_record(self):
        body = snapshot_bytes()
        result = self.refresh(body)
        self.assertEqual(self.names(), ["t.json", "t.source.json"])
        self.assertEqual(Path(result["path"]).read_bytes(), body)
        self.assertEqual(result["snapshot_sha256"], hashlib.sha256(body).hexdigest())
        self.assertIsNone(result["previous_sha256"])
        self.assertEqual(result["modules"], 1)
        source = json.loads((self.dir / "t.source.json").read_text())
        self.assertEqual(source["url"], self.URL)
        for name in ("t.json", "t.source.json"):
            self.assertEqual(os.stat(self.dir / name).st_mode & 0o777, 0o600)
        again = self.refresh(body)
        self.assertFalse(again["changed"])
        self.assertTrue(self.refresh(snapshot_bytes(url="https://example.invalid/v2.zip"))["changed"])

    def test_invalid_listing_never_replaces_the_kept_copy(self):
        good = snapshot_bytes()
        self.refresh(good)
        for bad in (b"<html>rate limited</html>", b"{}", json.dumps({"id": "t", "name": "T", "metadata": {"version": 2}, "modules": []}).encode()):
            with self.subTest(bad=bad[:20]), self.assertRaisesRegex(fetcher.FetchError, "not a valid repository listing"):
                self.refresh(bad)
        self.assertEqual((self.dir / "t.json").read_bytes(), good)
        self.assertEqual(self.names(), ["t.json", "t.source.json"])

    def test_same_id_from_another_address_is_refused(self):
        self.refresh(snapshot_bytes())
        other = "https://mirror.invalid/modules.json"
        with self.assertRaisesRegex(fetcher.FetchError, "another address"):
            self.refresh(snapshot_bytes(url="https://evil.invalid/x.zip"), url=other)
        self.assertIn(b"example.invalid/example.zip", (self.dir / "t.json").read_bytes())

    def test_address_size_and_id_checks(self):
        for url in ("http://example.invalid/modules.json", "file:///etc/passwd",
                    "https://user:pw@example.invalid/m.json", "https://example.invalid/m.json#x"):
            with self.subTest(url=url), self.assertRaisesRegex(fetcher.FetchError, "https"):
                fetcher.refresh(url, directory=self.dir)
        with patch.object(module_catalog, "MAX_BYTES", 10), self.assertRaisesRegex(fetcher.FetchError, "size limit"):
            self.refresh(snapshot_bytes())
        bad_id = json.dumps({"id": "../escape", "name": "T", "metadata": {"version": 1}, "modules": []}).encode()
        with self.assertRaisesRegex(fetcher.FetchError, "file name"):
            self.refresh(bad_id)
        self.assertEqual([n for n in self.names() if not n.startswith(".")], [])
        self.assertEqual(self.names(), [])

    def test_cli_refresh(self):
        parser = argparse.ArgumentParser()
        module.add_parser(parser.add_subparsers(dest="command", required=True))
        argv = ["module", "refresh", self.URL, "--dir", str(self.dir)]
        with patch.object(fetcher, "_open", return_value=FakeResponse(snapshot_bytes(), url=self.URL)), \
                contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(module.dispatch(parser.parse_args(argv)), 0)
        self.assertEqual(json.loads(out.getvalue())["repository_id"], "t")
        with patch.object(fetcher, "_open", return_value=FakeResponse(b"nope", url=self.URL)), \
                contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(module.dispatch(parser.parse_args(argv)), 1)
        self.assertIn("kept copy is unchanged", err.getvalue())


if __name__ == "__main__":
    unittest.main()
