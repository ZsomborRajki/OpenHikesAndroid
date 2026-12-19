#!/usr/bin/env python3
"""Tests check_bundles.py's check of the bundles' network trust. Run from the repository root with

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import io
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import check_bundles  # noqa: E402

ANCHOR_SUBJECT = "OpenHikes release journey test anchor (never in a release)".encode()


class CheckNetworkTrustTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def bundle_with(self, entries):
        """A bundle on disk holding the given entries, name to bytes."""
        path = self.directory / "app-release.aab"
        with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("base/manifest/AndroidManifest.xml", b"\x03\x00")
            for name, content in entries.items():
                archive.writestr(name, content)
        return path

    def check(self, bundle, attributes=None):
        report = check_bundles.Report()
        with redirect_stdout(io.StringIO()):
            check_bundles.check_network_trust(report, bundle, attributes or {})
        return report

    def test_a_bundle_trusting_only_the_system_passes(self):
        report = self.check(self.bundle_with({"base/dex/classes.dex": b"dex\n039\x00tiles.openhikes.app\x00"}))

        self.assertEqual(report.failures, [])
        self.assertIn("- carries nothing of the release journey's test trust", report.lines)

    def test_a_network_security_config_fails(self):
        attributes = {f"{check_bundles.ANDROID}networkSecurityConfig": "@xml/release_journey_network_security_config"}

        report = self.check(self.bundle_with({}), attributes)

        self.assertEqual(len(report.failures), 1)
        self.assertIn("names @xml/release_journey_network_security_config", report.failures[0])

    def test_cleartext_traffic_fails(self):
        report = self.check(self.bundle_with({}), {f"{check_bundles.ANDROID}usesCleartextTraffic": "true"})

        self.assertEqual(len(report.failures), 1)
        self.assertIn("usesCleartextTraffic is true", report.failures[0])

    def test_the_anchor_under_any_name_fails(self):
        report = self.check(self.bundle_with({"base/res/raw/a.der": b"\x30\x82" + ANCHOR_SUBJECT}))

        self.assertEqual(len(report.failures), 1)
        self.assertIn("base/res/raw/a.der", report.failures[0])

    def test_the_journeys_resources_by_name_fail(self):
        report = self.check(
            self.bundle_with(
                {
                    "base/res/xml/release_journey_network_security_config.xml": b"\x03\x00",
                    "base/resources.pb": b"raw\x00release_journey_anchor\x00",
                }
            )
        )

        self.assertIn("base/res/xml/release_journey_network_security_config.xml", report.failures[0])
        self.assertIn("base/resources.pb", report.failures[0])

    def test_the_mapping_for_play_is_not_searched(self):
        report = self.check(self.bundle_with({check_bundles.MAPPING_IN_BUNDLE: b"# release_journey"}))

        self.assertEqual(report.failures, [])


if __name__ == "__main__":
    unittest.main()
