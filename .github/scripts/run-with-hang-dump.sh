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

# Waits so many seconds for the command, and ends the watcher if the command ends first: that closes
# the pipe this reads from. A sleep would have to be ended from outside, and one that was missed would
# hold the step's output open.
wait_for_command() {
    local deadline=$((SECONDS + $1))
    read -r -t "$1"
    if ((SECONDS < deadline)); then exit; fi
}

watch_for_hang() {
    wait_for_command "$limit_seconds"
    for round in 1 2; do
        for pid in $(pgrep -f "$test_jvm_pattern"); do
            echo "::group::Thread dump $round of test JVM $pid after ${limit_seconds}s"
            ps -o pid=,etime=,time= -p "$pid"
            # jstack waits for the JVM to reach a safepoint, which a busy loop can keep it from.
            timeout 60 jstack -l "$pid" || echo "No thread dump from $pid"
            echo "::endgroup::"
        done
        wait_for_command 10
    done
    for pid in $(pgrep -f "$test_jvm_pattern"); do
        echo "::error::Test JVM $pid was still running after ${limit_seconds}s; see its thread dumps above"
        kill -9 "$pid"
    done
}

exec 3> >(watch_for_hang)
"$@" 3>&-
status=$?
exec 3>&-
exit "$status"
