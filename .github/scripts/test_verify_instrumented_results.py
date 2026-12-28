"""Run CI's verifier against a temporary Gradle results tree."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from release.verify_release_journey_results import REQUIRED_CASES

SCRIPT = Path(__file__).with_name("verify_instrumented_results.py").resolve()
PASS = '<testcase classname="Smoke" name="passes"/>'
SKIP = '<testcase classname="Smoke" name="ignored"><skipped/></testcase>'


def journey(index, outcome=""):
    cls, method = REQUIRED_CASES[index]
    return f'<testcase classname="{cls}" name="{method}">{outcome}</testcase>'


class VerifyInstrumentedResultsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.write("app", PASS + SKIP)

    def write(self, module, cases, variant="debug", device="phone"):
        path = self.root / module / "build/outputs/androidTest-results/managedDevice" / variant / device
        path.mkdir(parents=True, exist_ok=True)
        (path / "TEST-device.xml").write_text(f"<testsuite>{cases}</testsuite>", encoding="utf-8")

    def verify(self, expected, release=False, modules=":app :feature:hikes"):
        summary = self.root / "summary.md"
        result = subprocess.run(
            [sys.executable, str(SCRIPT)],
            cwd=self.root,
            env=dict(os.environ, DEVICE="phone", TEST_MODULES=modules,
                     RELEASE_JOURNEY=str(release).lower(), GITHUB_STEP_SUMMARY=str(summary)),
            capture_output=True,
            text=True,
        )
        self.assertEqual(expected, result.returncode, result.stderr + result.stdout)
        self.assertFalse(result.stderr)
        self.summary = summary.read_text(encoding="utf-8")
        return result.stdout

    def test_debug_only_allows_individual_skips(self):
        self.write("feature/hikes", PASS)
        self.verify(0)
        self.assertIn(":feature:hikes debug on phone", self.summary)
        self.assertNotIn(":releasetest", self.summary)

    def test_reports_missing_module_and_both_missing_release_cases_together(self):
        self.write("feature/hikes", PASS, device="tablet")
        self.write("feature/hikes", PASS, variant="benchmarkrelease")
        self.write("releasetest", PASS + SKIP, variant="benchmarkrelease")
        self.write("app", journey(0) + journey(1), variant="benchmarkrelease")
        self.verify(1, release=True)
        self.assertIn(":feature:hikes debug on phone", self.summary)
        self.assertIn("No managed-device result files", self.summary)
        for cls, method in REQUIRED_CASES:
            self.assertIn(f"{cls}.{method}", self.summary)

    def test_all_skipped_module_fails_despite_passing_app(self):
        self.write("feature/hikes", SKIP)
        self.verify(1)
        self.assertIn("All tests were skipped", self.summary)

    def test_malformed_xml_does_not_hide_later_modules(self):
        self.write("app", "<testcase>")
        self.write("feature/hikes", PASS)
        self.verify(1)
        self.assertIn("Could not read managed-device results", self.summary)
        self.assertIn(":feature:hikes debug on phone", self.summary)

    def test_failed_case_includes_annotation_and_summary(self):
        self.write("feature/hikes", '<testcase classname="A" name="b"><error message="100% bad"/></testcase>')
        output = self.verify(1)
        self.assertIn("::error title=%3Afeature%3Ahikes debug on phone%3A A.b::100%25 bad", output)
        self.assertIn("`A.b`: 100% bad", self.summary)

    def test_skipped_required_journey_fails_despite_other_passes(self):
        self.write("feature/hikes", PASS)
        self.write("releasetest", journey(0) + journey(1, "<skipped/>") + PASS, variant="benchmarkrelease")
        self.verify(1, release=True)
        self.assertIn(REQUIRED_CASES[1][1], self.summary)

    def test_passes_with_all_modules_and_both_journeys(self):
        self.write("feature/hikes", PASS)
        self.write("releasetest", journey(0) + journey(1), variant="benchmarkrelease")
        self.verify(0, release=True)

    def test_empty_schedule_fails_even_with_both_journeys(self):
        self.write("releasetest", journey(0) + journey(1), variant="benchmarkrelease")
        self.verify(1, release=True, modules="")
        self.assertIn("No instrumented test modules", self.summary)
