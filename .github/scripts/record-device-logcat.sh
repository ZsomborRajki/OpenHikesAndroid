#!/usr/bin/env bash
# Keeps the whole log of every managed device that boots while it runs. The per-test logcat the
# test runner saves ends where a test's process dies, and holds nothing of a run the orchestrator
# lost, so a test that "crashed" leaves no trace of why (a kill by the system, an ANR, a native
# crash). This file has it. A managed device shuts down between Gradle tasks; each boot is appended
# under its own heading.
#
# Runs until it is stopped: start it in the background and end it with `kill`.
#
# Usage: record-device-logcat.sh <file>
set -uo pipefail

out="${1:?usage: record-device-logcat.sh <file>}"
adb="${ANDROID_HOME:?}/platform-tools/adb"
mkdir -p "$(dirname "$out")"

child=
stop() {
    [ -n "$child" ] && kill "$child" 2> /dev/null
    exit 0
}
trap stop TERM INT

while true; do
    "$adb" wait-for-device > /dev/null 2>&1 &
    child=$!
    if ! wait "$child"; then
        # No adb yet, or more than one device: look again shortly without spinning.
        sleep 2
        continue
    fi
    echo "===== device connected $(date -u +%Y-%m-%dT%H:%M:%SZ) =====" >> "$out"
    "$adb" logcat -v threadtime >> "$out" 2>&1 &
    child=$!
    wait "$child" || sleep 2
done
