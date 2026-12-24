#!/usr/bin/env python3
"""Tests run-with-hang-dump.sh with commands that end and with a JVM that never does. Run from the repository root with:

    python3 -m unittest discover -s .github/scripts -p 'test_*.py'

The JVM needs a JDK on the PATH. It goes by a name made up for the test, never by Gradle's own, so
the test ends no test JVM of a build that runs beside it.
"""

import os
import signal
import subprocess
import tempfile
import time
import unittest
import uuid
from pathlib import Path

WRAPPER = Path(__file__).resolve().parent / "run-with-hang-dump.sh"

STUCK = """
public class Stuck {
    public static void main(String[] args) throws Exception {
        waitForWhatNeverComes();
    }

    static void waitForWhatNeverComes() throws Exception {
        new java.util.concurrent.CountDownLatch(1).await();
    }
}
"""


class RunWithHangDumpTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.test_jvm = f"Stand-in Test Executor {uuid.uuid4()}"

    def run_wrapper(self, limit_seconds, *command):
        """Runs the wrapper to its end, which includes the end of everything that holds its output open."""
        wrapper = subprocess.Popen(
            [str(WRAPPER), str(limit_seconds), *command],
            cwd=self.directory,
            env={**os.environ, "TEST_JVM_PATTERN": self.test_jvm},
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            # A process group of its own, so that whatever the wrapper leaves behind can be found.
            start_new_session=True,
        )
        self.addCleanup(self.end_group, wrapper.pid)
        output, _ = wrapper.communicate(timeout=120)
        self.assert_nothing_left_of(wrapper.pid)
        return wrapper.returncode, output

    def end_group(self, group):
        # Only a failed test leaves anything to end.
        try:
            os.killpg(group, signal.SIGKILL)
        except ProcessLookupError:
            pass

    def assert_nothing_left_of(self, group):
        # A process that was just told to end may take a moment to be gone.
        deadline = time.monotonic() + 30
        while True:
            left = subprocess.run(["pgrep", "-l", "-g", str(group)], capture_output=True, text=True).stdout
            if not left:
                return
            self.assertLess(time.monotonic(), deadline, f"Still running after the wrapper ended:\n{left}")
            time.sleep(0.1)

    def test_a_command_inside_the_limit_keeps_its_output_arguments_and_success(self):
        status, output = self.run_wrapper(3600, "bash", "-c", 'printf "[%s]" "$@"', "bash", "two words", "*")
        self.assertEqual(0, status, output)
        self.assertEqual("[two words][*]", output)

    def test_a_command_that_fails_inside_the_limit_keeps_its_exit_status(self):
        status, output = self.run_wrapper(3600, "bash", "-c", "echo failed; exit 7")
        self.assertEqual(7, status, output)
        self.assertEqual("failed\n", output)

    def test_a_test_jvm_past_the_limit_is_dumped_and_ended_and_the_build_fails(self):
        source = self.directory / "Stuck.java"
        source.write_text(STUCK, encoding="utf-8")
        subprocess.run(["javac", str(source)], check=True, timeout=120)
        # As under Gradle, the JVM's name is on its own command line and not on the wrapper's.
        build = self.directory / "build"
        build.write_text(
            f'#!/usr/bin/env bash\njava -cp . Stuck "{self.test_jvm}" || {{ echo "BUILD FAILED"; exit 1; }}\n',
            encoding="utf-8",
        )
        build.chmod(0o755)

        status, output = self.run_wrapper(3, "./build")

        self.assertEqual(1, status, output)
        self.assertRegex(output, r"::group::Thread dump 1 of test JVM \d+ after 3s")
        self.assertRegex(output, r"::group::Thread dump 2 of test JVM \d+ after 3s")
        self.assertIn("Stuck.waitForWhatNeverComes", output)
        self.assertRegex(output, r"::error::Test JVM \d+ was still running after 3s")
        self.assertIn("BUILD FAILED", output)


if __name__ == "__main__":
    unittest.main()
