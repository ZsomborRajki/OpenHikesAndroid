"""Exercise the actual device report parser without a device."""
from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest

import compare


def report():
    return {"benchmarks": [
        {"name": "coldStart", "metrics": {"timeToInitialDisplayMs": {"runs": [18, 19]}}, "sampledMetrics": {}},
        {"name": "firstSheetDrag", "metrics": {"frameCount": {"runs": [1, 2]}},
         "sampledMetrics": {"frameOverrunMs": {"runs": [[-0.1], [1.2, 1.3]]}}},
    ]}


class ReportDevice:
    is_emulator = False
    tests = "app.openhikes.baselineprofile.example"

    def __init__(self, reports):
        self.reports = iter(reports)

    def shell(self, command):
        if command.startswith("rm -f "):
            return ""
        if command.startswith("am instrument "):
            return "OK (2 tests)"
        if not command.startswith("cat ") or "||" not in command:
            raise AssertionError(command)
        result = next(self.reports)
        if isinstance(result, BaseException):
            raise result
        return result

    def measure(self, apk):
        return compare.Device.instrument(self)


class ComparisonReportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "rounds.json"
        self.errors = io.StringIO()
        self.output = io.StringIO()

    def compare_reports(self, *reports):
        with redirect_stderr(self.errors), redirect_stdout(self.output):
            compare.compare(ReportDevice(reports), len(reports) // 2, self.path)

    def test_bad_output_between_good_pairs_does_not_hide_or_end_the_comparison(self):
        good = json.dumps(report())
        self.compare_reports(good, good, good, '{"benchmarks": [', "unreadable", good, good, good)
        self.assertIn("Partial comparison", self.errors.getvalue())
        self.assertIn("2 of 4 rounds", self.output.getvalue())
        saved = json.loads(self.path.read_text())
        self.assertEqual(2, len(saved))
        self.assertEqual({"coldStart timeToInitialDisplayMs": [18, 19],
                          "firstSheetDrag frameOverrunMs": [-0.1, 1.2, 1.3]}, saved[0][compare.WITH])

    def test_missing_and_invalid_measurements_do_not_count_as_a_round(self):
        broken = report()
        broken["benchmarks"][1]["sampledMetrics"]["frameOverrunMs"]["runs"] = [[None]]
        short = json.dumps({"benchmarks": report()["benchmarks"][:1]})
        invalid_encoding = UnicodeDecodeError("utf-8", bytes([255]), 0, 1, "invalid byte")
        for raw in ("", "{}", "null", json.dumps(broken), short, invalid_encoding):
            with self.subTest(raw=raw), self.assertRaisesRegex(SystemExit, "0 of 1"):
                self.compare_reports(raw, raw)
            self.assertFalse(self.path.exists())

    def test_lost_device_remains_fatal_even_with_a_saved_pair(self):
        good = json.dumps(report())
        with self.assertRaisesRegex(SystemExit, "device changed"):
            self.compare_reports(good, good, SystemExit("device changed"), good)
        self.assertEqual(1, len(json.loads(self.path.read_text())))
