#!/usr/bin/env bash
# Builds one app's signed release bundle for Google Play, from the repository root:
#
#   build-bundle.sh app|wear [extra Gradle arguments]
#
# It is the only Gradle run in its workflow step, so the phone's run is `:app:bundleRelease` on its
# own, as the map keys require (app/build.gradle.kts), and the watch's never sees them.
#
# - RELEASE_TAG and RELEASE_RUN_NUMBER name the version (build-logic's ReleaseVersions).
# - The upload key comes from the release's GitHub secrets UPLOAD_KEYSTORE_BASE64 (the keystore file, base64),
#   UPLOAD_KEYSTORE_PASSWORD and the optional UPLOAD_KEY_PASSWORD, and the variable UPLOAD_KEY_ALIAS (an
#   alias is no secret, and a secret's value is masked wherever it appears in the log): the keystore is
#   written to a temporary file that is deleted when this script ends. Without UPLOAD_KEYSTORE_BASE64, the
#   OPENHIKES_UPLOAD_* variables must already be set, as make-throwaway-upload-key.sh sets them for a dry run.
# - The phone's bundle also needs STADIA_API_KEY and THUNDERFOREST_API_KEY in the environment.
#
# Gradle runs without a daemon and with Kotlin compiling in its process, so no process holding the
# secrets outlives the step, and without the build cache, so no output carrying them is stored.
# It also runs without the variables a GitHub Actions step asks for an OIDC token with, so no
# Gradle plugin or tool uses the release job's `id-token: write` unasked. That is no boundary: a
# process in the step can still read them from its parent (docs/releasing.md).
set -euo pipefail

module=${1:-}
case "$module" in
    app | wear) ;;
    *)
        echo "::error::usage: build-bundle.sh app|wear [extra Gradle arguments]"
        exit 1
        ;;
esac
shift

if [[ -n "${UPLOAD_KEYSTORE_BASE64:-}" ]]; then
    keystore=$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/upload-key-XXXXXX")
    trap 'rm -f "$keystore"' EXIT
    base64 --decode > "$keystore" <<< "$UPLOAD_KEYSTORE_BASE64"
    export OPENHIKES_UPLOAD_STORE_FILE="$keystore"
    export OPENHIKES_UPLOAD_STORE_PASSWORD="${UPLOAD_KEYSTORE_PASSWORD:-}"
    export OPENHIKES_UPLOAD_KEY_ALIAS="${UPLOAD_KEY_ALIAS:-}"
    export OPENHIKES_UPLOAD_KEY_PASSWORD="${UPLOAD_KEY_PASSWORD:-}"
fi
for name in OPENHIKES_UPLOAD_STORE_FILE OPENHIKES_UPLOAD_STORE_PASSWORD OPENHIKES_UPLOAD_KEY_ALIAS; do
    if [[ -z "${!name:-}" ]]; then
        echo "::error::No upload key: $name is not set. A release bundle is always signed (docs/releasing.md)."
        exit 1
    fi
done

env -u ACTIONS_ID_TOKEN_REQUEST_URL -u ACTIONS_ID_TOKEN_REQUEST_TOKEN \
    ./gradlew --no-daemon --no-build-cache -Pkotlin.compiler.execution.strategy=in-process \
        "-Popenhikes.release.tag=${RELEASE_TAG:?}" "-Popenhikes.release.runNumber=${RELEASE_RUN_NUMBER:?}" \
        ":$module:bundleRelease" "$@"
