#!/usr/bin/env python3
"""Tests check_bundles.py's check of the map keys in the bundles' code. Run from the repository
root with

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import io
import sys
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import check_bundles  # noqa: E402

STADIA = "dry-run-stadia-placeholder-not-a-key"
THUNDERFOREST = "dry-run-thunderforest-placeholder-not-a-key"


def bundle(*dex_strings):
    """A bundle whose code holds the given strings, split across two dex files as R8 may split it."""
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("base/manifest/AndroidManifest.xml", b"\x03\x00")
        for index, text in enumerate(dex_strings, start=1):
            name = "classes.dex" if index == 1 else f"classes{index}.dex"
            archive.writestr(f"base/dex/{name}", b"dex\n039\x00" + text.encode() + b"\x00")
        archive.writestr("base/res/raw/notes.txt", f"{STADIA} {THUNDERFOREST}".encode())
    data.seek(0)
    return zipfile.ZipFile(data)


class CheckMapKeysTest(unittest.TestCase):
    def check(self, archive, form_factor, keys=(STADIA, THUNDERFOREST)):
        report = check_bundles.Report()
        with redirect_stdout(io.StringIO()):
            check_bundles.check_map_keys(report, archive, form_factor, list(keys))
        return report

    def test_a_phone_bundle_carrying_both_keys_passes(self):
        report = self.check(bundle(f"key {STADIA}", f"other {THUNDERFOREST}"), "phone")

        self.assertEqual(report.failures, [])
        self.assertIn("- its code carries the 2 map keys it was built with", report.lines)

    def test_a_phone_bundle_missing_a_key_fails_without_naming_it(self):
        report = self.check(bundle(f"key {STADIA}"), "phone")

        self.assertEqual(len(report.failures), 1)
        self.assertIn("1 of them missing", report.failures[0])
        self.assertNotIn(THUNDERFOREST, "\n".join(report.lines))

    def test_a_key_outside_the_code_does_not_count(self):
        report = self.check(bundle("no keys here"), "phone")

        self.assertIn("2 of them missing", report.failures[0])

    def test_a_watch_bundle_carrying_a_key_fails(self):
        report = self.check(bundle(f"key {THUNDERFOREST}"), "watch")

        self.assertEqual(len(report.failures), 1)
        self.assertIn("only the phone's may", report.failures[0])

    def test_a_watch_bundle_without_keys_passes(self):
        report = self.check(bundle("tiles"), "watch")

        self.assertEqual(report.failures, [])
        self.assertIn("- its code carries no map key", report.lines)

    def test_no_keys_given_checks_nothing(self):
        report = self.check(bundle(), "phone", keys=())

        self.assertEqual((report.failures, report.lines), ([], []))


if __name__ == "__main__":
    unittest.main()
