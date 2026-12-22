#!/usr/bin/env bash
# The minified release journey (:releasetest) runs on Gradle Managed Devices only: on a phone
# plugged in for connectedCheck it would install the app under its release ID, replace GPS for
# every app, and leave the radios off. Checks, by dry run, that the connected-device anchors no
# longer reach it, and that asking for its connected run by name fails before anything builds.
set -euo pipefail

anchors=$(./gradlew -m connectedCheck connectedAndroidTest -q)
if grep -E 'BenchmarkRelease|NonMinifiedRelease' <<< "$anchors"; then
    echo "::error::connectedCheck or connectedAndroidTest reaches the release journey or the Baseline Profile module (above)."
    exit 1
fi

if direct=$(./gradlew -m :releasetest:connectedBenchmarkReleaseAndroidTest -q 2>&1); then
    echo "::error:::releasetest:connectedBenchmarkReleaseAndroidTest ran without the opt-in property."
    exit 1
fi
if ! grep -q 'runs on Gradle Managed Devices only' <<< "$direct"; then
    echo "$direct"
    echo "::error:::releasetest:connectedBenchmarkReleaseAndroidTest failed for another reason (above)."
    exit 1
fi
echo "The minified release journey stays off connected devices."
