#!/usr/bin/env python3
"""The Termux Desktop mode wrapper and the copy the Android app installs must match.

The app writes its bundled copy into Termux when `rootforge-desktop-mode` is missing,
so a change to termux/desktop-mode-entry.sh has to reach the bundle too. Stdlib only.
Victorious Framework | Origin Source Labs
"""
from __future__ import annotations

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "termux" / "desktop-mode-entry.sh"
BUNDLE = ROOT / "android-app/core/src/main/resources/ai/rootforge/os/desktopmode/desktop-mode-entry.sh"
HEREDOC_END = "ROOTFORGE_ENTRY_EOF"


class DesktopModeEntryBundleTest(unittest.TestCase):
    def test_bundle_matches_termux_wrapper(self) -> None:
        self.assertEqual(SOURCE.read_bytes(), BUNDLE.read_bytes(),
                         "copy termux/desktop-mode-entry.sh to the :core desktopmode resources")

    def test_wrapper_never_contains_the_heredoc_delimiter(self) -> None:
        lines = SOURCE.read_text(encoding="utf-8").splitlines()
        self.assertNotIn(HEREDOC_END, lines)

    def test_wrapper_is_ascii(self) -> None:
        SOURCE.read_bytes().decode("ascii")


if __name__ == "__main__":
    unittest.main()
