#!/usr/bin/env python3
"""Tests run-with-hang-dump.sh with commands that end and with a JVM that never does. Run from the repository root with:

    python3 -m unittest discover -s .github/scripts -p 'test_*.py'

The JVM needs a JDK on the PATH. It goes by a name made up for the test, never by Gradle's own, so
the test ends no test JVM of a build that runs beside it.
"""

import os
import re
import shutil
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
        java.nio.file.Files.createFile(java.nio.file.Path.of("stuck"));
        new java.util.concurrent.CountDownLatch(1).await();
    }
}
"""

# On a busy machine the limit could be over before the JVM is up. So the wrapper finds this in place
# of pgrep, which answers once the JVM is in the method it never leaves.
PGREP = f"""#!/usr/bin/env bash
until [[ -e stuck ]]; do sleep 0.1; done
exec {shutil.which("pgrep")} "$@"
"""


class RunWithHangDumpTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.test_jvm = f"Stand-in Test Executor {uuid.uuid4()}"

    def run_wrapper(self, limit_seconds, *command, path=os.environ["PATH"]):
        """The exit status, output and errors of the wrapper, once nothing holds its output open any more."""
        wrapper = subprocess.Popen(
            [str(WRAPPER), str(limit_seconds), *command],
            cwd=self.directory,
            env={**os.environ, "PATH": path, "TEST_JVM_PATTERN": self.test_jvm},
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            # A process group of its own, so that whatever the wrapper leaves behind can be found.
            start_new_session=True,
        )
        self.addCleanup(self.end_group, wrapper.pid)
        output, errors = wrapper.communicate(timeout=120)
        self.assert_nothing_left_of(wrapper.pid)
        return wrapper.returncode, output, errors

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
        status, output, errors = self.run_wrapper(3600, "bash", "-c", 'printf "[%s]" "$@"', "bash", "two words", "*")
        self.assertEqual(0, status, output + errors)
        self.assertEqual("[two words][*]", output)

    def test_a_command_that_fails_inside_the_limit_keeps_its_exit_status(self):
        status, output, errors = self.run_wrapper(3600, "bash", "-c", "echo failed; exit 7")
        self.assertEqual(7, status, output + errors)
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
        stand_ins = self.directory / "bin"
        stand_ins.mkdir()
        pgrep = stand_ins / "pgrep"
        pgrep.write_text(PGREP, encoding="utf-8")
        pgrep.chmod(0o755)

        status, output, errors = self.run_wrapper(3, "./build", path=f"{stand_ins}{os.pathsep}{os.environ['PATH']}")

        self.assertEqual(1, status, output + errors)
        for number in (1, 2):
            dump = re.search(
                rf"::group::Thread dump {number} of test JVM \d+ after 3s\n(.*?)::endgroup::", output, re.DOTALL
            )
            self.assertIsNotNone(dump, output + errors)
            self.assertIn("Stuck.waitForWhatNeverComes", dump.group(1), errors)
        self.assertRegex(output, r"::error::Test JVM \d+ was still running after 3s")
        self.assertIn("BUILD FAILED", output)


if __name__ == "__main__":
    unittest.main()
