#!/usr/bin/env python3
"""Measures what the app's Baseline Profile gains, on one connected device.

    python3 baselineprofile/compare.py [--serial SERIAL] [--rounds 10]

Builds benchmarkRelease twice, without the profile of app/src/release/generated/baselineProfiles and
with it (the libraries' own rules are in both), then runs FirstMinutesBenchmark on the two by turns:
each round installs both afresh, and every other round starts with the other one, so a device that
warms up or a computer that gets busy touches both alike. Prints each round with this computer's load
(an emulator shares its processors), then the median and spread of every run of each build.

It uses dedicated package IDs and stops if OpenHikes is already installed. It turns the radios off
and replaces GPS while it runs, puts both back, and removes the comparison packages at the end.
"""
import argparse
from contextlib import contextmanager, ExitStack
import hashlib
import json
import math
import os
import pathlib
import re
import secrets
import shlex
import shutil
import statistics
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
BUILDS = ROOT / "build" / "baseline-profile-comparison"
APP = "app.openhikes"
TESTS = "app.openhikes.baselineprofile"
RUNNER_OUTPUT = "baselineprofile/build/outputs/apk/benchmarkRelease/baselineprofile-benchmarkRelease.apk"
TESTS_APK = BUILDS / "runner.apk"
APP_APK = "app/build/outputs/apk/benchmarkRelease/app-benchmarkRelease.apk"
WITHOUT, WITH = "without the profile", "with the profile"
APKS = {WITHOUT: BUILDS / "without-profile.apk", WITH: BUILDS / "with-profile.apk"}


def digest(source):
    checksum = hashlib.sha256()
    for chunk in iter(lambda: source.read(1024 * 1024), b""):
        checksum.update(chunk)
    return checksum.hexdigest()


def record_build(token, major):
    hashes = {}
    for apk in [*APKS.values(), TESTS_APK]:
        with apk.open("rb") as source:
            hashes[apk.name] = digest(source)
    (BUILDS / "apks.json").write_text(json.dumps({"token": token, "major": major, "hashes": hashes}))


def build():
    BUILDS.mkdir(parents=True, exist_ok=True)
    # The upper 31 bits of Android's long version code are zero for every
    # release. Reserve a random nonzero value for this comparison alone.
    major = secrets.randbelow(2**31 - 1) + 1
    token = secrets.token_hex(16)
    gradlew = [str(ROOT / "gradlew"), f"-Popenhikes.comparisonId={token}", f"-Popenhikes.comparisonMajor={major}"]
    subprocess.run([*gradlew, ":app:assembleBenchmarkRelease", "-Popenhikes.withoutBaselineProfile"],
                   cwd=ROOT, check=True)
    shutil.copy(ROOT / APP_APK, APKS[WITHOUT])
    subprocess.run([*gradlew, ":app:assembleBenchmarkRelease", ":baselineprofile:assembleBenchmarkRelease"],
                   cwd=ROOT, check=True)
    shutil.copy(ROOT / APP_APK, APKS[WITH])
    shutil.copy(ROOT / RUNNER_OUTPUT, TESTS_APK)
    record_build(token, major)


class Device:
    def __init__(self, serial):
        sdk = os.environ.get("ANDROID_HOME")
        adb = str(pathlib.Path(sdk, "platform-tools", "adb")) if sdk else "adb"
        serial = serial or os.environ.get("ANDROID_SERIAL")
        self.adb = [adb]
        devices = [line.split() for line in self.run("devices", "-l").splitlines()[1:] if line.strip()]
        matches = [row for row in devices if not serial or row[0] == serial]
        if len(matches) != 1 or matches[0][1:2] != ["device"]:
            sys.exit("Select one connected, authorized device with --serial.")
        transport = [field.split(":")[1] for field in matches[0] if re.fullmatch(r"transport_id:[0-9]+", field)]
        if len(transport) != 1:
            sys.exit("adb did not identify a unique transport.")
        # A reconnection, even with the same serial, gets a different transport.
        self.adb += ["-t", transport[0]]
        self.serial = matches[0][0]
        if self.run("get-serialno") != self.serial:
            sys.exit("The selected device changed.")
        self.installs = {}

    def select_build(self):
        try:
            record = json.loads((BUILDS / "apks.json").read_text())
            token, major, hashes = record["token"], record["major"], record["hashes"]
            if not re.fullmatch("[0-9a-f]{32}", token) or type(major) is not int or not 0 < major < 2**31:
                raise ValueError
            for apk in [*APKS.values(), TESTS_APK]:
                with apk.open("rb") as source:
                    if hashes[apk.name] != digest(source):
                        raise ValueError
        except (OSError, ValueError, KeyError, TypeError):
            sys.exit("Missing or mismatched comparison APKs. Run again without --no-build.")
        self.app = f"{APP}.comparison{token}"
        self.tests = f"{self.app}.baselineprofile"
        self.major = major
        self.hashes = hashes
        self.require_absent(APP, TESTS, self.app, self.tests)

    def run(self, *args, stdin=None):
        done = subprocess.run(self.adb + list(args), capture_output=True, text=True, stdin=stdin)
        if done.returncode:
            sys.exit(f"adb {' '.join(args)}: {done.stdout}{done.stderr}")
        return done.stdout.strip()

    @contextmanager
    def session(self):
        # Even a restarted adb server can reuse a transport ID. Require this run's
        # directory in the same remote shell as each action.
        marker = self.run("shell", "mktemp -d /data/local/tmp/openhikes.XXXXXXXXXXXX")
        if not re.fullmatch(r"/data/local/tmp/openhikes\.[A-Za-z0-9]+", marker):
            sys.exit("Could not mark the selected device.")
        self.marker = marker
        try:
            if self.run("get-serialno") != self.serial:
                sys.exit("The selected device changed.")
            self.is_emulator = self.shell("getprop ro.boot.qemu") == "1"
            self.require_absent(APP, TESTS)
            yield
        finally:
            self.shell(f"rmdir {marker}")

    def device_shell(self, command, stdin=None):
        return self.run("shell", "-T", f"[ -d {self.marker} ] || exit 1; {command}", stdin=stdin)

    def shell(self, command, stdin=None):
        guards = []
        # Android assigns a new randomized APK path on each install, including
        # an update with the very same APK. Never act on its replacement.
        for package, path in self.installs.items():
            guards.append(f'[ "$(pm path {package} </dev/null)" = {shlex.quote(path)} ] || exit 1')
        return self.device_shell("; ".join([*guards, command]), stdin=stdin)

    def require_absent(self, *packages):
        # Include retained data and packages installed for other users.
        for line in self.shell(f"pm list packages -u {APP}").splitlines():
            if not line.startswith("package:"):
                sys.exit(f"Unexpected package listing: {line}")
            if line[8:] in packages:
                sys.exit(f"{line[8:]} already exists. Use a device without OpenHikes or its data.")

    @contextmanager
    def installed(self, package, apk):
        # -R closes the race between the check and Android accepting the install.
        # Stream the APK and capture its path in that same device shell.
        if package not in (self.app, self.tests):
            sys.exit("Refusing to manage a package outside this comparison.")
        flags = "-R -t" if package == self.tests else "-R"
        with apk.open("rb") as source:
            checksum = digest(source)
            if self.hashes.get(apk.name) != checksum:
                sys.exit("Comparison APK changed during measurement.")
            source.seek(0)
            self.require_absent(APP, TESTS, package)
            size = os.fstat(source.fileno()).st_size
            reply = self.shell(f"pm install {flags} -S {size} && installed=$(pm path {package}) && "
                               'echo "$installed" && sha256sum "${installed#package:}"', stdin=source)
        lines = reply.splitlines()
        if len(lines) != 3 or lines[0] != "Success" or not lines[1].startswith("package:/"):
            sys.exit(f"Could not verify installation of {package}: {reply}")
        path = lines[1]
        if lines[2].split()[:1] != [checksum]:
            sys.exit(f"Installed APK differs from {apk}.")
        listing = self.shell(f"pm list packages --show-versioncode {package}")
        codes = re.findall(rf"^package:{re.escape(package)} versionCode:([0-9]+)$", listing, re.MULTILINE)
        if len(codes) != 1 or int(codes[0]) >> 32 != self.major:
            sys.exit(f"Could not verify the comparison version of {package}.")
        self.installs[package] = path
        try:
            yield
        finally:
            # Check this package independently so a lost app never prevents
            # cleanup of our own test runner (or vice versa).
            del self.installs[package]
            # A replacement can land after pm path. Package Manager must
            # enforce the version itself, even within a single remote shell.
            guard = f'[ "$(pm path {package} </dev/null)" = {shlex.quote(path)} ]'
            if self.device_shell(f"{guard} && pm uninstall --versionCode {codes[0]} {package}") != "Success":
                sys.exit(f"Could not safely remove {package}.")

    def radio_settings(self):
        # Recovery must still be able to read these if the location service is unavailable.
        reply = self.device_shell(
            'user=$(am get-current-user) && echo "$user" && settings get global airplane_mode_on && '
            'settings get global wifi_on && settings --user "$user" get secure wifi_apm_state')
        match = re.fullmatch(r"([0-9]+)\n([01])\n([0-3])\n(null|0|1)", reply)
        if not match:
            sys.exit("Could not read airplane mode and Wi-Fi.")
        user, airplane, wifi, preference = match.groups()
        return user, airplane == "1", wifi, preference

    def location(self, user):
        value = self.device_shell(f"cmd location is-location-enabled --user {user}")
        if value not in ("true", "false"):
            sys.exit("Could not read location.")
        return value

    def settings(self):
        # Match JourneySettings. Mobile data stays untouched, even on multi-SIM phones.
        radios = self.radio_settings()
        return (*radios, self.location(radios[0]))

    @contextmanager
    def preserve_settings(self):
        before = self.settings()
        user, airplane, wifi, preference, location = before
        try:
            yield
        finally:
            # Run after runner cleanup, even on Ctrl-C. Its own finally might
            # never have run. Only the original device may receive these commands.
            try:
                self.restore_settings(before)
            except (SystemExit, KeyboardInterrupt, OSError):
                print(f"Check {self.serial} manually: user {user}, location {location}, "
                      f"airplane mode {airplane}, wifi_on {wifi}, wifi_apm_state {preference}.", file=sys.stderr)
                raise

    def restore_settings(self, before):
        user, location = before[0], before[-1]
        current = self.radio_settings()
        if current[0] != user:
            # Location belongs to the original user. Do not toggle the new user's radios.
            self.device_shell(f"cmd location set-location-enabled {location} --user {user}")
            sys.exit("Android user changed during profiling.")
        try:
            if self.location(user) != location:
                self.device_shell(f"cmd location set-location-enabled {location} --user {user}")
        finally:
            self.restore_radios(before[:-1], current)
        self.await_settings(lambda: self.settings() == before)

    def restore_radios(self, before, current):
        user, airplane, wifi, preference = before
        _, current_mode, current_wifi, _ = current
        # Restore the learned preference even if a toggle fails, then exit airplane
        # mode last. Android automatically resumes suspended Wi-Fi (3), which is
        # distinct from user-off (0). Wi-Fi outside the airplane policy stays at 1.
        with ExitStack() as cleanup:
            if current_mode != airplane:
                mode = "enable" if airplane else "disable"
                cleanup.callback(self.device_shell, f"cmd connectivity airplane-mode {mode}")
            cleanup.callback(self.restore_wifi_preference, user, preference)
            if current_wifi == "0" and wifi in ("1", "2"):
                self.device_shell("svc wifi enable")
                self.await_settings(lambda: self.radio_settings()[2] in ("1", "2"))
        self.await_settings(lambda: self.radio_settings() == before)

    def restore_wifi_preference(self, user, preference):
        if self.radio_settings()[3] != preference:
            change = ("delete secure wifi_apm_state" if preference == "null"
                      else f"put secure wifi_apm_state {preference}")
            self.device_shell(f"settings --user {user} {change}")

    def await_settings(self, restored):
        deadline = time.monotonic() + 15
        while not restored():
            if time.monotonic() >= deadline:
                sys.exit("Could not restore device settings.")

    def measure(self, apk):
        """One run of both tests on a fresh install of `apk`: every value by metric, or None if it failed."""
        with self.installed(self.app, apk):
            return self.instrument()

    def instrument(self):
        report_path = f"/sdcard/Android/media/{self.tests}/{self.tests}-benchmarkData.json"
        self.shell(f"rm -f {report_path}")
        # Benchmark refuses an emulator, whose times are no phone's, unless told to go on.
        suppress = "-e androidx.benchmark.suppressErrors EMULATOR" if self.is_emulator else ""
        said = self.shell(f"am instrument -w -e class {TESTS}.FirstMinutesBenchmark {suppress} "
                          f"{self.tests}/androidx.test.runner.AndroidJUnitRunner || :")
        if "OK (2 tests)" not in said:
            print(said[-3000:], file=sys.stderr)
            return None
        # A missing file or failed read invalidates this measurement. The transport and
        # ownership checks in shell() must still abort the entire comparison.
        try:
            raw = self.shell(f"cat {report_path} || echo unreadable")
            return measurements(json.loads(raw))
        except (ValueError, KeyError, TypeError, OverflowError, RecursionError) as error:
            print(f"Skipping invalid benchmark report: {error}", file=sys.stderr)
            return None


def measurements(report):
    """Read both instrumented tests before accepting any of their timings."""
    benchmarks = report["benchmarks"]
    if not isinstance(benchmarks, list) or len(benchmarks) != 2:
        raise ValueError("expected both benchmark results")
    values = {}
    seen = set()
    for test in benchmarks:
        name = test["name"]
        if not isinstance(name, str) or not name or name in seen:
            raise ValueError("missing or duplicate benchmark name")
        seen.add(name)
        previous = len(values)
        for group in ("metrics", "sampledMetrics"):
            entries = test[group]
            if not isinstance(entries, dict):
                raise ValueError(f"invalid {group}")
            for metric, result in entries.items():
                if group == "metrics" and not metric.endswith("Ms"):
                    continue  # times only, not the frame count
                runs = result["runs"]
                if not isinstance(runs, list):
                    raise ValueError("expected a list of runs")
                if group == "sampledMetrics":
                    if not all(isinstance(run, list) for run in runs):
                        raise ValueError("expected frame timings for each run")
                    runs = [frame for run in runs for frame in run]
                if not runs or not all(type(value) in (float, int) and math.isfinite(value) for value in runs):
                    raise ValueError("empty or invalid timings")
                values[f"{name} {metric}"] = runs
        if len(values) == previous:
            raise ValueError(f"no timings for {name}")
    return values


def spread(values):
    ordered = statistics.quantiles(values, n=20) if len(values) > 1 else values
    return f"median {statistics.median(values):.1f}, 5%-95% {ordered[0]:.1f}-{ordered[-1]:.1f} (n={len(values)})"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", help="the device, when adb sees more than one")
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--no-build", action="store_true", help=f"use the APKs an earlier run left in {BUILDS}")
    options = parser.parse_args()

    if options.rounds < 1:
        parser.error("--rounds must be positive")

    report = BUILDS / "rounds.json"
    if report.exists():
        report.replace(BUILDS / "rounds.previous.json")
    device = Device(options.serial)
    with device.session():
        if not options.no_build:
            build()
        device.select_build()
        with device.preserve_settings(), device.installed(device.tests, TESTS_APK):
            compare(device, options.rounds, report)


def compare(device, count, report):
    rounds = []
    for number in range(1, count + 1):
        order = [WITHOUT, WITH] if number % 2 else [WITH, WITHOUT]
        measured = {}
        for name in order:
            load = os.getloadavg()[0]
            result = device.measure(APKS[name])
            measured[name] = result if result and all(result.values()) else None
            shown = "failed" if measured[name] is None else ", ".join(
                f"{metric} {statistics.median(values):.1f}" for metric, values in measured[name].items())
            print(f"round {number}, {name}, load {load:.0f} to {os.getloadavg()[0]:.0f}: {shown}", flush=True)
        if None in measured.values():
            continue
        metrics = measured[WITH].keys()
        if metrics != measured[WITHOUT].keys() or (rounds and metrics != rounds[0][WITH].keys()):
            print(f"Skipping round {number}: the metrics differ.", file=sys.stderr)
            continue
        rounds.append(measured)
        # Keep the last complete pair readable even if the next write is interrupted.
        pending = report.with_suffix(".tmp")
        pending.write_text(json.dumps(rounds))
        pending.replace(report)

    summary = f"{len(rounds)} of {count} rounds measured both builds"
    if not rounds:
        sys.exit(f"{summary}. No usable comparison.")
    if len(rounds) < count:
        print("Partial comparison. Only complete pairs are included.", file=sys.stderr)
    print(f"\n{summary}, in milliseconds:")
    for metric in rounds[0][WITH]:
        print(metric)
        for name in APKS:
            print(f"  {name}: {spread([value for measured in rounds for value in measured[name][metric]])}")
        gains = [statistics.median(r[WITHOUT][metric]) - statistics.median(r[WITH][metric]) for r in rounds]
        print(f"  faster with the profile in {sum(gain > 0 for gain in gains)} of {len(gains)} rounds, "
              f"by {statistics.median(gains):.1f} in the median round ({min(gains):.1f} to {max(gains):.1f})")


if __name__ == "__main__":
    main()
