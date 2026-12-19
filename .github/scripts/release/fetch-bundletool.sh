#!/usr/bin/env bash
# Downloads bundletool, Google's tool for app bundles, into the given directory and checks it against
# the SHA-256 pinned here (the digest GitHub lists for the release asset). Prints the jar's path.
# To move to a newer release, change both lines from https://github.com/google/bundletool/releases.
set -euo pipefail

version=1.18.3
sha256=a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29

directory=${1:?usage: fetch-bundletool.sh <directory>}
mkdir -p "$directory"
jar="$directory/bundletool-all-$version.jar"
if [[ ! -f "$jar" ]]; then
    curl --fail --silent --show-error --location --retry 3 --output "$jar.part" \
        "https://github.com/google/bundletool/releases/download/$version/bundletool-all-$version.jar"
    mv "$jar.part" "$jar"
fi
if command -v sha256sum > /dev/null; then
    actual=$(sha256sum "$jar" | cut -d ' ' -f 1)
else
    actual=$(shasum -a 256 "$jar" | cut -d ' ' -f 1)
fi
if [[ "$actual" != "$sha256" ]]; then
    rm -f "$jar"
    echo "::error::bundletool $version does not match its pinned SHA-256."
    exit 1
fi
echo "$jar"
