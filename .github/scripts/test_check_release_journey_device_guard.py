#!/usr/bin/env python3
"""Tests check-release-journey-device-guard.sh against a stand-in for Gradle. Run from the repository root with:

    python3 -m unittest discover -s .github/scripts -p 'test_*.py'
"""

import subprocess
import tempfile
import unittest
from pathlib import Path

GUARD = Path(__file__).resolve().parent / "check-release-journey-device-guard.sh"

# What the real dry run lists of the tasks the guard reads, among about 1,700 others.
ANCHORS = [
    ":app:connectedDebugAndroidTest",
    ":app:connectedAndroidTest",
    ":app:connectedCheck",
    ":releasetest:connectedCheck",
    ":releasetest:connectedAndroidTest",
]
REFUSAL = "It runs on Gradle Managed Devices only: on a phone it installs the app under its release ID"


class CheckReleaseJourneyDeviceGuardTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def run_guard(self, anchors, direct_output=REFUSAL, direct_status=1):
        """The guard's exit status and output, where Gradle's dry run of the anchors lists `anchors`."""
        (self.directory / "anchors").write_text("".join(f"{task} SKIPPED\n" for task in anchors), encoding="utf-8")
        (self.directory / "direct").write_text(direct_output + "\n", encoding="utf-8")
        gradlew = self.directory / "gradlew"
        gradlew.write_text(
            "#!/usr/bin/env bash\n"
            'case "$*" in\n'
            "    *:releasetest:connectedBenchmarkReleaseAndroidTest*)\n"
            f"        cat direct >&2; exit {direct_status} ;;\n"
            "    *) cat anchors ;;\n"
            "esac\n",
            encoding="utf-8",
        )
        gradlew.chmod(0o755)
        guard = subprocess.run([str(GUARD)], cwd=self.directory, capture_output=True, text=True, timeout=60)
        return guard.returncode, guard.stdout + guard.stderr

    def test_passes_when_the_anchors_leave_the_journey_out_and_its_own_run_is_refused(self):
        status, output = self.run_guard(ANCHORS)
        self.assertEqual(0, status, output)

    def test_fails_when_the_dry_run_lists_nothing(self):
        status, output = self.run_guard([])
        self.assertEqual(1, status, output)
        self.assertIn("::error::", output)

    def test_fails_when_any_task_it_must_list_is_missing(self):
        for missing in (
            ":app:connectedDebugAndroidTest",
            ":releasetest:connectedCheck",
            ":releasetest:connectedAndroidTest",
        ):
            with self.subTest(missing=missing):
                status, output = self.run_guard([task for task in ANCHORS if task != missing])
                self.assertEqual(1, status, output)
                self.assertIn(missing, output)

    def test_a_task_whose_name_only_begins_like_a_required_one_does_not_stand_in_for_it(self):
        anchors = [task.replace(":app:connectedDebugAndroidTest", ":app:connectedDebugAndroidTestReport") for task in ANCHORS]
        status, output = self.run_guard(anchors)
        self.assertEqual(1, status, output)

    def test_fails_when_the_anchors_reach_the_journey(self):
        status, output = self.run_guard([*ANCHORS, ":releasetest:connectedBenchmarkReleaseAndroidTest"])
        self.assertEqual(1, status, output)
        self.assertIn("reaches the minified release journey", output)

    def test_fails_when_the_journeys_own_connected_run_is_not_refused(self):
        status, output = self.run_guard(ANCHORS, direct_status=0)
        self.assertEqual(1, status, output)
        self.assertIn("ran without the opt-in property", output)

    def test_fails_when_the_journeys_own_connected_run_fails_for_another_reason(self):
        status, output = self.run_guard(ANCHORS, direct_output="Could not resolve all dependencies")
        self.assertEqual(1, status, output)
        self.assertIn("failed for another reason", output)


if __name__ == "__main__":
    unittest.main()
