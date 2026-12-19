#!/usr/bin/env python3
"""Tests verify_release_journey_results.py. Run from the repository root with:

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import verify_release_journey_results as verifier  # noqa: E402


class VerifyReleaseJourneyResultsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def write_xml(self, name, content):
        path = self.directory / name
        path.write_text(content, encoding="utf-8")
        return path

    def write_both_journeys_passing(self):
        self.write_xml(
            "TEST-device.xml",
            """<testsuite tests="2" failures="0" errors="0" skipped="0">
              <testcase classname="app.openhikes.releasetest.MinifiedReleaseJourneyTest"
                name="recordsAHikeKeepsItThroughARelaunchAndShowsItOnAWidget" />
              <testcase classname="app.openhikes.releasetest.MinifiedReleaseNetworkJourneyTest"
                name="drawsAServedTileAndShowsAServedForecast" />
            </testsuite>""",
        )

    def test_passes_when_both_selected_journeys_execute_and_pass(self):
        self.write_both_journeys_passing()

        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report("pixelPhoneApi35", "35", "4KB", "abcdef1234567890", summary)

        self.assertTrue(ok)
        self.assertIn("**PASSED**", markdown)
        self.assertIn("`abcdef123456`", markdown)
        self.assertIn("API 35", markdown)

    def test_fails_when_gradle_failed_even_though_the_results_pass(self):
        self.write_both_journeys_passing()

        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report(
            "pixelPhoneApi37", "37", "16KB", "abcdef1234567890", summary, gradle_outcome="failure"
        )

        self.assertFalse(ok)
        self.assertIn("**FAILED**", markdown)
        self.assertIn("`failure`", markdown)

    def test_fails_when_a_required_journey_is_replaced_by_another_method_of_its_class(self):
        self.write_xml(
            "TEST-pixelPhoneApi37.xml",
            """<testsuite tests="2" failures="0" errors="0" skipped="0">
              <testcase classname="app.openhikes.releasetest.MinifiedReleaseJourneyTest" name="smoke" />
              <testcase classname="app.openhikes.releasetest.MinifiedReleaseNetworkJourneyTest"
                name="drawsAServedTileAndShowsAServedForecast" />
            </testsuite>""",
        )

        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report("pixelPhoneApi37", "37", "16KB", "abcdef1234567890", summary)

        self.assertFalse(ok)
        self.assertIn("MinifiedReleaseJourneyTest.recordsAHikeKeepsItThroughARelaunchAndShowsItOnAWidget", markdown)

    def test_fails_when_a_selected_journey_class_did_not_run(self):
        self.write_xml(
            "TEST-pixelPhoneApi37.xml",
            """<testsuite tests="1" failures="0" errors="0" skipped="0">
              <testcase classname="app.openhikes.releasetest.MinifiedReleaseJourneyTest"
                name="recordsAHikeKeepsItThroughARelaunchAndShowsItOnAWidget" />
            </testsuite>""",
        )

        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report("pixelPhoneApi37", "37", "16KB", "abcdef1234567890", summary)

        self.assertFalse(ok)
        self.assertIn("**FAILED**", markdown)
        self.assertIn("MinifiedReleaseNetworkJourneyTest", markdown)

    def test_fails_when_no_result_files_exist(self):
        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report("pixelPhoneApi35", "35", "4KB", "abcdef1234567890", summary)

        self.assertFalse(ok)
        self.assertIn("No managed-device result files were written", markdown)

    def test_image_unavailable_fails_and_records_isolated_fallback_guidance(self):
        summary = verifier.summarize_results(self.directory)
        ok, markdown = verifier.build_report(
            "pixelPhoneApi37",
            "37",
            "16KB",
            "abcdef1234567890",
            summary,
            setup_status="image-unavailable",
        )

        self.assertFalse(ok)
        self.assertIn("**IMAGE UNAVAILABLE**", markdown)
        self.assertIn("never a contributor's personal phone", markdown)


if __name__ == "__main__":
    unittest.main()
