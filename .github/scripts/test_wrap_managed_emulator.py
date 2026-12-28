"""Exercise the CI wrapper in a disposable SDK without touching running emulators."""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


class WrapManagedEmulatorTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        workspace = root / "work & logs"
        self.logs = workspace / "build/emulator-logs"
        sdk = root / "fake sdk"
        self.emulator = sdk / "emulator/emulator"
        self.emulator.parent.mkdir(parents=True)
        self.emulator.write_text(
            "#!/usr/bin/env bash\n"
            "printf '<%s>\\n' \"$@\"\n"
            "echo diagnostic >&2\n"
            "exit 17\n"
        )
        self.emulator.chmod(0o755)

        scripts = workspace / ".github/scripts"
        scripts.mkdir(parents=True)
        installer = shutil.copy(Path(__file__).with_name("wrap-managed-emulator.sh"), scripts)
        cleanup = scripts / "stop-lingering-emulator.sh"
        cleanup.write_text('#!/usr/bin/env bash\necho "$@" >> cleanup\n')
        cleanup.chmod(0o755)
        subprocess.run(
            [installer],
            cwd=workspace,
            env={"PATH": os.environ["PATH"], "ANDROID_HOME": str(sdk), "GITHUB_WORKSPACE": str(workspace)},
            check=True,
        )
        self.assertEqual((workspace / "cleanup").read_text(), "--drop-snapshots\n")

    def check_call(self, args, expected):
        result = subprocess.run(
            [self.emulator, *args],
            cwd=self.emulator.parent,
            env={"PATH": os.environ["PATH"]},
            capture_output=True,
            text=True,
            timeout=10,
        )
        self.assertEqual(result.returncode, 17)
        self.assertEqual(result.stdout, "".join(f"<{arg}>\n" for arg in expected))
        self.assertEqual(result.stderr, "diagnostic\n")

    def test_both_launch_forms_get_memory_and_separate_logs_with_both_streams(self):
        seen = set()
        for args in [["-no-window", "-avd", "Pixel Phone"], ["@Tablet", "-read-only"]]:
            expected = ["-memory", "6144", *args]
            self.check_call(args, expected)
            logs = set(self.logs.glob("emulator-*.log"))
            self.assertEqual(len(logs - seen), 1)
            log, = logs - seen
            self.assertCountEqual(
                log.read_text().splitlines(),
                ["emulator " + " ".join(expected), *(f"<{arg}>" for arg in expected), "diagnostic"],
            )
            seen = logs

    def test_utility_calls_pass_through_without_logging(self):
        for args in [
            ["-list-avds"], ["-version"], ["@Pixel", "-snapshot-list"],
            ["-avd", "Pixel Phone", "-webcam-list"], ["-help-memory", "@Tablet"],
        ]:
            self.check_call(args, args)
        self.assertFalse(self.logs.exists())
