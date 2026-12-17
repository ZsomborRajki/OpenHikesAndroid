#!/usr/bin/env bash
# Runs a command and, when it takes longer than it ever should, prints what every Gradle test JVM
# is doing and ends those JVMs, so the build fails with a report instead of running into the job's
# timeout, which leaves neither a thread dump nor the test reports.
#
# Usage: run-with-hang-dump.sh <seconds> <command...>
set -uo pipefail

limit_seconds="$1"
shift
test_jvm_pattern="${TEST_JVM_PATTERN:-Gradle Test Executor}"

watch_for_hang() {
    sleep "$limit_seconds"
    for round in 1 2; do
        for pid in $(pgrep -f "$test_jvm_pattern"); do
            echo "::group::Thread dump $round of test JVM $pid after ${limit_seconds}s"
            ps -o pid=,etime=,time= -p "$pid"
            # jstack waits for the JVM to reach a safepoint, which a busy loop can keep it from.
            timeout 60 jstack -l "$pid" || echo "No thread dump from $pid"
            echo "::endgroup::"
        done
        sleep 10
    done
    for pid in $(pgrep -f "$test_jvm_pattern"); do
        echo "::error::Test JVM $pid was still running after ${limit_seconds}s; see its thread dumps above"
        kill -9 "$pid"
    done
}

watch_for_hang &
watcher=$!

"$@"
status=$?

# The watcher goes first: ending its sleep alone would let it carry on to the dumps. What it was
# running goes too, since a leftover sleep would hold the step's output open.
children=$(pgrep -P "$watcher")
kill "$watcher" 2>/dev/null
for child in $children; do kill "$child" 2>/dev/null; done
exit "$status"
