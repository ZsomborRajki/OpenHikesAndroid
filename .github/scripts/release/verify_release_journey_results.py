#!/usr/bin/env python3
"""Verifies that `:releasetest` executed the selected minified release journeys and reports results.

    verify_release_journey_results.py --device pixelPhoneApi35 --api 35 --page-size 4KB \
        --revision <sha> --results-dir releasetest/build/outputs/androidTest-results/managedDevice/benchmarkrelease/pixelPhoneApi35 \
        [--setup-status ok|image-unavailable|failed]

Exits non-zero if any required journey class did not execute, was skipped, or failed, or if the
managed-device image was unavailable. Writes a Markdown table to stdout and `$GITHUB_STEP_SUMMARY`.
"""

import argparse
import os
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

REQUIRED_CLASSES = (
    "app.openhikes.releasetest.MinifiedReleaseJourneyTest",
    "app.openhikes.releasetest.MinifiedReleaseNetworkJourneyTest",
)


def summarize_results(results_dir, required_classes=REQUIRED_CLASSES):
    """Parses JUnit XML files under results_dir and verifies all required classes executed."""
    files = sorted(Path(results_dir).glob("TEST-*.xml")) if Path(results_dir).is_dir() else []
    tests = 0
    skipped = 0
    failures = []
    executed_classes = set()

    for path in files:
        for case in ElementTree.parse(path).getroot().iter("testcase"):
            tests += 1
            classname = case.get("classname", "")
            if case.find("skipped") is not None:
                skipped += 1
                continue
            executed_classes.add(classname)
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                text = problem.get("message") or problem.text or ""
                lines = [line.strip() for line in text.splitlines()]
                lines = [line for line in lines if line and not line.startswith("at ")]
                name = f"{classname}.{case.get('name')}"
                failures.append((name, " ".join(lines[:2])[:300] or "failed"))

    executed = tests - skipped
    passed = executed - len(failures)
    missing_classes = [cls for cls in required_classes if cls not in executed_classes]
    return {
        "files": len(files),
        "tests": tests,
        "skipped": skipped,
        "executed": executed,
        "passed": passed,
        "failures": failures,
        "missing_classes": missing_classes,
    }


def build_report(device, api, page_size, revision, summary, setup_status="ok"):
    """Formats a per-device Markdown report and returns (passed: bool, markdown: str)."""
    lines = [f"### Minified release journey on `{device}` (API {api}, {page_size})", ""]
    if setup_status == "image-unavailable":
        lines += [
            "| Device | API | Page size | Revision | Result |",
            "|---|---:|---|---|---|",
            f"| `{device}` | {api} | {page_size} | `{revision[:12]}` | **IMAGE UNAVAILABLE** |",
            "",
            f"The managed-device system image for API {api} (`{device}`) was unavailable in the SDK repository.",
            "Selected release journeys did not run, so this lane fails until verified before promotion:",
            f"- Retry `./gradlew :releasetest:{device}BenchmarkReleaseAndroidTest` once the image is published, or",
            f"- Run an isolated API {api} test device with `-Popenhikes.releasetest.connectedDevices=true` "
            "(never a contributor's personal phone) and record the API, revision, and result before promotion.",
            "",
        ]
        return False, "\n".join(lines)

    if setup_status != "ok":
        lines += [
            "| Device | API | Page size | Revision | Result |",
            "|---|---:|---|---|---|",
            f"| `{device}` | {api} | {page_size} | `{revision[:12]}` | **SETUP FAILED** |",
            "",
            f"Managed-device setup for `{device}` failed before tests could run.",
            "",
        ]
        return False, "\n".join(lines)

    ok = (
        summary["files"] > 0
        and summary["executed"] > 0
        and summary["skipped"] == 0
        and not summary["failures"]
        and not summary["missing_classes"]
    )
    status = "PASSED" if ok else "FAILED"
    lines += [
        "| Device | API | Page size | Revision | Executed | Passed | Failed | Skipped | Result |",
        "|---|---:|---|---|---:|---:|---:|---:|---|",
        f"| `{device}` | {api} | {page_size} | `{revision[:12]}` | "
        f"{summary['executed']} | {summary['passed']} | {len(summary['failures'])} | {summary['skipped']} | **{status}** |",
    ]
    if summary["files"] == 0:
        lines += ["", "No managed-device result files were written."]
    if summary["missing_classes"]:
        lines += ["", "Selected journey class(es) did not execute:", ""] + [
            f"- `{cls}`" for cls in summary["missing_classes"]
        ]
    if summary["failures"]:
        lines += ["", "Failed cases:", ""] + [f"- `{name}`: {msg}" for name, msg in summary["failures"]]
    lines.append("")
    return ok, "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--device", required=True)
    parser.add_argument("--api", required=True)
    parser.add_argument("--page-size", required=True)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--results-dir", required=True, type=Path)
    parser.add_argument("--setup-status", choices=("ok", "image-unavailable", "failed"), default="ok")
    args = parser.parse_args()

    summary = summarize_results(args.results_dir)
    ok, markdown = build_report(
        device=args.device,
        api=args.api,
        page_size=args.page_size,
        revision=args.revision,
        summary=summary,
        setup_status=args.setup_status,
    )
    print(markdown)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write(markdown + "\n")
    if not ok:
        sys.exit(1)


if __name__ == "__main__":
    main()
