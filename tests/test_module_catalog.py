"""Hermetic tests for offline catalog inspection and planning."""
import argparse
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from rootforge.core import module, module_catalog as catalog


def entry(mid, **extra):
    return {
        "id": mid, "name": mid, "version": "v1", "versionCode": 1,
        "versions": [{"version": "v1", "versionCode": 1,
                      "zipUrl": f"https://example.invalid/{mid}.zip"}],
        **extra,
    }


def snapshot(*rows):
    return json.dumps({"id": "test", "name": "Test repository",
                       "metadata": {"version": 1}, "modules": rows}).encode()


class ModuleCatalogTest(unittest.TestCase):
    def test_catalog_digest_and_untrusted_verified_claim(self):
        data = snapshot(entry("base", verified=True))
        parsed = catalog.parse_snapshot(data)
        import hashlib
        self.assertEqual(parsed["snapshot_sha256"], hashlib.sha256(data).hexdigest())
        self.assertTrue(parsed["metadata_only"])
        self.assertNotIn("verified", parsed["modules"]["base"])

    def test_current_version_not_highest_historical_version(self):
        first = entry("base")
        first["versions"].append({"version": "v9", "versionCode": 9,
                                  "zipUrl": "https://example.invalid/new.zip"})
        selected = catalog.parse_snapshot(snapshot(first))["modules"]["base"]
        self.assertEqual(selected["zipUrl"], "https://example.invalid/base.zip")

    def test_reject_malformed_entries_without_hiding_reasons(self):
        bad = [
            entry("../escape"), entry("bool", versionCode=True),
            entry("badname", name="\x1b[2J"), entry("missing", versions=[]),
            entry("ambiguous", versions=entry("ambiguous")["versions"] * 2),
            entry("api", minApi=34, maxApi=20),
            entry("deps", require="base"),
            entry("root", manager={"magisk": {"min": True}}),
        ]
        parsed = catalog.parse_snapshot(snapshot(entry("ok"), *bad))
        self.assertEqual(list(parsed["modules"]), ["ok"])
        self.assertEqual(len(parsed["rejected"]), len(bad))

    def test_reject_non_https_or_credential_urls(self):
        for url in ("http://example.invalid/a.zip", "file:///tmp/a.zip",
                    "https://user:pass@example.invalid/a.zip",
                    "https://example.invalid/a.zip#fragment", "https://",
                    "https://example.invalid:bad/a.zip", "https://example.invalid/a b",
                    "https://example.invalid\\a.zip"):
            with self.subTest(url=url):
                row = entry("base")
                row["versions"][0]["zipUrl"] = url
                parsed = catalog.parse_snapshot(snapshot(row))
                self.assertEqual(len(parsed["rejected"]), 1)

    def test_reject_duplicate_ids_even_if_first_is_invalid(self):
        with self.assertRaises(catalog.CatalogError):
            catalog.parse_snapshot(snapshot(entry("base", versions=[]), entry("base")))

    def test_reject_duplicate_json_keys_and_unsupported_schema(self):
        for data in (b'{"id":"a","id":"b"}', b'{"x":NaN}',
                     b'{"metadata":{"version":true},"modules":[]}',
                     b'{"metadata":{"version":2},"modules":[]}', b'\xff'):
            with self.subTest(data=data), self.assertRaises(catalog.CatalogError):
                catalog.parse_snapshot(data)

    def test_catalog_byte_limit(self):
        with patch.object(catalog, "MAX_BYTES", 8), self.assertRaises(catalog.CatalogError):
            catalog.parse_snapshot(snapshot(entry("base")))

    def test_catalog_file_read_never_downloads(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "catalog.json"
            path.write_bytes(snapshot(entry("base")))
            self.assertIn("base", catalog.read_snapshot(path)["modules"])
            with self.assertRaises((OSError, catalog.CatalogError)):
                catalog.read_snapshot(Path(tmp))

    def test_dependency_order_and_shared_dependency(self):
        parsed = catalog.parse_snapshot(snapshot(
            entry("top", require=["a", "b"]), entry("a", require=["shared"]),
            entry("b", require=["shared"]), entry("shared")))
        plan = catalog.plan(parsed, "top", manager="magisk")
        self.assertEqual([r["id"] for r in plan["dependency_order"]], ["shared", "a", "b", "top"])
        self.assertFalse(plan["install_authorized"])

    def test_cycles_and_missing_dependencies_fail_closed(self):
        for rows in ((entry("top", require=["top"]),),
                     (entry("top", require=["other"]), entry("other", require=["top"])),
                     (entry("top", require=["absent"]),),
                     (entry("top", require=["bad"]), entry("bad", versions=[]))):
            with self.subTest(rows=rows):
                plan = catalog.plan(catalog.parse_snapshot(snapshot(*rows)), "top", manager="apatch")
                self.assertTrue(plan["blockers"])
                self.assertEqual(plan["dependency_order"], [])

    def test_unknown_target_and_manager_fail(self):
        parsed = catalog.parse_snapshot(snapshot(entry("base")))
        self.assertTrue(catalog.plan(parsed, "absent", manager="magisk")["blockers"])
        with self.assertRaises(catalog.CatalogError):
            catalog.plan(parsed, "base", manager="unsupported")

    def test_top_level_overrides_manager_constraints_including_empty_list(self):
        parsed = catalog.parse_snapshot(snapshot(
            entry("top", require=[], arch=["arm64-v8a"],
                  manager={"magisk": {"require": ["absent"], "arch": ["x86"]}})))
        plan = catalog.plan(parsed, "top", manager="magisk", abi="arm64-v8a")
        self.assertEqual(plan["blockers"], [])
        self.assertEqual([r["id"] for r in plan["dependency_order"]], ["top"])

    def test_manager_require_and_profile_constraints(self):
        parsed = catalog.parse_snapshot(snapshot(
            entry("top", minApi=30, maxApi=35, devices=["test model"],
                  manager={"kernelsu": {"require": ["base"], "arch": ["arm64-v8a"], "min": 100}}),
            entry("base")))
        for profile in ({}, {"api": 29, "device": "test model", "abi": "arm64-v8a", "manager_version": 100},
                        {"api": 30, "device": "wrong", "abi": "arm64-v8a", "manager_version": 100},
                        {"api": 30, "device": "test model", "abi": "x86", "manager_version": 100},
                        {"api": 30, "device": "test model", "abi": "arm64-v8a", "manager_version": 99}):
            with self.subTest(profile=profile):
                self.assertTrue(catalog.plan(parsed, "top", manager="kernelsu", **profile)["blockers"])
        plan = catalog.plan(parsed, "top", manager="kernelsu", api=30, device="test model",
                            abi="arm64-v8a", manager_version=100)
        self.assertEqual([r["id"] for r in plan["dependency_order"]], ["base", "top"])

    def test_long_chain_uses_iterative_resolution(self):
        rows = [entry(f"m{i}", require=[f"m{i+1}"] if i < 1099 else []) for i in range(1100)]
        parsed = catalog.parse_snapshot(snapshot(*rows))
        plan = catalog.plan(parsed, "m0", manager="magisk")
        self.assertEqual(len(plan["dependency_order"]), 1100)
        self.assertEqual(plan["dependency_order"][0]["id"], "m1099")

    def test_cli_dispatch_does_not_run_scripts(self):
        parser = argparse.ArgumentParser()
        module.add_parser(parser.add_subparsers(dest="command", required=True))
        with tempfile.TemporaryDirectory() as tmp, patch.object(module, "exec_script") as script:
            path = Path(tmp) / "modules.json"
            path.write_bytes(snapshot(entry("base"), entry("other", require=["absent"])))
            for argv, status in ((["catalog", str(path), "--search", "BASE"], 0),
                                 (["plan", str(path), "base", "--manager", "magisk"], 0),
                                 (["plan", str(path), "other", "--manager", "magisk"], 3)):
                with self.subTest(argv=argv), contextlib.redirect_stdout(io.StringIO()) as out:
                    self.assertEqual(module.dispatch(parser.parse_args(["module", *argv])), status)
                    payload = json.loads(out.getvalue())
                    self.assertTrue(payload["metadata_only"])
                    if argv[0] == "catalog":
                        self.assertEqual([r["id"] for r in payload["modules"]], ["base"])
                    else:
                        self.assertFalse(payload["install_authorized"])
            script.assert_not_called()


if __name__ == "__main__":
    unittest.main()
