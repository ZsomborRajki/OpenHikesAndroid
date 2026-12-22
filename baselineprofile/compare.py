#!/usr/bin/env python3
"""Measures what the app's Baseline Profile gains, on one connected device.

    python3 baselineprofile/compare.py [--serial SERIAL] [--rounds 10]

Builds benchmarkRelease twice, without the profile of app/src/release/generated/baselineProfiles and
with it (the libraries' own rules are in both), then runs FirstMinutesBenchmark on the two by turns:
each round installs both afresh, and every other round starts with the other one, so a device that
warms up or a computer that gets busy touches both alike. Prints each round with this computer's load
(an emulator shares its processors), then the median and spread of every run of each build.

It drives the app under its release ID, so it stops when OpenHikes is already installed on the device,
rather than delete its hikes. It turns the radios off and replaces GPS while it runs, puts both back,
and uninstalls the app at the end.
"""
import argparse
import json
import os
import pathlib
import shutil
import statistics
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
BUILDS = ROOT / "build" / "baseline-profile-comparison"
APP = "app.openhikes"
TESTS = "app.openhikes.baselineprofile"
TESTS_APK = "baselineprofile/build/outputs/apk/benchmarkRelease/baselineprofile-benchmarkRelease.apk"
APP_APK = "app/build/outputs/apk/benchmarkRelease/app-benchmarkRelease.apk"
RESULTS = f"/sdcard/Android/media/{TESTS}"
WITHOUT, WITH = "without the profile", "with the profile"
APKS = {WITHOUT: BUILDS / "without-profile.apk", WITH: BUILDS / "with-profile.apk"}


def build():
    BUILDS.mkdir(parents=True, exist_ok=True)
    gradlew = str(ROOT / "gradlew")
    subprocess.run([gradlew, ":app:assembleBenchmarkRelease", "-Popenhikes.withoutBaselineProfile"],
                   cwd=ROOT, check=True)
    shutil.copy(ROOT / APP_APK, APKS[WITHOUT])
    subprocess.run([gradlew, ":app:assembleBenchmarkRelease", ":baselineprofile:assembleBenchmarkRelease"],
                   cwd=ROOT, check=True)
    shutil.copy(ROOT / APP_APK, APKS[WITH])


class Device:
    def __init__(self, serial):
        sdk = os.environ.get("ANDROID_HOME")
        adb = str(pathlib.Path(sdk, "platform-tools", "adb")) if sdk else "adb"
        self.adb = [adb] + (["-s", serial] if serial else [])
        self.is_emulator = self.shell("getprop ro.boot.qemu") == "1"

    def run(self, *args, check=True):
        done = subprocess.run(self.adb + list(args), capture_output=True, text=True)
        if check and done.returncode:
            sys.exit(f"adb {' '.join(args)}: {done.stdout}{done.stderr}")
        return done.stdout.strip()

    def shell(self, command, check=True):
        return self.run("shell", command, check=check)

    def has(self, package):
        return f"package:{package}" in self.shell(f"pm list packages {package}").splitlines()

    def measure(self, apk):
        """One run of both tests on a fresh install of `apk`: every value by metric, or None if it failed."""
        self.run("uninstall", APP, check=False)
        self.run("install", str(apk))
        self.shell(f"rm -rf {RESULTS}")
        # Benchmark refuses an emulator, whose times are no phone's, unless told to go on.
        suppress = "-e androidx.benchmark.suppressErrors EMULATOR" if self.is_emulator else ""
        said = self.shell(f"am instrument -w -e class {TESTS}.FirstMinutesBenchmark {suppress} "
                          f"{TESTS}/androidx.test.runner.AndroidJUnitRunner", check=False)
        if "OK (2 tests)" not in said:
            print(said[-3000:], file=sys.stderr)
            return None
        report = json.loads(self.shell(f"cat {RESULTS}/{TESTS}-benchmarkData.json"))
        values = {}
        for test in report["benchmarks"]:
            for metric, result in test["metrics"].items():
                if metric.endswith("Ms"):  # times only, not the frame count
                    values[f"{test['name']} {metric}"] = result["runs"]
            for metric, result in test["sampledMetrics"].items():
                values[f"{test['name']} {metric}"] = [frame for run in result["runs"] for frame in run]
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

    device = Device(options.serial)
    if device.has(APP):
        sys.exit(f"{APP} is installed on the device, and measuring would delete its hikes. Uninstall it first.")
    if not options.no_build:
        build()

    rounds = []
    device.run("install", "-r", "-t", str(ROOT / TESTS_APK))
    try:
        for number in range(1, options.rounds + 1):
            order = [WITHOUT, WITH] if number % 2 else [WITH, WITHOUT]
            measured = {}
            for name in order:
                load = os.getloadavg()[0]
                measured[name] = device.measure(APKS[name])
                shown = "failed" if measured[name] is None else ", ".join(
                    f"{metric} {statistics.median(values):.1f}" for metric, values in measured[name].items())
                print(f"round {number}, {name}, load {load:.0f} to {os.getloadavg()[0]:.0f}: {shown}", flush=True)
            if None not in measured.values():
                rounds.append(measured)
                (BUILDS / "rounds.json").write_text(json.dumps(rounds))
    finally:
        device.run("uninstall", APP, check=False)
        device.run("uninstall", TESTS, check=False)

    print(f"\n{len(rounds)} of {options.rounds} rounds measured both builds, in milliseconds:")
    for metric in rounds[0][WITH] if rounds else []:
        print(metric)
        for name in APKS:
            print(f"  {name}: {spread([value for measured in rounds for value in measured[name][metric]])}")
        gains = [statistics.median(r[WITHOUT][metric]) - statistics.median(r[WITH][metric]) for r in rounds]
        print(f"  faster with the profile in {sum(gain > 0 for gain in gains)} of {len(gains)} rounds, "
              f"by {statistics.median(gains):.1f} in the median round ({min(gains):.1f} to {max(gains):.1f})")


if __name__ == "__main__":
    main()
