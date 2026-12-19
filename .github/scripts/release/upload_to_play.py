#!/usr/bin/env python3
"""Uploads the phone's and watch's bundles to Google Play's internal testing, in one edit.

    PLAY_ACCESS_TOKEN=... upload_to_play.py --versions build/release/versions.json

Calls the Google Play Developer API (androidpublisher v3) directly, with the access token
google-github-actions/auth minted for the Play service account through Workload Identity
Federation. One edit carries everything, so testers get both apps or neither:

1. open an edit;
2. upload each bundle, and the R8 mapping beside it, so Play deobfuscates the build's crashes;
3. check each track holds nothing newer, so a re-run of an older release cannot roll testers back;
4. release each bundle to its track, complete: the phone to internal testing (`qa`), the watch to
   the Wear OS form factor's internal testing (`wear:qa`)
   (https://developers.google.com/android-publisher/tracks#ff-track-name);
5. commit.

Any failure deletes the edit, so nothing it uploaded is published. Nothing here prints the token.
PLAY_API_ROOT points it at another server, for tests only.
"""

import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

PACKAGE = "app.openhikes"
DEFAULT_ROOT = "https://androidpublisher.googleapis.com"
UPLOAD_TIMEOUT_SECONDS = 600
CALL_TIMEOUT_SECONDS = 120


class PlayError(Exception):
    def __init__(self, message, status=None):
        super().__init__(message)
        self.status = status


class Play:
    def __init__(self, root, token, package):
        self.root = root.rstrip("/")
        self.token = token
        self.package = package

    def _request(self, method, path, body=None, upload=None, timeout=CALL_TIMEOUT_SECONDS):
        prefix = "/upload/androidpublisher/v3" if upload else "/androidpublisher/v3"
        url = f"{self.root}{prefix}/applications/{self.package}{path}"
        headers = {"Authorization": f"Bearer {self.token}"}
        data = None
        handle = None
        if upload is not None:
            url += ("&" if "?" in url else "?") + "uploadType=media"
            headers["Content-Type"] = "application/octet-stream"
            headers["Content-Length"] = str(upload.stat().st_size)
            handle = open(upload, "rb")
            data = handle
        elif body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body).encode()
        request = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                payload = response.read()
        except urllib.error.HTTPError as error:
            detail = error.read().decode(errors="replace")[:2000]
            raise PlayError(f"{method} {path} answered {error.code}: {detail}", error.code) from None
        except urllib.error.URLError as error:
            raise PlayError(f"{method} {path} did not reach Play: {error.reason}") from None
        finally:
            if handle is not None:
                handle.close()
        return json.loads(payload) if payload.strip() else {}

    def open_edit(self):
        return self._request("POST", "/edits", body={})["id"]

    def upload_bundle(self, edit, bundle):
        return int(self._request("POST", f"/edits/{edit}/bundles", upload=bundle, timeout=UPLOAD_TIMEOUT_SECONDS)["versionCode"])

    def upload_mapping(self, edit, version_code, mapping):
        self._request(
            "POST",
            f"/edits/{edit}/apks/{version_code}/deobfuscationFiles/proguard",
            upload=mapping,
            timeout=UPLOAD_TIMEOUT_SECONDS,
        )

    def track(self, edit, track):
        return self._request("GET", f"/edits/{edit}/tracks/{urllib.parse.quote(track, safe='')}")

    def release(self, edit, track, name, version_code):
        self._request(
            "PUT",
            f"/edits/{edit}/tracks/{urllib.parse.quote(track, safe='')}",
            body={
                "track": track,
                "releases": [{"name": name, "versionCodes": [str(version_code)], "status": "completed"}],
            },
        )

    def commit(self, edit):
        self._request("POST", f"/edits/{edit}:commit")

    def delete(self, edit):
        self._request("DELETE", f"/edits/{edit}")


def highest_version_code(track):
    codes = [int(code) for release in track.get("releases", []) for code in release.get("versionCodes", [])]
    return max(codes, default=0)


def publish(play, name, artifacts):
    """Uploads and releases [(label, track, bundle, mapping, expected code)], all or nothing."""
    edit = play.open_edit()
    try:
        for label, _, bundle, mapping, expected in artifacts:
            uploaded = play.upload_bundle(edit, bundle)
            if uploaded != expected:
                raise PlayError(f"Play read version code {uploaded} from the {label}'s bundle, not {expected}.")
            play.upload_mapping(edit, uploaded, mapping)
            print(f"Uploaded the {label}'s bundle ({uploaded}) and its R8 mapping.")
        for label, track, _, _, expected in artifacts:
            try:
                current = play.track(edit, track)
            except PlayError as error:
                if error.status != 404:
                    raise
                raise PlayError(
                    f"Play has no track {track} for the {label}. For the watch, add the Wear OS form factor with a "
                    "dedicated release track in Play Console first (docs/releasing.md)."
                ) from None
            newest = highest_version_code(current)
            if newest >= expected:
                raise PlayError(
                    f"Track {track} already holds version code {newest}, not below this run's {expected}: a re-run of "
                    "an older release would roll testers back. Push a new tag instead."
                )
            play.release(edit, track, name, expected)
            print(f"Released the {label}'s {expected} to {track}.")
        play.commit(edit)
    except BaseException:
        try:
            play.delete(edit)
            print("Deleted the edit; nothing from this run was published.", file=sys.stderr)
        except PlayError as error:
            print(
                f"Could not delete the edit ({error}). It publishes nothing uncommitted, and the next run's edit "
                "replaces it.",
                file=sys.stderr,
            )
        raise
    print(f"Committed: {name} is on internal testing for phones and watches.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--versions", required=True, type=Path)
    parser.add_argument("--phone-bundle", type=Path, default=Path("app/build/outputs/bundle/release/app-release.aab"))
    parser.add_argument("--phone-mapping", type=Path, default=Path("app/build/outputs/mapping/release/mapping.txt"))
    parser.add_argument("--watch-bundle", type=Path, default=Path("wear/build/outputs/bundle/release/wear-release.aab"))
    parser.add_argument("--watch-mapping", type=Path, default=Path("wear/build/outputs/mapping/release/mapping.txt"))
    parser.add_argument("--phone-track", default="qa")
    parser.add_argument("--watch-track", default="wear:qa")
    arguments = parser.parse_args()

    token = os.environ.get("PLAY_ACCESS_TOKEN", "")
    if not token:
        print("::error::PLAY_ACCESS_TOKEN is not set.", file=sys.stderr)
        sys.exit(1)
    versions = json.loads(arguments.versions.read_text())
    for path in (arguments.phone_bundle, arguments.phone_mapping, arguments.watch_bundle, arguments.watch_mapping):
        if not path.is_file():
            print(f"::error::{path} does not exist.", file=sys.stderr)
            sys.exit(1)

    play = Play(os.environ.get("PLAY_API_ROOT", DEFAULT_ROOT), token, PACKAGE)
    try:
        publish(
            play,
            versions["versionName"],
            [
                ("phone", arguments.phone_track, arguments.phone_bundle, arguments.phone_mapping, versions["phoneVersionCode"]),
                ("watch", arguments.watch_track, arguments.watch_bundle, arguments.watch_mapping, versions["watchVersionCode"]),
            ],
        )
    except PlayError as error:
        print(f"::error::{error}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
