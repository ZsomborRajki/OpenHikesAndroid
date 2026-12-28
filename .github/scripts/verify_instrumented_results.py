#!/usr/bin/env python3
"""Check each scheduled Gradle managed-device task against its own JUnit results."""

import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from release.verify_release_journey_results import REQUIRED_CASES, summarize_results


def escape(value, is_property=False):
    value = value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    if is_property:
        value = value.replace(":", "%3A").replace(",", "%2C")
    return value


def report(module, variant, device, required_cases):
    label = f"{module} {variant} on {device}"
    directory = Path(*module.lstrip(":").split(":")) / "build/outputs/androidTest-results/managedDevice"
    lines = [f"### `{label}`", ""]
    problems = []
    try:
        results = summarize_results(directory / variant / device, required_cases)
    except (ET.ParseError, OSError) as exc:
        problems.append((label, f"Could not read managed-device results: {exc}"))
    else:
        print(
            f"{label}: result files={results['files']} tests={results['tests']} skipped={results['skipped']} "
            f"executed={results['executed']} passed={results['passed']} failed={len(results['failures'])}"
        )
        lines += [
            "| Executed | Passed | Failed | Skipped |",
            "|---:|---:|---:|---:|",
            f"| {results['executed']} | {results['passed']} | {len(results['failures'])} | {results['skipped']} |",
            "",
        ]
        if not results["files"]:
            problems.append((label, "No managed-device result files were written."))
        elif not results["tests"]:
            problems.append((label, "Result files contained no test cases."))
        elif not results["executed"]:
            problems.append((label, "All tests were skipped."))
        for case in results["missing_cases"]:
            problems.append((case, "Required release journey did not execute."))
        problems.extend(results["failures"])

    for name, message in problems:
        title = label if name == label else f"{label}: {name}"
        print(f"::error title={escape(title, True)}::{escape(message)}")
        lines.append(f"- `{name}`: {message}")
    return not problems, "\n".join(lines)


def main():
    device = os.environ["DEVICE"]
    modules = os.environ.get("TEST_MODULES", "").split()
    runs = [(module, "debug", ()) for module in modules]
    if os.environ["RELEASE_JOURNEY"] == "true":
        runs.append((":releasetest", "benchmarkrelease", REQUIRED_CASES))

    summaries = []
    if not modules:
        message = f"No instrumented test modules were scheduled on `{device}`."
        print(f"::error::{escape(message)}")
        summaries.append(message)
    passed = bool(modules)
    for module, variant, required_cases in runs:
        ok, markdown = report(module, variant, device, required_cases)
        summaries.append(markdown)
        passed = passed and ok

    summary = "\n\n".join(summaries)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
        print(summary, file=handle)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
