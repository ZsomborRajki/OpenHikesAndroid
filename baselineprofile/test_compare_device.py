"""Run with python3 -m unittest discover -s baselineprofile. No adb, Gradle or device."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import compare

TOKEN = "abcd" * 8
APP = f"app.openhikes.comparison{TOKEN}"
TESTS = f"{APP}.baselineprofile"

# Run the real remote guards in a temporary directory. Each package file holds
# the path assigned by this install. An unrelated installer writes "foreign".
SHELL = r'''
getprop() { echo 1; }
am() { [ "$*" = "get-current-user" ] && echo 10; }
settings() {
    case "$*" in
        "get global wifi_on")
            cat wifi_on
            # Wi-Fi reacts to airplane mode later than the global switch.
            if [ -f pending ]; then
                mv pending tracker
                case "$(cat tracker):$(cat wifi_on)" in
                    1:1) if [ "$(cat wifi_apm_state)" = 1 ]; then echo 2; else echo 3; fi > wifi_on ;;
                    0:2|0:3) echo 1 > wifi_on ;;
                esac
            fi ;;
        "get global airplane_mode_on") cat airplane_mode_on ;;
        "--user 10 get secure wifi_apm_state") cat wifi_apm_state ;;
        "--user 10 delete secure wifi_apm_state") echo null > wifi_apm_state ;;
        "--user 10 put secure wifi_apm_state "*) echo "$6" > wifi_apm_state ;;
        *) exit 1 ;;
    esac
}
cmd() {
    case "$*" in
        "location is-location-enabled --user 10") cat location ;;
        "location set-location-enabled "*" --user 10") echo "$3" > location ;;
        "connectivity airplane-mode enable") echo 1 > airplane_mode_on; cp airplane_mode_on pending ;;
        "connectivity airplane-mode disable") echo 0 > airplane_mode_on; cp airplane_mode_on pending ;;
        *) exit 1 ;;
    esac
}
svc() {
    case "$*" in
        "wifi enable")
            if [ "$(cat tracker)" = 1 ]; then
                echo 2 > wifi_on
                echo 1 > wifi_apm_state
            else
                echo 1 > wifi_on
            fi ;;
        "wifi disable")
            echo 0 > wifi_on
            if [ "$(cat tracker)" = 1 ]; then echo 0 > wifi_apm_state; fi ;;
        *) exit 1 ;;
    esac
}
pm() {
    case "$1" in
        list)
            if [ "$3" = "--show-versioncode" ]; then
                echo "package:$4 versionCode:$version"
                return
            fi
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
            # A different install lands after the shell's path check, at the
            # moment Package Manager processes the removal request.
            if [ -f install-release ]; then echo hikes > app.openhikes; fi
            pkg=$2
            if [ "$2" = "--versionCode" ]; then pkg=$4; fi
            if [ -f "replace-$pkg" ]; then
                echo foreign > "$pkg"
                version=$(cat "replace-$pkg")
            fi
            if [ "$2" = "--versionCode" ] && [ "$3" != "$version" ]; then exit 1; fi
            echo "uninstall $pkg $(cat "$pkg")" >> log
            unlink "$pkg"
            echo Success ;;
        *) exit 1 ;;
    esac
}
sha256sum() {
    case "$1" in
        /data/app/app.openhikes.comparison*.baselineprofile-*) echo "$test_digest" ;;
        /data/app/app.openhikes.comparison*-*) echo "$app_digest" ;;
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
        self.version = str((123456 << 32) + 1)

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
        env = dict(version=self.version, step=str(len(self.commands)), app_digest=hashlib.sha256(APP.encode()).hexdigest(),
                   test_digest=hashlib.sha256(TESTS.encode()).hexdigest())
        return self.run_shell(["/bin/sh", "-c", SHELL + command], cwd=self.target, env=env, **kwargs)


class ComparisonDeviceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.apk = self.root / "app.apk"
        self.apk.write_text(APP)
        self.runner = self.root / "tests.apk"
        self.runner.write_text(TESTS)
        self.transport = FakeTransport(self.root)
        cache = patch.multiple(compare, BUILDS=self.root, TESTS_APK=self.runner,
                               APKS={name: self.apk for name in compare.APKS})
        for replacement in (cache, patch.object(compare.subprocess, "run", self.transport.run),
                            patch.dict(os.environ, ANDROID_SERIAL="")):
            replacement.start()
            self.addCleanup(replacement.stop)
        compare.record_build(TOKEN, 123456)

    def exercise(self, serial=None):
        device = compare.Device(serial)
        with device.session():
            device.select_build()
            with device.installed(TESTS, self.runner):
                for _ in range(2):
                    with device.installed(APP, self.apk):
                        device.shell("echo instrument >> log")

    def test_only_successful_installs_are_removed(self):
        self.exercise()
        events = (self.root / "log").read_text().splitlines()
        self.assertEqual(["install", "install", "instrument", "uninstall", "install", "instrument",
                          "uninstall", "uninstall"], [event.split()[0] for event in events])
        self.assertFalse((self.root / APP).exists())
        self.assertFalse((self.root / TESTS).exists())

    def test_release_install_during_uninstall_is_never_targeted(self):
        (self.root / "install-release").touch()
        with self.assertRaises(SystemExit):
            self.exercise()
        self.assertEqual("hikes", (self.root / compare.APP).read_text().strip())
        self.assertFalse(any(args[-1].endswith(" " + compare.APP) and "pm uninstall" in args[-1]
                             for args in self.transport.commands))

    def test_runner_and_report_use_isolated_id_but_test_class_keeps_namespace(self):
        device = compare.Device(None)
        with device.session():
            device.select_build()
            with patch.object(device, "shell", side_effect=["", "OK (2 tests)", '{"benchmarks":[]}']) as shell:
                device.instrument()
            commands = [call.args[0] for call in shell.call_args_list]
            self.assertIn(f"-e class {compare.TESTS}.FirstMinutesBenchmark", commands[1])
            self.assertIn(f"{TESTS}/androidx.test.runner.AndroidJUnitRunner", commands[1])
            self.assertIn(f"/Android/media/{TESTS}/{TESTS}-benchmarkData.json", commands[2])

    def test_replacement_after_path_check_survives_package_manager_uninstall(self):
        for package, version in ((APP, "57"), (TESTS, str(987654 << 32))):
            with self.subTest(package=package):
                trigger = self.root / f"replace-{package}"
                trigger.write_text(version)
                with self.assertRaises(SystemExit):
                    self.exercise()
                self.assertEqual("foreign", (self.root / package).read_text().strip())
                trigger.unlink()
                (self.root / package).unlink()

    def test_no_build_rejects_stale_comparison_apk(self):
        self.runner.write_text("stale")
        with self.assertRaisesRegex(SystemExit, "without --no-build"):
            self.compare_rounds(1)
        self.assertFalse((self.root / "log").exists())

    def test_release_version_never_qualifies_for_cleanup(self):
        self.transport.version = "57"
        with self.assertRaisesRegex(SystemExit, "comparison version"):
            self.exercise()
        self.assertTrue((self.root / TESTS).exists())
        self.assertNotIn("uninstall", (self.root / "log").read_text())

    def test_unverified_apk_is_never_claimed(self):
        self.apk.write_text(APP + "\n")
        compare.record_build(TOKEN, 123456)
        with self.assertRaisesRegex(SystemExit, "Installed APK differs"):
            self.exercise()
        self.assertTrue((self.root / APP).exists())
        self.assertFalse((self.root / TESTS).exists())
        self.assertNotIn("instrument", (self.root / "log").read_text())

    def switches(self, airplane, wifi, location, preference="null"):
        for key, value in zip(("airplane_mode_on", "tracker", "wifi_on", "location", "wifi_apm_state"),
                              (airplane, airplane, wifi, location, preference)):
            (self.root / key).write_text(value + "\n")

    def compare_rounds(self, count, *results):
        self.switches("0", "1", "false")
        self.output, self.errors = io.StringIO(), io.StringIO()
        self.report = self.root / "rounds.json"
        self.report.write_text('["previous"]')
        with patch.multiple(compare.sys, argv=["compare.py", "--no-build", "--rounds", str(count)],
                               stdout=self.output, stderr=self.errors), \
                patch.object(compare.os, "getloadavg", return_value=(1, 1, 1)), \
                patch.object(compare.Device, "instrument", side_effect=results):
            compare.main()

    def test_nonpositive_rounds_rejected_before_device_or_report_changes(self):
        for count in (0, -1):
            with self.assertRaises(SystemExit) as error:
                self.compare_rounds(count)
            self.assertEqual(2, error.exception.code)
            self.assertEqual([], self.transport.commands)
            self.assertEqual(["previous"], json.loads(self.report.read_text()))

    def test_no_complete_pair_fails_and_separates_previous_results(self):
        with self.assertRaisesRegex(SystemExit, "0 of 1"):
            self.compare_rounds(1, None, None)
        self.assertFalse(self.report.exists())
        self.assertEqual(["previous"], json.loads((self.root / "rounds.previous.json").read_text()))
        for path in (APP, TESTS, "marker"):
            self.assertFalse((self.root / path).exists())

    def test_empty_or_mismatched_metrics_cannot_form_a_pair(self):
        with self.assertRaisesRegex(SystemExit, "0 of 3"):
            self.compare_rounds(3, {}, {}, {"start": []}, {"start": [2]}, {"drag": [1]}, {"start": [2]})
        self.assertFalse(self.report.exists())

    def test_partial_run_warns_and_counts_only_complete_pairs(self):
        slow, fast = {"start": [8]}, {"start": [5]}
        self.compare_rounds(2, slow, None, fast, slow)
        self.assertIn("Partial comparison", self.errors.getvalue())
        self.assertIn("1 of 2 rounds", self.output.getvalue())
        self.assertIn("by 3.0 in the median round", self.output.getvalue())
        self.assertEqual([{compare.WITHOUT: slow, compare.WITH: fast}], json.loads(self.report.read_text()))

    def test_complete_run_keeps_both_orders_paired(self):
        slow, fast = {"start": [8]}, {"start": [5]}
        self.compare_rounds(2, slow, fast, fast, slow)
        self.assertEqual("", self.errors.getvalue())
        self.assertIn("faster with the profile in 2 of 2", self.output.getvalue())
        self.assertEqual([{compare.WITHOUT: slow, compare.WITH: fast}] * 2, json.loads(self.report.read_text()))

    def test_interrupt_keeps_only_current_complete_pairs(self):
        slow, fast = {"start": [8]}, {"start": [5]}
        with self.assertRaises(KeyboardInterrupt):
            self.compare_rounds(1, slow, KeyboardInterrupt)
        self.assertFalse(self.report.exists())
        with self.assertRaises(KeyboardInterrupt):
            self.compare_rounds(2, slow, fast, fast, KeyboardInterrupt)
        self.assertEqual([{compare.WITHOUT: slow, compare.WITH: fast}], json.loads(self.report.read_text()))
        for path in (APP, TESTS, "marker"):
            self.assertFalse((self.root / path).exists())

    def test_interrupted_instrumentation_removes_our_two_installs_and_restores_settings(self):
        self.switches("0", "1", "false")
        device = compare.Device(None)

        def interrupt():
            self.switches("1", "0", "true")
            raise KeyboardInterrupt

        with device.session():
            device.select_build()
            with self.assertRaises(KeyboardInterrupt), device.preserve_settings():
                with device.installed(TESTS, self.runner):
                    with patch.object(device, "instrument", side_effect=interrupt):
                        device.measure(self.apk)
            self.assertEqual(("10", False, "1", "null", "false"), device.settings())
        self.assertFalse((self.root / APP).exists())
        self.assertFalse((self.root / TESTS).exists())

    def test_location_only_recovery_preserves_wifi_disabled_by_airplane_mode(self):
        self.switches("1", "3", "false")
        device = compare.Device(None)
        with device.session(), device.preserve_settings():
            self.switches("1", "3", "true")
        self.assertEqual("false", (self.root / "location").read_text().strip())
        self.assertEqual("3", (self.root / "wifi_on").read_text().strip())

    def test_location_service_failure_does_not_skip_radio_recovery(self):
        for refused in ("is-location-enabled", "set-location-enabled"):
            with self.subTest(refused=refused):
                self.switches("0", "1", "false", "1")
                device = compare.Device(None)
                remote = device.device_shell
                deny = False

                def location_unavailable(command, stdin=None):
                    if deny and f"cmd location {refused}" in command:
                        raise SystemExit("location service refused")
                    return remote(command, stdin=stdin)

                with device.session(), patch.object(device, "device_shell", side_effect=location_unavailable):
                    with self.assertRaisesRegex(SystemExit, "location service refused"), device.preserve_settings():
                        self.switches("1", "0", "true", "0")
                        deny = True
                    deny = False
                    self.assertEqual(("10", False, "1", "1", "true"), device.settings())

    def test_interrupted_setup_restores_wifi_outside_airplane_policy(self):
        self.switches("0", "1", "true")
        device = compare.Device(None)
        with device.session():
            before = device.settings()
            with patch.object(compare.time, "monotonic", side_effect=range(0, 1000, 20)):
                with device.preserve_settings():
                    self.switches("1", "0", "true")
                    (self.root / "tracker").write_text("0\n")
            self.assertEqual(before, device.settings())

    def test_user_change_restores_only_the_original_users_location(self):
        self.switches("0", "1", "false")
        device = compare.Device(None)
        with device.session():
            before = device.settings()
            self.switches("1", "0", "true")
            with patch.object(device, "radio_settings", return_value=("11", True, "0", "null")):
                with self.assertRaisesRegex(SystemExit, "Android user changed"):
                    device.restore_settings(before)
            self.assertEqual(("10", True, "0", "null", "false"), device.settings())

    def test_runner_replacement_does_not_prevent_settings_recovery(self):
        self.switches("1", "3", "false")
        device = compare.Device(None)
        with device.session():
            device.select_build()
            with self.assertRaises(SystemExit), device.preserve_settings():
                with device.installed(TESTS, self.runner):
                    self.switches("0", "1", "true")
                    (self.root / TESTS).write_text("foreign")
            self.assertEqual(("10", True, "3", "null", "false"), device.settings())
        self.assertEqual("foreign", (self.root / TESTS).read_text())

    def test_interruption_restores_override_and_learned_preference(self):
        for mode, wifi, preference in (("0", "1", "1"), ("1", "2", "1"), ("1", "2", "null"), ("1", "2", "0")):
            self.switches(mode, wifi, "true", preference)
            device = compare.Device(None)
            with device.session():
                before = device.settings()
                with self.assertRaises(KeyboardInterrupt), device.preserve_settings():
                    self.switches("1", "0", "true", "0")
                    raise KeyboardInterrupt
                self.assertEqual(before, device.settings())

    def test_suspended_wifi_resumes_without_learning_airplane_mode_override(self):
        self.switches("0", "1", "true")
        device = compare.Device(None)
        with device.session():
            before = device.settings()
            with device.preserve_settings():
                self.switches("1", "3", "true")
            self.assertEqual(before, device.settings())
        self.assertFalse(any("svc wifi" in args[-1] for args in self.transport.commands))

    def test_recovery_never_touches_a_replacement_device(self):
        self.switches("0", "1", "false")
        device = compare.Device(None)
        with self.assertRaises(SystemExit), device.session(), device.preserve_settings():
            self.transport.target = self.root / "replacement"
            self.transport.target.mkdir()
        self.assertFalse(list(self.transport.target.iterdir()))

    def test_unknown_setting_stops_before_instrumentation(self):
        self.switches("1", "null", "true")
        device = compare.Device(None)
        with device.session(), self.assertRaisesRegex(SystemExit, "Could not read"), device.preserve_settings():
            self.fail("instrumentation should not start")

    def test_selection_must_be_unambiguous(self):
        self.transport.devices += "\nB device transport_id:6"
        with self.assertRaises(SystemExit):
            self.exercise()
        self.exercise("A")

    def test_existing_package_or_retained_data_stops_before_build(self):
        for package in (compare.APP, compare.TESTS, APP, TESTS):
            (self.root / package).write_text("foreign")
            with self.assertRaises(SystemExit):
                self.exercise()
            self.assertFalse((self.root / "log").exists())
            (self.root / package).unlink()

    def test_reused_transport_or_new_install_at_every_command_boundary(self):
        self.exercise()
        steps = len(self.transport.commands)
        for change in ("swap", APP, TESTS):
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
                        self.assertFalse(any("pm uninstall" in args[-1] and args[-1].endswith(f" {change}")
                                             for args in self.transport.commands[boundary:]))
                    if change == "swap":
                        self.assertFalse(list(self.transport.target.iterdir()))
                    else:
                        self.assertEqual("foreign", (target / change).read_text())
