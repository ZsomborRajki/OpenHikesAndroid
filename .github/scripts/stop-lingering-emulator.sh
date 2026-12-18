#!/usr/bin/env bash
# Makes sure no emulator is running before a managed device boots another. Gradle's emulator can
# outlive its task while it shuts down; a second boot of the same AVD then fails with "Another
# emulator instance is running", and a read-only boot puts two 6 GB guests on the 16 GB runner.
# Waits for it to exit, ends it if it hangs, fails if it cannot be ended, and clears the locks it
# leaves behind. With --drop-snapshots it also drops the AVDs' snapshots.
#
# Usage: stop-lingering-emulator.sh [--drop-snapshots]
set -euo pipefail

emulator_running() {
    pgrep -f qemu-system > /dev/null
}

wait_for_exit() {
    for _ in $(seq 1 "$1"); do
        emulator_running || return 0
        sleep 1
    done
    ! emulator_running
}

if ! wait_for_exit 60; then
    echo "::warning::An emulator was still running after 60 seconds; ending it."
    pkill -9 -f qemu-system || true
    if ! wait_for_exit 15; then
        echo "::error::Could not stop the emulator that is still running:"
        pgrep -af qemu-system || true
        exit 1
    fi
fi

# Managed AVDs live under $XDG_CONFIG_HOME/.android on hosted runners.
while IFS= read -r avd; do
    echo "Clearing the locks of $avd"
    find "$avd" -maxdepth 1 -name '*.lock' -exec rm -rf {} +
    if [ "${1:-}" = "--drop-snapshots" ]; then
        echo "Dropping the snapshots of $avd"
        rm -rf "$avd/snapshots"
    fi
done < <(find "$HOME" -maxdepth 6 -type d -path '*/avd/gradle-managed/*.avd' -prune -print 2>/dev/null)
