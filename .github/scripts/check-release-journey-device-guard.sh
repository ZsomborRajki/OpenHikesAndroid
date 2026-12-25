#!/usr/bin/env bash
# The minified release journey (:releasetest) runs on Gradle Managed Devices only: on a phone
# plugged in for connectedCheck it would install the app under its release ID, replace GPS for
# every app, and leave the radios off. Checks, by dry run, that the connected-device anchors no
# longer reach it, and that asking for its connected run by name fails before anything builds.
#
# That the journey is missing from the list proves something only while the list reaches other
# modules' connected runs, such as :app's, and :releasetest's own anchors. So all of those must be
# in it: a dry run that lists nothing, or no longer asks :releasetest at all, fails.
set -euo pipefail

anchors=$(./gradlew -m connectedCheck connectedAndroidTest -q)
missing=0
for task in :app:connectedDebugAndroidTest :releasetest:connectedCheck :releasetest:connectedAndroidTest; do
    if ! grep -Eq "^${task}( |\$)" <<< "$anchors"; then
        echo "::error::The dry run of connectedCheck and connectedAndroidTest does not list ${task}, so it cannot show that they leave the minified release journey out."
        missing=1
    fi
done
if [[ "$missing" -ne 0 ]]; then
    echo "The dry run listed $(grep -c . <<< "$anchors" || true) lines."
    exit 1
fi
if grep -E 'BenchmarkRelease|NonMinifiedRelease' <<< "$anchors"; then
    echo "::error::connectedCheck or connectedAndroidTest reaches the minified release journey or the Baseline Profile module (above)."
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
