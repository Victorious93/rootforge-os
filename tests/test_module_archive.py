"""Hermetic tests for read-only module ZIP inspection (#123 archive checks)."""
import argparse
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from rootforge.core import module, module_archive as archive

PROP = (b"id=example\nname=Example\nversion=v1\nversionCode=1\n"
        b"author=Someone\ndescription=Test module\n")


def build(path, files, *, mode=None):
    """Write a ZIP; `files` maps name -> bytes, or name -> (bytes, ZipInfo tweak)."""
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
        for name, data in files.items():
            info = zipfile.ZipInfo(name)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = ((mode or {}).get(name, 0o100644)) << 16
            zf.writestr(info, data)
    return path


def central_header(raw, name):
    """Offset of the central directory header for `name`."""
    start = 0
    while True:
        start = raw.index(b"PK\x01\x02", start)
        length = int.from_bytes(raw[start + 28:start + 30], "little")
        if raw[start + 46:start + 46 + length] == name.encode():
            return start
        start += 4


class ModuleArchiveTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def zip(self, files, **kw):
        return str(build(self.tmp / "m.zip", files, **kw))

    def test_clean_module_reports_scripts_features_and_digest(self):
        path = self.zip({"module.prop": PROP, "customize.sh": b"#!/system/bin/sh\n",
                         "service.sh": b"echo hi\n", "system/bin/tool": b"\0",
                         "sepolicy.rule": b"allow x y z\n",
                         "META-INF/com/google/android/update-binary": b"#!/sbin/sh\n"})
        report = archive.inspect(path)
        self.assertEqual(report["blockers"], [])
        self.assertEqual(report["archive_sha256"], hashlib.sha256(Path(path).read_bytes()).hexdigest())
        self.assertEqual(report["module"]["id"], "example")
        self.assertEqual(report["runs_as_root"], ["META-INF/com/google/android/update-binary",
                                                  "customize.sh", "service.sh"])
        self.assertIn("adds SELinux policy rules", report["features"])
        self.assertIn("overlays /system", report["features"])
        self.assertIsNone(report["digest_matches"])
        self.assertFalse(report["install_authorized"])
        self.assertFalse(report["scripts_executed"])

    def test_traversal_absolute_and_odd_names_block(self):
        for name in ("../evil.sh", "a/../../evil", "/etc/passwd", "C:/x", "a\\b",
                     "a//b", "./module.prop", "bad\x01name"):
            with self.subTest(name=name):
                report = archive.inspect(self.zip({"module.prop": PROP, name: b"x"}))
                self.assertTrue(any(name in b or repr(name) in b for b in report["blockers"]),
                                report["blockers"])

    def test_symlink_and_special_entries_block(self):
        for kind in (stat.S_IFLNK | 0o777, stat.S_IFIFO | 0o644, stat.S_IFCHR | 0o644):
            with self.subTest(kind=oct(kind)):
                report = archive.inspect(self.zip({"module.prop": PROP, "link": b"/system"},
                                                  mode={"link": kind}))
                self.assertTrue(any("'link'" in b for b in report["blockers"]), report["blockers"])

    def test_duplicate_names_block_and_case_collisions_warn(self):
        path = self.tmp / "dup.zip"
        with zipfile.ZipFile(path, "w") as zf, self.assertWarns(UserWarning):
            zf.writestr("module.prop", PROP)
            zf.writestr("service.sh", b"one")
            zf.writestr("service.sh", b"two")
        report = archive.inspect(str(path))
        self.assertTrue(any("more than one entry" in b for b in report["blockers"]))
        report = archive.inspect(self.zip({"module.prop": PROP, "Service.sh": b"a", "service.sh": b"b"}))
        self.assertEqual(report["blockers"], [])
        self.assertTrue(any("letter case" in w for w in report["warnings"]))

    def test_module_prop_must_be_at_root_and_well_formed(self):
        report = archive.inspect(self.zip({"folder/module.prop": PROP}))
        self.assertTrue(any("not at the archive root" in b for b in report["blockers"]))
        report = archive.inspect(self.zip({"other.txt": b"x"}))
        self.assertIn("no module.prop in the archive", report["blockers"])
        for prop, needle in ((b"name=x\n", "no id"), (b"id=../x\nversionCode=1\n", "not a valid module id"),
                             (b"id=a\nversionCode=1.5\n", "whole number"),
                             (b"id=a\nid=b\nversionCode=1\n", "more than once"),
                             (b"id=a\nversionCode=1\nname=\x1b[2J\n", "control character"),
                             (b"\xff\xfe", "not UTF-8"),
                             (b"id=a\nversionCode=1\n" + b"#" * archive.MAX_PROP_BYTES, "64 KiB")):
            with self.subTest(prop=prop[:20]):
                report = archive.inspect(self.zip({"module.prop": prop}))
                self.assertTrue(any(needle in b for b in report["blockers"]), report["blockers"])

    def test_warnings_for_crlf_missing_fields_and_http_update(self):
        prop = b"id=a\r\nversionCode=1\r\nupdateJson=http://example.invalid/u.json\r\n"
        report = archive.inspect(self.zip({"module.prop": prop, "service.sh": b"echo\r\n"}))
        self.assertEqual(report["blockers"], [])
        text = " ".join(report["warnings"])
        for needle in ("CR (Windows) line endings", "no author", "updateJson", "'service.sh'"):
            self.assertIn(needle, text)

    def test_expected_digest_must_match(self):
        path = self.zip({"module.prop": PROP})
        good = hashlib.sha256(Path(path).read_bytes()).hexdigest()
        self.assertTrue(archive.inspect(path, expected_sha256=good.upper())["digest_matches"])
        bad = archive.inspect(path, expected_sha256="0" * 64)
        self.assertFalse(bad["digest_matches"])
        self.assertTrue(any("SHA-256" in b for b in bad["blockers"]))
        with self.assertRaises(archive.ArchiveError):
            archive.inspect(path, expected_sha256="abc")

    def test_catalog_comparison(self):
        snap = {"snapshot_sha256": "f" * 64, "modules": {
            "example": {"id": "example", "version": "v1", "versionCode": 1}}}
        path = self.zip({"module.prop": PROP})
        report = archive.inspect(path, catalog=snap)
        self.assertEqual(report["blockers"], [])
        self.assertTrue(report["catalog"]["version_code_matches"])
        snap["modules"]["example"]["versionCode"] = 2
        self.assertTrue(any("versionCode" in b for b in archive.inspect(path, catalog=snap)["blockers"]))
        snap["modules"] = {}
        self.assertFalse(archive.inspect(path, catalog=snap)["catalog"]["found"])

    def test_encrypted_and_unsupported_compression_block(self):
        path = self.tmp / "m.zip"
        build(path, {"module.prop": PROP, "x": b"data"})
        raw = bytearray(path.read_bytes())
        with zipfile.ZipFile(path) as zf:
            infos = {i.filename: i for i in zf.infolist()}
        # Set the encrypted flag on x's local and central headers.
        raw[infos["x"].header_offset + 6] |= 0x1
        raw[central_header(raw, "x") + 8] |= 0x1
        path.write_bytes(bytes(raw))
        report = archive.inspect(str(path))
        self.assertIn("'x': encrypted entry", report["blockers"])
        path2 = self.tmp / "bz.zip"
        with zipfile.ZipFile(path2, "w", zipfile.ZIP_BZIP2) as zf:
            zf.writestr("module.prop", PROP)
        report = archive.inspect(str(path2))
        self.assertTrue(any("compression method 12" in b for b in report["blockers"]))

    def test_corrupt_data_and_non_zip_fail(self):
        path = self.tmp / "m.zip"
        build(path, {"module.prop": PROP, "payload": b"A" * 4096})
        raw = bytearray(path.read_bytes())
        with zipfile.ZipFile(path) as zf:
            info = zf.getinfo("payload")
        start = info.header_offset + 30 + len(info.filename)
        raw[start + 5] ^= 0xFF
        path.write_bytes(bytes(raw))
        with self.assertRaises(archive.ArchiveError):
            archive.inspect(str(path))
        not_zip = self.tmp / "page.zip"
        not_zip.write_bytes(b"<html>not a zip</html>")
        with self.assertRaises(archive.ArchiveError):
            archive.inspect(str(not_zip))

    def test_size_limits(self):
        path = self.zip({"module.prop": PROP, "big": b"\0" * 4096})
        with patch.object(archive, "MAX_TOTAL_UNCOMPRESSED", 2048):
            with self.assertRaisesRegex(archive.ArchiveError, "uncompressed size limit"):
                archive.inspect(path)
        with patch.object(archive, "MAX_ARCHIVE_BYTES", 10):
            with self.assertRaisesRegex(archive.ArchiveError, "archive exceeds size limit"):
                archive.inspect(path)
        with patch.object(archive, "MAX_ENTRIES", 1):
            with self.assertRaisesRegex(archive.ArchiveError, "too many entries"):
                archive.inspect(path)

    def test_lying_size_header_is_caught(self):
        # A central directory that understates file_size must not let more
        # data through: zipfile stops at the declared size and the CRC fails.
        path = self.tmp / "m.zip"
        build(path, {"module.prop": PROP, "big": b"\0" * 100_000})
        raw = bytearray(path.read_bytes())
        with zipfile.ZipFile(path) as zf:
            info = zf.getinfo("big")
        cd_start = central_header(raw, "big")
        raw[cd_start + 24:cd_start + 28] = (10).to_bytes(4, "little")
        lh = info.header_offset
        raw[lh + 22:lh + 26] = (10).to_bytes(4, "little")
        path.write_bytes(bytes(raw))
        with self.assertRaises(archive.ArchiveError):
            archive.inspect(str(path))

    def test_special_files_are_refused_without_blocking(self):
        fifo = self.tmp / "pipe.zip"
        os.mkfifo(fifo)
        with self.assertRaisesRegex(archive.ArchiveError, "regular file"):
            archive.inspect(str(fifo))
        with self.assertRaisesRegex(archive.ArchiveError, "regular file"):
            archive.inspect(str(self.tmp))

    def test_never_extracts(self):
        path = self.zip({"module.prop": PROP, "system/bin/x": b"x", "customize.sh": b"touch /tmp/pwned\n"})
        before = set(self.tmp.rglob("*"))
        archive.inspect(path)
        self.assertEqual(set(self.tmp.rglob("*")), before)

    def test_cli_dispatch_exit_codes_and_no_scripts(self):
        parser = argparse.ArgumentParser()
        module.add_parser(parser.add_subparsers(dest="command", required=True))
        good = self.zip({"module.prop": PROP})
        bad = str(build(self.tmp / "bad.zip", {"module.prop": PROP, "../x": b"x"}))
        junk = self.tmp / "junk.zip"
        junk.write_bytes(b"nope")
        catalog_path = self.tmp / "modules.json"
        catalog_path.write_text(json.dumps({"id": "t", "name": "T", "metadata": {"version": 1}, "modules": [
            {"id": "example", "name": "Example", "version": "v1", "versionCode": 1,
             "versions": [{"version": "v1", "versionCode": 1, "zipUrl": "https://example.invalid/e.zip"}]}]}))
        with patch.object(module, "exec_script") as script:
            for argv, status in ((["inspect", good], 0), (["inspect", bad], 3),
                                 (["inspect", good, "--catalog", str(catalog_path)], 0),
                                 (["inspect", good, "--sha256", "0" * 64], 3)):
                with self.subTest(argv=argv), contextlib.redirect_stdout(io.StringIO()) as out:
                    self.assertEqual(module.dispatch(parser.parse_args(["module", *argv])), status)
                    self.assertFalse(json.loads(out.getvalue())["install_authorized"])
            for argv in (["inspect", str(junk)], ["inspect", good, "--sha256", "xyz"],
                         ["inspect", str(self.tmp / "missing.zip")]):
                with self.subTest(argv=argv), contextlib.redirect_stderr(io.StringIO()) as err:
                    self.assertEqual(module.dispatch(parser.parse_args(["module", *argv])), 1)
                    self.assertIn("rootforge: error:", err.getvalue())
            script.assert_not_called()


if __name__ == "__main__":
    unittest.main()
