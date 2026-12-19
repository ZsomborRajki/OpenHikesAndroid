#!/usr/bin/env bash
# verify's stages share one Gradle daemon unless it is stopped, and what one stage leaves in the
# daemon's heap is heap the next stage's D8, resource merging or R8 does not get. Prints what each
# running daemon still holds after a full collection (the figure to read when a stage dies of
# "Java heap space"), then stops them, so the next stage starts with an empty heap.
# CI only: on a developer's machine this would stop every build they have running.
set -euo pipefail

if [[ "${GITHUB_ACTIONS:-}" != "true" ]]; then
    echo "This stops every Gradle daemon of this user, so it runs on CI only." >&2
    exit 2
fi

for pid in $(pgrep -f 'org\.gradle\.launcher\.daemon\.bootstrap\.GradleDaemon' || true); do
    echo "Gradle daemon ${pid} after a full collection:"
    "${JAVA_HOME}/bin/jcmd" "${pid}" GC.run > /dev/null || true
    "${JAVA_HOME}/bin/jcmd" "${pid}" GC.heap_info || true
done
./gradlew --stop
