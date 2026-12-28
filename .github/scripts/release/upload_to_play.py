#!/usr/bin/env python3
"""Uploads the phone's and watch's bundles to Google Play's internal testing, in one edit.

    PLAY_ACCESS_TOKEN=... upload_to_play.py --versions build/release/versions.json

Calls the Google Play Developer API (androidpublisher v3) directly, with the access token
google-github-actions/auth minted for the Play service account through Workload Identity
Federation. One edit carries everything, so testers get both apps or neither:

1. open an edit;
2. upload each bundle, and the R8 mapping beside it, so Play deobfuscates the build's crashes;
3. check each track holds nothing newer, so a re-run of an older release cannot roll testers back;
4. release each bundle to its track, using the IDs Play lists for app.openhikes. The phone goes
   to `internal` and the watch to `wear:internal`, as a `completed`
   release, or a `draft` one with --release-status draft (PLAY_RELEASE_STATUS) while Play treats
   the app as a draft;
5. commit, with changesNotSentForReview only when --changes-not-sent-for-review
   (PLAY_CHANGES_NOT_SENT_FOR_REVIEW) asks for it.

Every run ends in one of three plainly reported states:

- **nothing was committed**: every failure before the commit, and a commit Play refused with a 4xx
  answer. The edit is deleted (an uncommitted edit publishes nothing either way), and re-running is
  safe once the cause is fixed.
- **committed**: Play answered the commit, or, when its answer was lost or unclear, the tracks
  read afterwards hold this run's version codes. Re-running would only be refused.
- **unknown**: the commit's answer was lost or unclear (a dropped connection, a timeout, a 5xx, a
  body that is not JSON) and the tracks could not be read either. The message says what to look
  for in Play Console before re-running.

A commit is never sent twice. Every other call is safe to repeat within its edit and is retried
on 429 and 5xx answers and on a lost connection, a few times with a growing pause. Nothing here
prints the token, a request header or a URL beyond the API path.

PLAY_API_ROOT and PLAY_RETRY_BASE_SECONDS are for tests only: another server, and the first pause.
"""

import argparse
import http.client
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

PACKAGE = "app.openhikes"
DEFAULT_ROOT = "https://androidpublisher.googleapis.com"
UPLOAD_TIMEOUT_SECONDS = 300
CALL_TIMEOUT_SECONDS = 120
RETRY_STATUSES = frozenset({429, 500, 502, 503, 504})
ATTEMPTS = 4
LONGEST_PAUSE_SECONDS = 60.0
RELEASE_STATUSES = ("completed", "draft")

NOT_COMMITTED = "not committed"
COMMITTED = "committed"
UNKNOWN = "unknown"

CONSOLE_TRACKS = (
    "Play Console, Test and release, Testing, Internal testing (the phone's), and the same page "
    "with the Wear OS form factor chosen (the watch's)"
)


class PlayError(Exception):
    """A call Play did not answer with what was asked for.

    `status` is the HTTP status of a definite answer that is an error (4xx, 5xx), and None when
    there was no usable answer at all: the connection dropped, it timed out, or the body was not the
    JSON object the API returns. Only a 4xx says for certain that Play did not act on the call.
    """

    def __init__(self, message, status=None, reason=""):
        super().__init__(message)
        self.status = status
        self.reason = reason

    @property
    def refused(self):
        return self.status is not None and 400 <= self.status < 500


class Failed(Exception):
    """The run's end, other than a confirmed commit: `state` is NOT_COMMITTED or UNKNOWN."""

    def __init__(self, state, message):
        super().__init__(message)
        self.state = state


def _reject_constant(_value):
    # Python otherwise accepts NaN and infinities as JSON numbers.
    raise ValueError("Invalid JSON constant")


def _unique_object(pairs):
    # A second releases field must never hide an earlier one from the rollback check.
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate JSON field")
    return result


class _NoRedirects(urllib.request.HTTPRedirectHandler):
    # A redirected commit can become a GET of the uncommitted edit, with the same id.
    # Let urllib report the original status without interpreting its Location.
    def http_error_302(self, req, fp, code, msg, headers):
        raise urllib.error.HTTPError(req.full_url, code, msg, headers, fp)

    http_error_301 = http_error_303 = http_error_307 = http_error_308 = http_error_302


class Play:
    def __init__(self, root, token, package, retry_base_seconds=2.0, sleep=time.sleep):
        self.root = root.rstrip("/")
        self.token = token
        self.package = package
        self.retry_base_seconds = retry_base_seconds
        self.sleep = sleep
        self.opener = urllib.request.build_opener(_NoRedirects)

    def scrub(self, text):
        return text.replace(self.token, "***") if self.token else text

    def _request(self, method, path, body=None, upload=None, query=None, timeout=CALL_TIMEOUT_SECONDS, retry=True):
        attempt = 1
        while True:
            try:
                return self._once(method, path, body, upload, query, timeout)
            except _Transient as transient:
                if not retry or attempt >= ATTEMPTS:
                    raise transient.error from None
                pause = transient.retry_after
                if pause is None:
                    pause = self.retry_base_seconds * 2 ** (attempt - 1)
                pause = max(0.0, min(pause, LONGEST_PAUSE_SECONDS))
                attempt += 1
                print(f"{transient.error} Trying again in {pause:g}s (attempt {attempt} of {ATTEMPTS}).")
                self.sleep(pause)

    def _once(self, method, path, body, upload, query, timeout):
        prefix = "/upload/androidpublisher/v3" if upload is not None else "/androidpublisher/v3"
        parameters = dict(query or {})
        headers = {"Authorization": f"Bearer {self.token}"}
        data = None
        handle = None
        if upload is not None:
            parameters["uploadType"] = "media"
            headers["Content-Type"] = "application/octet-stream"
            headers["Content-Length"] = str(upload.stat().st_size)
            handle = open(upload, "rb")
            data = handle
        elif body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body).encode()
        url = f"{self.root}{prefix}/applications/{self.package}{path}"
        if parameters:
            url += "?" + urllib.parse.urlencode(parameters)
        call = f"{method} {path}"
        request = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with self.opener.open(request, timeout=timeout) as response:
                status = response.status
                content_type = response.headers.get("Content-Type", "")
                payload = response.read()
        except urllib.error.HTTPError as error:
            raise self._http_error(call, error) from None
        except (urllib.error.URLError, http.client.HTTPException, OSError) as error:
            # urllib wraps what fails while sending, but a dropped connection or a timeout while
            # waiting for the answer (RemoteDisconnected, TimeoutError, a reset) comes through bare.
            reason = getattr(error, "reason", None) or error
            message = self.scrub(f"{call} got no answer from Play ({type(error).__name__}: {reason}).")
            raise _Transient(PlayError(message), None) from None
        finally:
            if handle is not None:
                handle.close()
        # A pending operation (202) can already carry the right track or edit id.
        if (method in ("GET", "PUT") or path.endswith(":commit")) and status != 200:
            raise PlayError(f"{call} answered {status} instead of 200.")
        if method == "DELETE" and not payload:
            return {}
        if content_type.partition(";")[0].strip().lower() != "application/json":
            raise PlayError(
                f"{call} answered {status} with {self.scrub(content_type) or 'no content type'} ({len(payload)} bytes), "
                "not the JSON Play's API returns, so it was likely not Play that answered."
            )
        try:
            answer = json.loads(payload, parse_constant=_reject_constant, object_pairs_hook=_unique_object)
        except (ValueError, RecursionError):
            raise PlayError(f"{call} answered {status} with a body that is not valid JSON ({len(payload)} bytes).") from None
        if not isinstance(answer, dict):
            raise PlayError(f"{call} answered {status} with JSON that is not an object.")
        return answer

    def _http_error(self, call, error):
        try:
            raw = error.read()
        except (OSError, http.client.HTTPException):
            raw = b""
        content_type = error.headers.get("Content-Type", "") if error.headers else ""
        detail, reason = "", ""
        if "json" in content_type.lower():
            try:
                problem = json.loads(raw).get("error", {})
                detail = str(problem.get("message", ""))
                reason = ",".join(str(item.get("reason", "")) for item in problem.get("errors", []) if item.get("reason"))
                reason = reason or str(problem.get("status", ""))
            except (ValueError, AttributeError, TypeError, RecursionError):
                detail = ""
        if not detail:
            detail = f"{content_type or 'no content type'}, {len(raw)} bytes"
        message = self.scrub(f"{call} answered {error.code}: {detail[:1000]}")
        play_error = PlayError(message, error.code, reason)
        if error.code in RETRY_STATUSES:
            return _Transient(play_error, _retry_after(error.headers))
        return play_error

    def open_edit(self):
        edit = self._request("POST", "/edits", body={}).get("id")
        if not isinstance(edit, str) or not edit.strip():
            raise PlayError("POST /edits answered without an edit id.")
        return edit

    def upload_bundle(self, edit, bundle):
        answer = self._request("POST", f"/edits/{edit}/bundles", upload=bundle, timeout=UPLOAD_TIMEOUT_SECONDS)
        try:
            return int(answer["versionCode"])
        except (KeyError, TypeError, ValueError):
            raise PlayError(f"POST /edits/{edit}/bundles answered without a version code.") from None

    def upload_mapping(self, edit, version_code, mapping):
        self._request(
            "POST",
            f"/edits/{edit}/apks/{version_code}/deobfuscationFiles/proguard",
            upload=mapping,
            timeout=UPLOAD_TIMEOUT_SECONDS,
        )

    def track(self, edit, track):
        return self._track_request("GET", edit, track)

    def update_track(self, edit, track, releases):
        body = {"track": track, "releases": releases}
        answer = self._track_request("PUT", edit, track, body)
        if version_codes(answer) != version_codes(body):
            raise PlayError(f"Play did not confirm the requested version codes for track {track}.")

    def _track_request(self, method, edit, track, body=None):
        path = f"/edits/{edit}/tracks/{urllib.parse.quote(track, safe='')}"
        answer = self._request(method, path, body=body)
        if answer.get("track") != track:
            raise PlayError(f"{method} {path} answered without the requested track identity.")
        return answer

    def commit(self, edit, changes_not_sent_for_review=False):
        query = {"changesNotSentForReview": "true"} if changes_not_sent_for_review else None
        # Never repeated: a commit whose answer is lost may have landed.
        answer = self._request("POST", f"/edits/{edit}:commit", query=query, retry=False)
        if answer.get("id") != edit:
            raise PlayError(f"POST /edits/{edit}:commit did not confirm this edit's id.")

    def delete(self, edit):
        self._request("DELETE", f"/edits/{edit}")


class _Transient(Exception):
    def __init__(self, error, retry_after):
        super().__init__(str(error))
        self.error = error
        self.retry_after = retry_after


def _retry_after(headers):
    try:
        return float(headers.get("Retry-After", "")) if headers else None
    except ValueError:
        return None


def version_codes(track):
    # Play may omit an empty repeated field. A malformed field must never look empty.
    releases = track.get("releases", [])
    if not isinstance(releases, list):
        raise PlayError(f"Track {track['track']} has an invalid list of releases.")
    codes = set()
    for release in releases:
        versions = release.get("versionCodes") if isinstance(release, dict) else None
        if not isinstance(versions, list) or not versions:
            raise PlayError(f"Track {track['track']} has a release without a list of version codes.")
        for code in versions:
            if not isinstance(code, (str, int)) or not str(code).isascii() or not str(code).isdigit():
                raise PlayError(f"Track {track['track']} has an invalid version code.")
            codes.add(int(code))
    return codes


def hint(error):
    """What the owner can do about a refusal Play is known to give, or ""."""
    text = str(error).lower()
    if "draft app" in text:
        return (
            " Play treats OpenHikes as a draft app and takes only draft releases until its setup in Play Console "
            "is complete (docs/releasing.md, step 2). Finish it, or set the google-play environment's variable "
            "PLAY_RELEASE_STATUS to draft and roll each release out by hand in Play Console."
        )
    if "changesnotsentforreview" in text and "must not be set" in text:
        return (
            " Play sends this app's changes for review automatically again: delete the google-play environment's "
            "variable PLAY_CHANGES_NOT_SENT_FOR_REVIEW (or set it to false)."
        )
    if "changesnotsentforreview" in text:
        return (
            " Play will not send this edit's changes for review automatically, as after a rejection. Set the "
            "google-play environment's variable PLAY_CHANGES_NOT_SENT_FOR_REVIEW to true: the commit then lands "
            "without being sent for review, and you send the changes for review from Play Console's Publishing "
            "overview (docs/releasing.md)."
        )
    if "already been used" in text or "already used" in text:
        return (
            " A version code of this run is already on Play, most likely because an earlier attempt of this run "
            f"committed. Look in {CONSOLE_TRACKS} for this run's codes: if they are there, the release is out, "
            "re-running would only be refused again, and the next release needs a new tag."
        )
    if getattr(error, "status", None) == 401:
        return (
            " Play refused the access token: it expired (the workflow mints a short-lived one) or Workload "
            "Identity Federation gave the wrong account. Re-running mints a new one."
        )
    if getattr(error, "status", None) == 403:
        return (
            " The service account lacks a permission for OpenHikes in Play Console (Users and permissions; "
            "docs/releasing.md, step 3)."
        )
    return ""


def _release(name, version_code, status):
    return {"name": name, "versionCodes": [str(version_code)], "status": status}


def publish(play, name, artifacts, release_status="completed", changes_not_sent_for_review=False):
    """Uploads and releases [(label, track, bundle, mapping, expected code)], all or nothing.

    Returns a line saying what was released; raises Failed(state, message) otherwise.
    """
    try:
        edit = play.open_edit()
    except PlayError as error:
        raise Failed(NOT_COMMITTED, f"Nothing was committed: Play opened no edit. {error}{hint(error)}") from None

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
                guidance = (
                    "For the watch, add the Wear OS form factor with a dedicated release track in Play Console first."
                    if label == "watch" else "Check the phone's internal testing track in Play Console."
                )
                raise PlayError(f"Play has no track {track} for the {label}. {guidance}") from None
            newest = max(version_codes(current), default=0)
            if newest >= expected:
                raise PlayError(
                    f"Track {track} already holds version code {newest}, not below this run's {expected}: a re-run of "
                    "an older release would roll testers back. Push a new tag instead."
                )
            releases = [_release(name, expected, release_status)]
            if release_status == "draft":
                # A draft leaves the release testers have in place; it replaces only an older draft.
                kept = [release for release in current.get("releases", []) if release.get("status") != "draft"]
                releases = kept + releases
            play.update_track(edit, track, releases)
            print(f"Released the {label}'s {expected} to {track} as {release_status}.")
    except BaseException as failure:
        cleanup = _delete(play, edit)
        if not isinstance(failure, Exception):
            raise
        detail = str(failure) if isinstance(failure, PlayError) else f"{type(failure).__name__}: {play.scrub(str(failure))}"
        raise Failed(
            NOT_COMMITTED,
            f"Nothing was committed: {detail}{hint(failure)} {cleanup} Re-running is safe once the cause is fixed.",
        ) from None

    try:
        play.commit(edit, changes_not_sent_for_review)
    except PlayError as error:
        if error.refused:
            cleanup = _delete(play, edit)
            raise Failed(
                NOT_COMMITTED,
                f"Nothing was committed: Play refused the commit. {error}{hint(error)} {cleanup} Re-running is safe "
                "once the cause is fixed.",
            ) from None
        return confirm(play, name, artifacts, release_status, str(error))
    except Exception as error:  # whatever it was, the commit may have landed
        return confirm(play, name, artifacts, release_status, f"{type(error).__name__}: {play.scrub(str(error))}")
    return committed_line(name, release_status)


def committed_line(name, release_status):
    if release_status == "draft":
        return (
            f"Committed: {name} is on internal testing for phones and watches as draft releases. Testers get it once "
            "you roll each out in Play Console."
        )
    return f"Committed: {name} is on internal testing for phones and watches."


def confirm(play, name, artifacts, release_status, why):
    """After a commit whose answer was lost or unclear: reads the tracks to learn whether it landed."""
    codes = ", ".join(f"{expected} on {track}" for _, track, _, _, expected in artifacts)
    print(f"Play's answer to the commit was lost or unclear ({why}). Reading the tracks to see whether it landed.")
    try:
        # Opening an edit invalidates this run's own (one open edit per user), so it can no longer
        # land later either.
        check = play.open_edit()
        try:
            held = [expected in version_codes(play.track(check, track)) for _, track, _, _, expected in artifacts]
        finally:
            _delete(play, check)
    except Exception as error:  # any failure here leaves the outcome unknown
        problem = str(error) if isinstance(error, PlayError) else f"{type(error).__name__}: {play.scrub(str(error))}"
        raise Failed(
            UNKNOWN,
            f"Play did not say whether the release was committed ({why}), and reading its tracks failed too ({problem}). "
            f"It may be live. Before re-running or pushing a new tag, look in {CONSOLE_TRACKS} for {codes}. If they "
            "are there, the release is out and a re-run would only be refused. If not, re-running is safe.",
        ) from None
    if all(held):
        return f"{committed_line(name, release_status)} (Play's answer to the commit was lost; its tracks confirm it.)"
    if not any(held):
        raise Failed(
            NOT_COMMITTED,
            f"Nothing was committed: Play's answer to the commit was lost or unclear ({why}), and its tracks hold "
            f"none of {codes}. Reading them opened a new edit, which discarded this run's, so it cannot land later. "
            "Re-running is safe. Should the re-run's upload be refused as a version code already used, the commit "
            "landed after all and the release is out.",
        )
    raise Failed(
        UNKNOWN,
        f"Play's answer to the commit was lost or unclear ({why}), and its tracks hold only some of {codes}. Look in "
        f"{CONSOLE_TRACKS} before re-running or pushing a new tag.",
    )


def _delete(play, edit):
    try:
        play.delete(edit)
        return "The edit was deleted."
    except PlayError as error:
        return f"The edit could not be deleted ({error}); an uncommitted edit publishes nothing, and the next edit opened replaces it."


def annotate(level, text):
    escaped = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    print(f"::{level}::{escaped}", file=sys.stderr if level == "error" else sys.stdout)


def summarize(state, text):
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as handle:
            handle.write(f"### Google Play: {state}\n\n{text}\n")


def flag(value, name):
    if value.lower() in ("true", "false"):
        return value.lower() == "true"
    raise SystemExit(f"::error::{name} must be true or false, not {value!r}.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--versions", required=True, type=Path)
    parser.add_argument("--phone-bundle", type=Path, default=Path("app/build/outputs/bundle/release/app-release.aab"))
    parser.add_argument("--phone-mapping", type=Path, default=Path("app/build/outputs/mapping/release/mapping.txt"))
    parser.add_argument("--watch-bundle", type=Path, default=Path("wear/build/outputs/bundle/release/wear-release.aab"))
    parser.add_argument("--watch-mapping", type=Path, default=Path("wear/build/outputs/mapping/release/mapping.txt"))
    parser.add_argument("--phone-track", default="internal")
    parser.add_argument("--watch-track", default="wear:internal")
    parser.add_argument(
        "--release-status",
        choices=RELEASE_STATUSES,
        default=os.environ.get("PLAY_RELEASE_STATUS") or "completed",
    )
    parser.add_argument(
        "--changes-not-sent-for-review",
        default=os.environ.get("PLAY_CHANGES_NOT_SENT_FOR_REVIEW") or "false",
    )
    arguments = parser.parse_args()
    if arguments.release_status not in RELEASE_STATUSES:
        annotate("error", f"PLAY_RELEASE_STATUS must be one of {', '.join(RELEASE_STATUSES)}, not {arguments.release_status!r}.")
        sys.exit(1)
    not_for_review = flag(arguments.changes_not_sent_for_review, "PLAY_CHANGES_NOT_SENT_FOR_REVIEW")

    token = os.environ.get("PLAY_ACCESS_TOKEN", "")
    if not token:
        annotate("error", "PLAY_ACCESS_TOKEN is not set.")
        sys.exit(1)
    versions = json.loads(arguments.versions.read_text())
    for path in (arguments.phone_bundle, arguments.phone_mapping, arguments.watch_bundle, arguments.watch_mapping):
        if not path.is_file():
            annotate("error", f"{path} does not exist.")
            sys.exit(1)

    play = Play(
        os.environ.get("PLAY_API_ROOT", DEFAULT_ROOT),
        token,
        PACKAGE,
        retry_base_seconds=float(os.environ.get("PLAY_RETRY_BASE_SECONDS", "2")),
    )
    try:
        line = publish(
            play,
            versions["versionName"],
            [
                ("phone", arguments.phone_track, arguments.phone_bundle, arguments.phone_mapping, versions["phoneVersionCode"]),
                ("watch", arguments.watch_track, arguments.watch_bundle, arguments.watch_mapping, versions["watchVersionCode"]),
            ],
            release_status=arguments.release_status,
            changes_not_sent_for_review=not_for_review,
        )
    except Failed as failure:
        annotate("error", f"[{failure.state}] {failure}")
        summarize(failure.state, str(failure))
        sys.exit(1)
    if "answer to the commit was lost" in line:
        annotate("warning", line)
    else:
        print(line)
    summarize(COMMITTED, line)


if __name__ == "__main__":
    main()
