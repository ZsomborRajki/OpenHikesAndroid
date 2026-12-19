#!/usr/bin/env bash
# Checks that both release APKs built with no upload key in the environment, the way every local
# and pull-request build runs, came out unsigned: AGP named them *-release-unsigned.apk, wrote no
# signed one, and apksigner finds no signature. It builds nothing: run it after
# `./gradlew :app:assembleRelease :wear:assembleRelease`, as ci.yml's verify job does.
set -euo pipefail

for name in OPENHIKES_UPLOAD_STORE_FILE OPENHIKES_UPLOAD_STORE_PASSWORD OPENHIKES_UPLOAD_KEY_ALIAS \
    OPENHIKES_UPLOAD_KEY_PASSWORD; do
    if [[ -n "${!name:-}" ]]; then
        echo "::error::$name is set, so these release APKs say nothing about a build with no upload key."
        exit 1
    fi
done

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
        echo "::error::$module has no $unsigned: $(ls "$directory" 2>/dev/null | tr '\n' ' ')"
        status=1
        continue
    fi
    if [[ -f "$directory/$module-release.apk" ]]; then
        echo "::error::$module also has a signed $directory/$module-release.apk with no upload key set."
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
