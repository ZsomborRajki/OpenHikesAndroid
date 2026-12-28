"""Run with python3 -m unittest discover -s baselineprofile. No adb, Gradle or device."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import compare

# Run the real remote guards in a temporary directory. Each package file holds
# the path assigned by this install. An unrelated installer writes "foreign".
SHELL = r'''
getprop() { echo 1; }
pm() {
    case "$1" in
        list)
            [ "$*" = "list packages -u app.openhikes" ] || exit 1
            for pkg in app.openhikes*; do
                if [ -f "$pkg" ]; then echo "package:$pkg"; fi
            done ;;
        install)
            [ "$2" = "-R" ] || exit 1
            pkg=$(cat)
            [ ! -e "$pkg" ] || exit 1
            echo "package:/data/app/$pkg-$step/base.apk" > "$pkg"
            echo "install $pkg" >> log
            echo Success ;;
        path) cat "$2" ;;
        uninstall)
            echo "uninstall $2 $(cat "$2")" >> log
            unlink "$2"
            echo Success ;;
        *) exit 1 ;;
    esac
}
sha256sum() {
    case "$1" in
        /data/app/app.openhikes.baselineprofile-*) echo "$test_digest" ;;
        /data/app/app.openhikes-*) echo "$app_digest" ;;
        *) exit 1 ;;
    esac
}
'''


class FakeTransport:
    def __init__(self, directory):
        self.target = directory
        self.commands = []
        self.before = lambda step: None
        self.devices = "A device product:fake transport_id:5"
        self.run_shell = subprocess.run

    def run(self, args, **kwargs):
        self.before(len(self.commands))
        self.commands.append(args)
        if args[1:] == ["devices", "-l"]:
            return subprocess.CompletedProcess(args, 0, "List of devices attached\n" + self.devices)
        if args[1:3] != ["-t", "5"]:
            raise AssertionError(args)
        if args[3:] == ["get-serialno"]:
            return subprocess.CompletedProcess(args, 0, "A")
        if args[3] != "shell":
            raise AssertionError(args)
        command = args[-1]
        if command.startswith("mktemp"):
            (self.target / "marker").mkdir()
            return subprocess.CompletedProcess(args, 0, "/data/local/tmp/openhikes.123456")
        command = command.replace("/data/local/tmp/openhikes.123456", "marker")
        env = dict(step=str(len(self.commands)), app_digest=hashlib.sha256(compare.APP.encode()).hexdigest(),
                   test_digest=hashlib.sha256(compare.TESTS.encode()).hexdigest())
        return self.run_shell(["/bin/sh", "-c", SHELL + command], cwd=self.target, env=env, **kwargs)


class ComparisonDeviceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.apk = self.root / "app.apk"
        self.apk.write_text(compare.APP)
        self.runner = self.root / "tests.apk"
        self.runner.write_text(compare.TESTS)
        self.transport = FakeTransport(self.root)
        for replacement in (patch.object(compare.subprocess, "run", self.transport.run),
                            patch.dict(os.environ, ANDROID_SERIAL="")):
            replacement.start()
            self.addCleanup(replacement.stop)

    def exercise(self, serial=None):
        device = compare.Device(serial)
        with device.session():
            device.require_absent(compare.APP, compare.TESTS)
            with device.installed(compare.TESTS, self.runner):
                for _ in range(2):
                    with device.installed(compare.APP, self.apk):
                        device.shell("echo instrument >> log")

    def test_only_successful_installs_are_removed(self):
        self.exercise()
        events = (self.root / "log").read_text().splitlines()
        self.assertEqual(["install", "install", "instrument", "uninstall", "install", "instrument",
                          "uninstall", "uninstall"], [event.split()[0] for event in events])
        self.assertFalse((self.root / compare.APP).exists())
        self.assertFalse((self.root / compare.TESTS).exists())

    def test_unverified_apk_is_never_claimed(self):
        self.apk.write_text(compare.APP + "\n")
        with self.assertRaisesRegex(SystemExit, "Installed APK differs"):
            self.exercise()
        self.assertTrue((self.root / compare.APP).exists())
        self.assertFalse((self.root / compare.TESTS).exists())
        self.assertNotIn("instrument", (self.root / "log").read_text())

    def test_interrupted_instrumentation_removes_our_two_installs(self):
        device = compare.Device(None)
        with self.assertRaises(KeyboardInterrupt), device.session():
            with device.installed(compare.TESTS, self.runner):
                with patch.object(device, "instrument", side_effect=KeyboardInterrupt):
                    device.measure(self.apk)
        self.assertFalse((self.root / compare.APP).exists())
        self.assertFalse((self.root / compare.TESTS).exists())

    def test_selection_must_be_unambiguous(self):
        self.transport.devices += "\nB device transport_id:6"
        with self.assertRaises(SystemExit):
            self.exercise()
        self.exercise("A")

    def test_existing_package_or_retained_data_stops_before_build(self):
        for package in (compare.APP, compare.TESTS):
            (self.root / package).write_text("foreign")
            with self.assertRaises(SystemExit):
                self.exercise()
            self.assertFalse((self.root / "log").exists())
            (self.root / package).unlink()

    def test_reused_transport_or_new_install_at_every_command_boundary(self):
        self.exercise()
        steps = len(self.transport.commands)
        for change in ("swap", compare.APP, compare.TESTS):
            for boundary in range(3, steps):
                with self.subTest(change=change, boundary=boundary):
                    target = self.root / f"{change}-{boundary}"
                    target.mkdir()
                    self.transport.target = target
                    self.transport.commands.clear()

                    def interrupt(step):
                        if step == boundary:
                            if change == "swap":
                                self.transport.target = target / "replacement"
                                self.transport.target.mkdir()
                            else:
                                (target / change).write_text("foreign")

                    self.transport.before = interrupt
                    try:
                        self.exercise()
                    except SystemExit:
                        pass
                    else:
                        # Installing a package after its last cleanup needs no intervention.
                        self.assertNotEqual(change, "swap")
                        self.assertFalse(any(args[-1].endswith(f"pm uninstall {change}")
                                             for args in self.transport.commands[boundary:]))
                    if change == "swap":
                        self.assertFalse(list(self.transport.target.iterdir()))
                    else:
                        self.assertEqual("foreign", (target / change).read_text())
