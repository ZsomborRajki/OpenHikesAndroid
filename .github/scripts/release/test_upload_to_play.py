#!/usr/bin/env python3
"""Runs upload_to_play.py against a fake Google Play on localhost: the calls it makes, in order,
and what it leaves behind when Play refuses something. Run from the repository root with

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SCRIPT = Path(__file__).with_name("upload_to_play.py")
TOKEN = "fake-access-token-never-printed"
BASE = "/androidpublisher/v3/applications/app.openhikes"
UPLOAD = "/upload/androidpublisher/v3/applications/app.openhikes"


class FakePlay:
    """Answers the Android Publisher calls the uploader makes, recording each one."""

    def __init__(self, phone_code=57, watch_code=1_000_000_057, tracks=None):
        self.calls = []
        self.bundle_codes = [phone_code, watch_code]
        self.tracks = {"qa": {"track": "qa", "releases": []}, "wear:qa": {"track": "wear:qa", "releases": []}}
        if tracks is not None:
            self.tracks = tracks
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def _answer(self, status, body):
                payload = json.dumps(body).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def _handle(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length) if length else b""
                fake.calls.append(
                    {
                        "method": self.command,
                        "path": self.path,
                        "authorization": self.headers.get("Authorization"),
                        "body": body,
                    }
                )
                status, answer = fake.answer(self.command, self.path, body)
                self._answer(status, answer)

            do_GET = do_POST = do_PUT = do_DELETE = _handle

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def root(self):
        return f"http://127.0.0.1:{self.server.server_address[1]}"

    def answer(self, method, path, body):
        if method == "POST" and path == f"{BASE}/edits":
            return 200, {"id": "edit-1"}
        if method == "POST" and path == f"{UPLOAD}/edits/edit-1/bundles?uploadType=media":
            return 200, {"versionCode": self.bundle_codes.pop(0), "sha256": "ignored"}
        if method == "POST" and "/deobfuscationFiles/proguard?uploadType=media" in path:
            return 200, {"deobfuscationFile": {"symbolType": "proguard"}}
        if path.startswith(f"{BASE}/edits/edit-1/tracks/"):
            track = path.rsplit("/", 1)[1].replace("%3A", ":")
            if track not in self.tracks:
                return 404, {"error": {"code": 404, "message": "Track not found."}}
            if method == "PUT":
                self.tracks[track] = json.loads(body)
            return 200, self.tracks[track]
        if method == "POST" and path == f"{BASE}/edits/edit-1:commit":
            return 200, {"id": "edit-1"}
        if method == "DELETE" and path == f"{BASE}/edits/edit-1":
            return 204, {}
        return 400, {"error": {"code": 400, "message": f"unexpected {method} {path}"}}

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.server.shutdown()
        self.server.server_close()

    def summary(self):
        return [(call["method"], call["path"]) for call in self.calls]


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

    def upload(self, play):
        environment = dict(os.environ, PLAY_ACCESS_TOKEN=TOKEN, PLAY_API_ROOT=play.root)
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
        self.assertNotIn(TOKEN, result.stdout + result.stderr)
        return result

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
                ("GET", f"{BASE}/edits/edit-1/tracks/qa"),
                ("PUT", f"{BASE}/edits/edit-1/tracks/qa"),
                ("GET", f"{BASE}/edits/edit-1/tracks/wear%3Aqa"),
                ("PUT", f"{BASE}/edits/edit-1/tracks/wear%3Aqa"),
                ("POST", f"{BASE}/edits/edit-1:commit"),
            ],
        )
        self.assertTrue(all(call["authorization"] == f"Bearer {TOKEN}" for call in play.calls))
        uploads = [call["body"] for call in play.calls if call["path"].startswith(UPLOAD)]
        self.assertEqual(uploads, [b"phone bundle", b"phone mapping", b"watch bundle", b"watch mapping"])
        self.assertEqual(
            play.tracks["qa"]["releases"],
            [{"name": "1.2.3", "versionCodes": ["57"], "status": "completed"}],
        )
        self.assertEqual(
            play.tracks["wear:qa"]["releases"],
            [{"name": "1.2.3", "versionCodes": ["1000000057"], "status": "completed"}],
        )

    def test_a_bundle_whose_code_is_not_this_runs_deletes_the_edit(self):
        with FakePlay(phone_code=56) as play:
            result = self.upload(play)

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("version code 56 from the phone's bundle, not 57", result.stderr)
        self.assertEqual(play.summary()[-1], ("DELETE", f"{BASE}/edits/edit-1"))
        self.assertNotIn(("POST", f"{BASE}/edits/edit-1:commit"), play.summary())

    def test_a_track_holding_a_newer_build_refuses_a_rollback(self):
        tracks = {
            "qa": {"track": "qa", "releases": [{"versionCodes": ["60"], "status": "completed"}]},
            "wear:qa": {"track": "wear:qa", "releases": []},
        }
        with FakePlay(tracks=tracks) as play:
            result = self.upload(play)

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("already holds version code 60", result.stderr)
        self.assertNotIn(("PUT", f"{BASE}/edits/edit-1/tracks/qa"), play.summary())
        self.assertEqual(play.summary()[-1], ("DELETE", f"{BASE}/edits/edit-1"))

    def test_no_wear_track_names_the_console_step_and_publishes_nothing(self):
        with FakePlay(tracks={"qa": {"track": "qa", "releases": []}}) as play:
            result = self.upload(play)

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("add the Wear OS form factor", result.stderr)
        self.assertNotIn(("POST", f"{BASE}/edits/edit-1:commit"), play.summary())
        self.assertEqual(play.summary()[-1], ("DELETE", f"{BASE}/edits/edit-1"))


if __name__ == "__main__":
    unittest.main()
