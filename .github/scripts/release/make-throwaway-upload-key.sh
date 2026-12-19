#!/usr/bin/env bash
# Makes a throwaway upload key in the given directory, for a dry run of the release: the bundles go
# through the same signing as a release, with a key no one keeps. Google Play would take a bundle
# signed with it as the app's upload key, so nothing signed with it is ever uploaded.
#
# Prints the OPENHIKES_UPLOAD_* variables build-logic's UploadSigning reads, and the key's SHA-256
# certificate fingerprint as EXPECTED_UPLOAD_CERT_SHA256 for check_bundles.py. On GitHub Actions
# they go to $GITHUB_ENV for the job's later steps; elsewhere they print as `export` lines to eval.
set -euo pipefail

directory=${1:?usage: make-throwaway-upload-key.sh <directory>}
mkdir -p "$directory"
keystore="$directory/throwaway-upload.p12"
alias_name=throwaway-upload
rm -f "$keystore"

THROWAWAY_STORE_PASSWORD=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
export THROWAWAY_STORE_PASSWORD
keytool -genkeypair -keystore "$keystore" -storetype PKCS12 -storepass:env THROWAWAY_STORE_PASSWORD \
    -alias "$alias_name" -keyalg RSA -keysize 2048 -validity 2 \
    -dname "CN=OpenHikes release dry run, O=Not for Google Play" > /dev/null 2>&1

fingerprint=$(keytool -list -v -keystore "$keystore" -storepass:env THROWAWAY_STORE_PASSWORD -alias "$alias_name" \
    | sed -n 's/^[[:space:]]*SHA256:[[:space:]]*//p' | head -n 1)
if [[ -z "$fingerprint" ]]; then
    echo "::error::keytool printed no SHA-256 fingerprint for the throwaway key."
    exit 1
fi

variables=(
    "OPENHIKES_UPLOAD_STORE_FILE=$keystore"
    "OPENHIKES_UPLOAD_STORE_PASSWORD=$THROWAWAY_STORE_PASSWORD"
    "OPENHIKES_UPLOAD_KEY_ALIAS=$alias_name"
    "EXPECTED_UPLOAD_CERT_SHA256=$fingerprint"
)
if [[ -n "${GITHUB_ENV:-}" ]]; then
    echo "::add-mask::$THROWAWAY_STORE_PASSWORD"
    printf '%s\n' "${variables[@]}" >> "$GITHUB_ENV"
    echo "Throwaway upload key $fingerprint is in the job's environment."
else
    for variable in "${variables[@]}"; do
        printf 'export %q\n' "$variable"
    done
fi
