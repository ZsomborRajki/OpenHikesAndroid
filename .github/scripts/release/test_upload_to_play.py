#!/usr/bin/env python3
"""Runs upload_to_play.py against a fake Google Play on localhost: the calls it makes, in order,
and what it leaves behind, and says, when Play refuses something, drops the connection, answers
with something other than JSON, or asks it to slow down. Run from the repository root with

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import copy
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlsplit

SCRIPT = Path(__file__).with_name("upload_to_play.py")
TOKEN = "fake-access-token-never-printed"
BASE = "/androidpublisher/v3/applications/app.openhikes"
UPLOAD = "/upload/androidpublisher/v3/applications/app.openhikes"
DRAFT_APP = "Only releases with status draft may be created on draft app."
NOT_SENT_FOR_REVIEW = (
    "Changes cannot be sent for review automatically. Please set the query parameter changesNotSentForReview to "
    "true. Once committed, the changes in this edit can be sent for review from the Google Play Console UI."
)


class Fault:
    """Makes the fake misbehave on the calls whose method matches and whose path matches `pattern`.

    `on` lists which of those matching calls (1-based) misbehave; None means every one. Kinds:
    `status` answers with an error status and JSON error, `html` answers 200 with an HTML page,
    `drop` closes the connection without answering and without acting on the call, and
    `drop-after` acts on the call and then closes the connection without answering.
    `reply` and `reply-after` substitute a response (default 200) before or after acting.
    """

    def __init__(self, method, pattern, kind, on=None, status=None, message="Internal error.", retry_after="0",
                 payload=b"", content_type="application/json", headers=None):
        self.method = method
        self.pattern = re.compile(pattern)
        self.kind = kind
        self.on = on
        self.status = status if status is not None else (500 if kind == "status" else 200)
        self.message = message
        self.retry_after = retry_after
        self.reply = (self.status, content_type, payload, headers or {})
        self.seen = 0

    def matches(self, method, path):
        if method != self.method or not self.pattern.search(path):
            return False
        self.seen += 1
        return self.on is None or self.seen in self.on


class FakePlay:
    """Answers the Android Publisher calls the uploader makes, as Play's edit model does.

    Each edit holds its own copy of the tracks; a commit makes them live. Opening an edit invalidates
    any other open one (https://developers.google.com/android-publisher/edits). Anything the API
    would not accept, or a call on an edit that is no longer open, is answered with an error and
    recorded in `violations`, so a test fails when the uploader breaks the protocol.
    """

    def __init__(self, phone_code=57, watch_code=1_000_000_057, tracks=None, faults=(), draft_app=False,
                 needs_changes_not_sent_for_review=False, token_expires_after=None):
        self.calls = []
        self.violations = []
        self.bundle_codes = [phone_code, watch_code]
        self.live = tracks if tracks is not None else {
            "internal": {"track": "internal", "releases": []},
            "wear:internal": {"track": "wear:internal", "releases": []},
        }
        self.edits = {}
        self.faults = list(faults)
        self.draft_app = draft_app
        self.needs_changes_not_sent_for_review = needs_changes_not_sent_for_review
        self.token_expires_after = token_expires_after
        self.lock = threading.Lock()
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def _handle(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length) if length else b""
                with fake.lock:
                    answer = fake.handle(self.command, self.path, dict(self.headers), body)
                if answer is None:
                    self.close_connection = True
                    return
                status, content_type, payload, headers = answer
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(payload)))
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(payload)

            do_GET = do_POST = do_PUT = do_DELETE = _handle

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def root(self):
        return f"http://127.0.0.1:{self.server.server_address[1]}"

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.server.shutdown()
        self.server.server_close()

    def summary(self):
        return [(call["method"], call["path"]) for call in self.calls]

    def edit_states(self):
        return {edit: state["state"] for edit, state in self.edits.items()}

    def handle(self, method, raw_path, headers, body):
        split = urlsplit(raw_path)
        path, query = split.path, parse_qs(split.query)
        self.calls.append(
            {"method": method, "path": raw_path, "authorization": headers.get("Authorization"), "body": body,
             "content_type": headers.get("Content-Type")}
        )
        if headers.get("Authorization") != f"Bearer {TOKEN}":
            return self._violation(401, f"{method} {raw_path} without the token")
        if self.token_expires_after is not None and len(self.calls) > self.token_expires_after:
            return self._error(401, "Request had invalid authentication credentials.")
        fault = next((fault for fault in self.faults if fault.matches(method, path)), None)
        if fault is not None and fault.kind == "drop":
            return None
        if fault is not None and fault.kind == "status":
            return self._error(fault.status, fault.message, {"Retry-After": fault.retry_after})
        if fault is not None and fault.kind == "html":
            return 200, "text/html; charset=utf-8", b"<html><body>Sign in to the network</body></html>", {}
        if fault is not None and fault.kind == "reply":
            return fault.reply
        answer = self.act(method, path, query, headers, body)
        if fault is not None and fault.kind == "reply-after":
            return fault.reply
        if fault is not None and fault.kind == "drop-after":
            return None
        return answer

    def act(self, method, path, query, headers, body):
        if method == "POST" and path == f"{BASE}/edits":
            for state in self.edits.values():
                if state["state"] == "open":
                    state["state"] = "invalidated"
            edit = f"edit-{len(self.edits) + 1}"
            self.edits[edit] = {"state": "open", "tracks": copy.deepcopy(self.live), "bundles": [], "mappings": []}
            return self._json(200, {"id": edit})

        match = re.fullmatch(rf"(?:{re.escape(BASE)}|{re.escape(UPLOAD)})/edits/([^/:]+)(.*)", path)
        if not match:
            return self._violation(404, f"unknown call {method} {path}")
        edit_id, rest = match.groups()
        edit = self.edits.get(edit_id)
        if edit is None:
            return self._violation(404, f"{method} on edit {edit_id}, which was never opened")
        if edit["state"] != "open":
            return self._violation(400, f"{method} {rest or '(edit)'} on edit {edit_id}, which is {edit['state']}")
        uploading = path.startswith(UPLOAD)
        if uploading and (query.get("uploadType") != ["media"] or headers.get("Content-Type") != "application/octet-stream"):
            return self._violation(400, f"upload {rest} without uploadType=media and an octet-stream body")

        if method == "DELETE" and rest == "":
            edit["state"] = "deleted"
            return 204, "application/json", b"", {}
        if method == "POST" and rest == "/bundles" and uploading:
            code = self.bundle_codes.pop(0)
            edit["bundles"].append(code)
            return self._json(200, {"versionCode": code, "sha256": "ignored"})
        mapping = re.fullmatch(r"/apks/(\d+)/deobfuscationFiles/proguard", rest)
        if method == "POST" and mapping and uploading:
            if int(mapping.group(1)) not in edit["bundles"]:
                return self._violation(404, f"mapping for {mapping.group(1)}, a bundle this edit does not hold")
            edit["mappings"].append(int(mapping.group(1)))
            return self._json(200, {"deobfuscationFile": {"symbolType": "proguard"}})
        if rest.startswith("/tracks/"):
            track = unquote(rest[len("/tracks/"):])
            if track not in edit["tracks"]:
                return self._error(404, "Track not found.")
            if method == "GET":
                return self._json(200, edit["tracks"][track])
            if method == "PUT":
                if headers.get("Content-Type") != "application/json":
                    return self._violation(400, f"PUT {track} without a JSON body")
                update = json.loads(body)
                for release in update["releases"]:
                    new = any(int(code) in edit["bundles"] for code in release["versionCodes"])
                    if self.draft_app and new and release.get("status") != "draft":
                        return self._error(400, DRAFT_APP)
                    for code in release["versionCodes"]:
                        known = int(code) in edit["bundles"] or any(
                            code in old.get("versionCodes", []) for old in edit["tracks"][track]["releases"]
                        )
                        if not known:
                            return self._violation(400, f"release of {code}, which neither this edit nor {track} holds")
                edit["tracks"][track] = update
                return self._json(200, update)
        if method == "POST" and rest == ":commit":
            if self.needs_changes_not_sent_for_review and query.get("changesNotSentForReview") != ["true"]:
                return self._error(400, NOT_SENT_FOR_REVIEW)
            if not self.needs_changes_not_sent_for_review and "changesNotSentForReview" in query:
                return self._error(400, "The query parameter changesNotSentForReview must not be set.")
            missing = sorted(set(edit["bundles"]) - set(edit["mappings"]))
            if missing:
                return self._violation(400, f"commit of bundles {missing} without their mappings")
            edit["state"] = "committed"
            self.live = edit["tracks"]
            return self._json(200, {"id": edit_id})
        return self._violation(400, f"unexpected {method} {path}")

    def _violation(self, status, what):
        self.violations.append(what)
        return self._error(status, what)

    def _error(self, status, message, headers=None):
        payload = json.dumps({"error": {"code": status, "message": message}}).encode()
        return status, "application/json; charset=UTF-8", payload, headers or {}

    def _json(self, status, body):
        return status, "application/json; charset=UTF-8", json.dumps(body).encode(), {}


COMMIT = ("POST", f"{BASE}/edits/edit-1:commit")
DELETE = ("DELETE", f"{BASE}/edits/edit-1")


class UploadToPlayTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        root = Path(self.directory.name)
        self.files = {}
        for name, content in (
            ("phone.aab", b"phone bundle"),
            ("phone-mapping.txt", b"phone mapping"),
            ("watch.aab", b"watch bundle"),
            ("watch-mapping.txt", b"watch mapping"),
        ):
            (root / name).write_bytes(content)
            self.files[name] = root / name
        self.versions = root / "versions.json"
        self.versions.write_text(
            json.dumps({"versionName": "1.2.3", "phoneVersionCode": 57, "watchVersionCode": 1_000_000_057})
        )
        self.step_summary = root / "summary.md"

    def upload(self, play, **variables):
        environment = dict(
            os.environ,
            PLAY_ACCESS_TOKEN=TOKEN,
            PLAY_API_ROOT=play.root,
            PLAY_RETRY_BASE_SECONDS="0",
            GITHUB_STEP_SUMMARY=str(self.step_summary),
        )
        environment.pop("PLAY_RELEASE_STATUS", None)
        environment.pop("PLAY_CHANGES_NOT_SENT_FOR_REVIEW", None)
        environment.update(variables)
        result = subprocess.run(
            [
                sys.executable,
                str(SCRIPT),
                "--versions",
                str(self.versions),
                "--phone-bundle",
                str(self.files["phone.aab"]),
                "--phone-mapping",
                str(self.files["phone-mapping.txt"]),
                "--watch-bundle",
                str(self.files["watch.aab"]),
                "--watch-mapping",
                str(self.files["watch-mapping.txt"]),
            ],
            env=environment,
            capture_output=True,
            text=True,
            timeout=60,
            check=False,
        )
        output = result.stdout + result.stderr
        self.assertNotIn(TOKEN, output)
        self.assertNotIn("Authorization", output)
        self.assertNotIn("Traceback", output)
        self.assertEqual(play.violations, [], output)
        return result

    def assert_not_committed(self, play, result, *expected, commits_sent=0):
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("::error::[not committed] Nothing was committed", result.stderr)
        for text in expected:
            self.assertIn(text, result.stderr)
        self.assertEqual(len([call for call in play.summary() if ":commit" in call[1]]), commits_sent)
        self.assertEqual(play.summary()[-1], DELETE)
        self.assertEqual(play.edit_states(), {"edit-1": "deleted"})
        self.assertEqual(play.live["internal"]["releases"], [])
        self.assertEqual(play.live["wear:internal"]["releases"], [])
        self.assertIn("Google Play: not committed", self.step_summary.read_text())

    def assert_released(self, play, status="completed"):
        self.assertEqual(play.live["internal"]["releases"], [{"name": "1.2.3", "versionCodes": ["57"], "status": status}])
        self.assertEqual(
            play.live["wear:internal"]["releases"], [{"name": "1.2.3", "versionCodes": ["1000000057"], "status": status}]
        )

    def test_uploads_both_bundles_with_their_mappings_and_releases_them_in_one_edit(self):
        with FakePlay() as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(
            play.summary(),
            [
                ("POST", f"{BASE}/edits"),
                ("POST", f"{UPLOAD}/edits/edit-1/bundles?uploadType=media"),
                ("POST", f"{UPLOAD}/edits/edit-1/apks/57/deobfuscationFiles/proguard?uploadType=media"),
                ("POST", f"{UPLOAD}/edits/edit-1/bundles?uploadType=media"),
                ("POST", f"{UPLOAD}/edits/edit-1/apks/1000000057/deobfuscationFiles/proguard?uploadType=media"),
                ("GET", f"{BASE}/edits/edit-1/tracks/internal"),
                ("PUT", f"{BASE}/edits/edit-1/tracks/internal"),
                ("GET", f"{BASE}/edits/edit-1/tracks/wear%3Ainternal"),
                ("PUT", f"{BASE}/edits/edit-1/tracks/wear%3Ainternal"),
                COMMIT,
            ],
        )
        self.assertTrue(all(call["authorization"] == f"Bearer {TOKEN}" for call in play.calls))
        uploads = [call["body"] for call in play.calls if call["path"].startswith(UPLOAD)]
        self.assertEqual(uploads, [b"phone bundle", b"phone mapping", b"watch bundle", b"watch mapping"])
        self.assertEqual(play.edit_states(), {"edit-1": "committed"})
        self.assert_released(play)
        self.assertIn("Committed: 1.2.3 is on internal testing", result.stdout)
        self.assertIn("Google Play: committed", self.step_summary.read_text())

    def test_a_bundle_whose_code_is_not_this_runs_deletes_the_edit(self):
        with FakePlay(phone_code=56) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "version code 56 from the phone's bundle, not 57", "Re-running is safe")

    def test_a_track_holding_a_newer_build_refuses_a_rollback(self):
        tracks = {
            "internal": {"track": "internal", "releases": [{"versionCodes": ["60"], "status": "completed"}]},
            "wear:internal": {"track": "wear:internal", "releases": []},
        }
        with FakePlay(tracks=tracks) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("already holds version code 60", result.stderr)
        self.assertNotIn(("PUT", f"{BASE}/edits/edit-1/tracks/internal"), play.summary())
        self.assertNotIn(COMMIT, play.summary())
        self.assertEqual(play.summary()[-1], DELETE)
        self.assertEqual(play.live["internal"]["releases"], [{"versionCodes": ["60"], "status": "completed"}])

    def test_invalid_track_reads_never_authorize_an_update(self):
        for content_type, payload in (
            ("text/html", b" \n"),
            ("application/json", b""),
            ("application/json", b" \t"),
            ("application/json", b"{"),
            ("application/json", b"{}"),
            ("application/json", b'{"track":"wear:internal"}'),
            ("application/json", b'{"track":"internal","releases":{}}'),
            ("application/json", b'{"track":"internal","releases":[{"versionCodes":["60"]}],"releases":[]}'),
            ("application/json", b'{"track":"internal","releases":[{"versionCodes":["60"],"versionCodes":["1"]}]}'),
            ("application/json", b'{"track":"internal","releases":[{"versionCodes":"60"}]}'),
        ):
            fault = Fault("GET", "/tracks/internal$", "reply", payload=payload, content_type=content_type)
            with self.subTest(payload=payload), FakePlay(faults=[fault]) as play:
                result = self.upload(play)
                self.assert_not_committed(play, result, "The edit was deleted.")
                self.assertFalse(any(method == "PUT" for method, _ in play.summary()))

    def test_pending_track_responses_never_authorize_a_commit(self):
        for method, payload in (
            ("GET", b'{"track":"internal"}'),
            ("PUT", b'{"track":"internal","releases":[{"versionCodes":["57"]}]}'),
        ):
            fault = Fault(method, "/tracks/internal$", "reply", status=202, payload=payload)
            with self.subTest(method=method), FakePlay(faults=[fault]) as play:
                self.assert_not_committed(play, self.upload(play), "answered 202")

    def test_a_named_track_without_releases_can_receive_its_first_release(self):
        with FakePlay(tracks={name: {"track": name} for name in ("internal", "wear:internal")}) as play:
            result = self.upload(play)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assert_released(play)

    def test_an_unconfirmed_update_aborts_the_edit(self):
        for payload in (b"", b'{"track":"internal"}', b'{"track":"wear:internal","releases":[{"versionCodes":["57"]}]}'):
            fault = Fault("PUT", "/tracks/internal$", "reply-after", payload=payload)
            with self.subTest(payload=payload), FakePlay(faults=[fault]) as play:
                self.assert_not_committed(play, self.upload(play))

    def test_missing_phone_track_does_not_fall_back_to_another_track(self):
        tracks = {name: {"track": name, "releases": []} for name in ("alpha", "production", "wear:internal")}
        with FakePlay(tracks=tracks) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("no track internal for the phone", result.stderr)
        self.assertNotIn("add the Wear OS form factor", result.stderr)
        self.assertFalse(any(method == "PUT" for method, _ in play.summary()))
        self.assertNotIn(COMMIT, play.summary())
        self.assertEqual(play.summary()[-1], DELETE)

    def test_no_wear_track_names_the_console_step_and_publishes_nothing(self):
        with FakePlay(tracks={"internal": {"track": "internal", "releases": []}}) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("add the Wear OS form factor", result.stderr)
        self.assertNotIn(COMMIT, play.summary())
        self.assertEqual(play.summary()[-1], DELETE)
        self.assertEqual(play.live["internal"]["releases"], [])

    def test_a_mapping_upload_that_keeps_failing_deletes_the_edit_without_committing(self):
        with FakePlay(faults=[Fault("POST", "/deobfuscationFiles/", "status", status=500)]) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "deobfuscationFiles/proguard answered 500")
        mapping_calls = [call for call in play.summary() if "deobfuscationFiles" in call[1]]
        self.assertEqual(len(mapping_calls), 4)
        self.assertNotIn(("GET", f"{BASE}/edits/edit-1/tracks/internal"), play.summary())

    def test_a_bundle_upload_that_keeps_failing_deletes_the_edit_without_going_further(self):
        with FakePlay(faults=[Fault("POST", "/bundles$", "status", status=503)]) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "bundles answered 503")
        self.assertEqual(len([call for call in play.summary() if call[1].endswith("/bundles?uploadType=media")]), 4)
        self.assertFalse([call for call in play.summary() if "deobfuscationFiles" in call[1] or "/tracks/" in call[1]])

    def test_a_version_code_already_used_says_where_to_look(self):
        used = Fault("POST", "/bundles$", "status", status=403, message="APK specifies a version code that has already been used.")
        with FakePlay(faults=[used]) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "already been used", "Internal testing", "the release is out")
        self.assertEqual(len([call for call in play.summary() if call[1].endswith("/bundles?uploadType=media")]), 1)

    def test_a_refused_commit_deletes_the_edit_and_says_nothing_was_committed(self):
        refusal = Fault("POST", ":commit$", "status", status=400, message="The edit is not valid.")
        with FakePlay(faults=[refusal]) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "Play refused the commit", "The edit is not valid.", commits_sent=1)

    def test_a_commit_that_lands_but_loses_its_answer_is_confirmed_from_the_tracks(self):
        for fault in (
            Fault("POST", ":commit$", "drop-after"),
            Fault("POST", ":commit$", "reply-after", payload=b""),
            Fault("POST", ":commit$", "reply-after", payload=b" \n", content_type="text/html"),
            Fault("POST", ":commit$", "reply-after", payload=b"{"),
            Fault("POST", ":commit$", "reply-after", payload=b"{}"),
            Fault("POST", ":commit$", "reply-after", payload=b'{"id":"edit-99"}'),
            Fault("POST", ":commit$", "reply-after", status=202, payload=b'{"id":"edit-1"}'),
            Fault("POST", ":commit$", "reply-after", status=303, headers={"Location": f"{BASE}/edits/edit-1"}),
            Fault("POST", ":commit$", "reply-after", status=503, payload=b'{"error":{"errors":null}}'),
            Fault("POST", ":commit$", "reply-after", payload=b'{"extra":' + b"[" * 1500 + b"]" * 1500 + b"}"),
            Fault("POST", ":commit$", "reply-after", payload=b'{"id":"edit-99","id":"edit-1"}'),
            Fault("POST", ":commit$", "reply-after", payload=b'{"id":"edit-1","expiryTimeSeconds":NaN}'),
            Fault("POST", ":commit$", "reply-after", payload=b'{"id":"edit-1","expiryTimeSeconds":Infinity}'),
            Fault("POST", ":commit$", "reply-after", payload=b'{"id":"edit-1","expiryTimeSeconds":-Infinity}'),
        ):
            with self.subTest(kind=fault.kind, reply=fault.reply), FakePlay(faults=[fault]) as play:
                self.assert_confirmed_from_tracks(play, self.upload(play))

    def assert_confirmed_from_tracks(self, play, result):
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("::warning::Committed: 1.2.3 is on internal testing", result.stdout)
        self.assertIn("its tracks confirm it", result.stdout)
        self.assertEqual(play.summary().count(COMMIT), 1)
        self.assertEqual(
            play.summary()[-4:],
            [
                ("POST", f"{BASE}/edits"),
                ("GET", f"{BASE}/edits/edit-2/tracks/internal"),
                ("GET", f"{BASE}/edits/edit-2/tracks/wear%3Ainternal"),
                ("DELETE", f"{BASE}/edits/edit-2"),
            ],
        )
        self.assertEqual(play.edit_states(), {"edit-1": "committed", "edit-2": "deleted"})
        self.assert_released(play)
        self.assertIn("Google Play: committed", self.step_summary.read_text())

    def test_a_blank_commit_reply_with_neither_code_on_the_tracks_is_not_committed(self):
        with FakePlay(faults=[Fault("POST", ":commit$", "reply", payload=b" \n")]) as play:
            result = self.upload(play)
        self.assertEqual(result.returncode, 1)
        self.assertIn("[not committed]", result.stderr)
        self.assertIn("its tracks hold none", result.stderr)
        self.assertEqual(play.summary().count(COMMIT), 1)
        self.assertEqual(play.edit_states(), {"edit-1": "invalidated", "edit-2": "deleted"})

    def test_a_redirect_to_an_open_edit_cannot_confirm_a_commit(self):
        edit = f"{BASE}/edits/edit-1"
        faults = [
            Fault("POST", ":commit$", "reply", status=303, headers={"Location": edit}),
            Fault("GET", "/edits/edit-1$", "reply", payload=b'{"id":"edit-1"}'),
        ]
        with FakePlay(faults=faults) as play:
            result = self.upload(play)
        self.assertEqual(result.returncode, 1)
        self.assertIn("[not committed]", result.stderr)
        self.assertIn(":commit answered 303", result.stderr)
        self.assertNotIn(("GET", edit), play.summary())
        self.assertEqual(play.summary().count(COMMIT), 1)
        self.assertIn(("GET", f"{BASE}/edits/edit-2/tracks/internal"), play.summary())
        self.assertIn(("GET", f"{BASE}/edits/edit-2/tracks/wear%3Ainternal"), play.summary())
        self.assertEqual(play.edit_states(), {"edit-1": "invalidated", "edit-2": "deleted"})

    def test_invalid_confirmation_reads_leave_the_commit_unknown(self):
        for payload in (b"", b'{"track":"internal","releases":[{"versionCodes":["1000000057"]}]}'):
            faults = [
                Fault("POST", ":commit$", "reply-after"),
                Fault("GET", "/edit-2/tracks/wear%3Ainternal$", "reply", payload=payload),
            ]
            with self.subTest(payload=payload), FakePlay(faults=faults) as play:
                result = self.upload(play)
                self.assertEqual(result.returncode, 1)
                self.assertIn("[unknown]", result.stderr)
                self.assertIn("reading its tracks failed", result.stderr)
                self.assertEqual(play.summary().count(COMMIT), 1)
                self.assertEqual(play.edit_states(), {"edit-1": "committed", "edit-2": "deleted"})

    def test_a_commit_that_does_not_land_and_loses_its_answer_says_re_running_is_safe(self):
        with FakePlay(faults=[Fault("POST", ":commit$", "drop")]) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::[not committed] Nothing was committed", result.stderr)
        self.assertIn("got no answer from Play", result.stderr)
        self.assertIn("Re-running is safe", result.stderr)
        self.assertEqual(play.summary().count(COMMIT), 1)
        self.assertEqual(play.edit_states(), {"edit-1": "invalidated", "edit-2": "deleted"})
        self.assertEqual(play.live["internal"]["releases"], [])

    def test_a_commit_answered_with_a_server_error_is_checked_and_never_sent_again(self):
        with FakePlay(faults=[Fault("POST", ":commit$", "status", status=503)]) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("[not committed]", result.stderr)
        self.assertIn(":commit answered 503", result.stderr)
        self.assertEqual(play.summary().count(COMMIT), 1)

    def test_a_lost_commit_whose_tracks_cannot_be_read_is_reported_as_unknown(self):
        faults = [Fault("POST", ":commit$", "drop-after"), Fault("POST", "/edits$", "status", on={2, 3, 4, 5})]
        with FakePlay(faults=faults) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::[unknown] Play did not say whether the release was committed", result.stderr)
        self.assertIn("It may be live", result.stderr)
        self.assertIn("57 on internal, 1000000057 on wear:internal", result.stderr)
        self.assertIn("Internal testing", result.stderr)
        self.assertEqual(play.summary().count(COMMIT), 1)
        self.assertIn("Google Play: unknown", self.step_summary.read_text())

    def test_an_html_page_answered_with_200_deletes_the_edit(self):
        with FakePlay(faults=[Fault("GET", "/tracks/internal$", "html")]) as play:
            result = self.upload(play)

        self.assert_not_committed(play, result, "answered 200 with text/html", "not the JSON")
        self.assertNotIn("Sign in to the network", result.stderr)

    def test_a_429_is_retried_and_the_release_goes_through(self):
        with FakePlay(faults=[Fault("POST", "/bundles$", "status", status=429, on={1})]) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("answered 429", result.stdout)
        self.assertIn("attempt 2 of 4", result.stdout)
        bundle_uploads = [call for call in play.summary() if call[1].endswith("/bundles?uploadType=media")]
        self.assertEqual(len(bundle_uploads), 3)
        self.assert_released(play)

    def test_a_dropped_connection_on_a_read_is_retried(self):
        with FakePlay(faults=[Fault("GET", "/tracks/", "drop", on={1})]) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assert_released(play)

    def test_a_token_that_expires_mid_edit_publishes_nothing_and_says_why(self):
        with FakePlay(token_expires_after=6) as play:
            result = self.upload(play)

        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::[not committed] Nothing was committed", result.stderr)
        self.assertIn("answered 401", result.stderr)
        self.assertIn("Play refused the access token", result.stderr)
        self.assertIn("could not be deleted", result.stderr)
        self.assertNotIn(COMMIT, play.summary())
        self.assertEqual(play.summary()[-1], DELETE)
        self.assertEqual(play.edit_states(), {"edit-1": "open"})
        self.assertEqual(play.live["internal"]["releases"], [])

    def test_a_draft_app_refusal_names_the_variable_and_a_draft_release_goes_through(self):
        with FakePlay(draft_app=True) as play:
            refused = self.upload(play)
        self.assert_not_committed(play, refused, DRAFT_APP, "PLAY_RELEASE_STATUS to draft")

        closed = {"track": "alpha", "releases": [{"name": "closed", "versionCodes": ["51"], "status": "draft"}]}
        tracks = {
            "alpha": copy.deepcopy(closed),
            "internal": {"track": "internal", "releases": [{"name": "1.2.2", "versionCodes": ["50"], "status": "completed"}]},
            "wear:internal": {"track": "wear:internal", "releases": []},
        }
        with FakePlay(draft_app=True, tracks=tracks) as play:
            result = self.upload(play, PLAY_RELEASE_STATUS="draft")

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("as draft releases", result.stdout)
        self.assertEqual(play.live["alpha"], closed)
        self.assertEqual(
            play.live["wear:internal"]["releases"],
            [{"name": "1.2.3", "versionCodes": ["1000000057"], "status": "draft"}],
        )
        self.assertEqual(
            play.live["internal"]["releases"],
            [
                {"name": "1.2.2", "versionCodes": ["50"], "status": "completed"},
                {"name": "1.2.3", "versionCodes": ["57"], "status": "draft"},
            ],
        )

    def test_a_commit_play_will_not_send_for_review_names_the_variable_and_goes_through_with_it(self):
        with FakePlay(needs_changes_not_sent_for_review=True) as play:
            refused = self.upload(play)
        self.assert_not_committed(
            play, refused, "PLAY_CHANGES_NOT_SENT_FOR_REVIEW to true", "Publishing overview", commits_sent=1
        )

        with FakePlay(needs_changes_not_sent_for_review=True) as play:
            result = self.upload(play, PLAY_CHANGES_NOT_SENT_FOR_REVIEW="true")

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(("POST", f"{BASE}/edits/edit-1:commit?changesNotSentForReview=true"), play.summary())
        self.assert_released(play)

    def test_a_flag_play_no_longer_wants_names_the_variable_to_delete(self):
        with FakePlay() as play:
            result = self.upload(play, PLAY_CHANGES_NOT_SENT_FOR_REVIEW="true")

        self.assert_not_committed(
            play, result, "must not be set", "delete the google-play environment's variable", commits_sent=1
        )

    def test_an_unknown_release_status_is_refused_before_anything_is_sent(self):
        with FakePlay() as play:
            result = self.upload(play, PLAY_RELEASE_STATUS="inProgress")

        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::PLAY_RELEASE_STATUS must be one of completed, draft", result.stderr)
        self.assertEqual(play.calls, [])


if __name__ == "__main__":
    unittest.main()
