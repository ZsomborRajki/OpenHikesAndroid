#!/usr/bin/env bash
# Builds both release APKs with no upload key in the environment, the way every local and
# pull-request build runs, and checks they come out unsigned: the build succeeds, AGP names them
# *-release-unsigned.apk, and apksigner finds no signature. Extra arguments go to Gradle.
set -euo pipefail

rm -rf app/build/outputs/apk/release wear/build/outputs/apk/release
env -u OPENHIKES_UPLOAD_STORE_FILE -u OPENHIKES_UPLOAD_STORE_PASSWORD \
    -u OPENHIKES_UPLOAD_KEY_ALIAS -u OPENHIKES_UPLOAD_KEY_PASSWORD \
    ./gradlew --no-daemon :app:assembleRelease :wear:assembleRelease "$@"

build_tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
if [[ ! -x "$build_tools/apksigner" ]]; then
    echo "::error::No apksigner under $ANDROID_HOME/build-tools."
    exit 1
fi
status=0
for module in app wear; do
    directory="$module/build/outputs/apk/release"
    unsigned="$directory/$module-release-unsigned.apk"
    if [[ ! -f "$unsigned" ]]; then
        echo "::error::$module built no $unsigned: $(ls "$directory" 2>/dev/null | tr '\n' ' ')"
        status=1
        continue
    fi
    if [[ -f "$directory/$module-release.apk" ]]; then
        echo "::error::$module also wrote a signed $directory/$module-release.apk with no upload key set."
        status=1
    fi
    verdict=$("$build_tools/apksigner" verify "$unsigned" 2>&1 || true)
    if grep -q 'DOES NOT VERIFY' <<< "$verdict"; then
        echo "$unsigned is unsigned: $(grep -m 1 'ERROR' <<< "$verdict")"
    else
        echo "::error::$unsigned carries a signature with no upload key set: $verdict"
        status=1
    fi
done
exit "$status"
