"""End-to-end test against a private, disposable Navidrome database."""
import hashlib
import json
import os
import secrets
import socket
import struct
import subprocess
import tempfile
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import wave
import zlib
from contextlib import contextmanager
from pathlib import Path

from run import command


def cover_png():
    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data +
                struct.pack(">I", zlib.crc32(tag + data)))

    header = struct.pack(">IIBBBBB", 128, 128, 8, 2, 0, 0, 0)
    rows = (b"\x00" + b"\x23\x45\x67" * 128) * 128
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
            chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


@contextmanager
def running(state):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    cmd, env = command(state, None, port)
    with (state / "test.log").open("ab") as log:
        proc = subprocess.Popen(cmd, cwd=state, env=env, stdout=log, stderr=log)
        try:
            # First boot applies the full migration history, including on slow ARM devices.
            for _ in range(1200):
                if proc.poll() is not None:
                    raise RuntimeError(f"Server exited: {proc.returncode}")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=1):
                        break
                except OSError:
                    time.sleep(0.1)
            else:
                raise TimeoutError("Server startup")
            yield f"http://127.0.0.1:{port}"
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


class LocalLibrary(unittest.TestCase):
    def setUp(self):
        self.password = secrets.token_hex(16)
        self.http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def api(self, method, **params):
        salt = secrets.token_hex(12)
        token = hashlib.md5((self.password + salt).encode(), usedforsecurity=False).hexdigest()
        query = urllib.parse.urlencode(dict(u="local", s=salt, t=token, v="1.16.1",
                                            c="meowtest", f="json", **params))
        return f"{self.url}/rest/{method}.view?{query}"

    def search(self):
        for _ in range(300):
            with self.http.open(self.api("search3", query="MeowProbe"), timeout=10) as res:
                data = json.load(res)["subsonic-response"]
            self.assertEqual(data["status"], "ok", data.get("error"))
            songs = data["searchResult3"].get("song", [])
            if songs:
                self.assertEqual(len(songs), 1)
                return songs[0]["id"]
            time.sleep(0.1)
        self.fail("Startup scan did not index MeowProbe.wav")

    def catalog(self, path, method="GET", body=None, **headers):
        req = urllib.request.Request(
            self.url + "/meowmusic/v1" + path, method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"X-ND-Authorization": "Bearer " + self.token,
                     "Content-Type": "application/json", **headers})
        return self.http.open(req, timeout=10)

    def check_catalog(self, song, expected):
        with self.assertRaises(urllib.error.HTTPError) as err:
            self.http.open(self.url + "/meowmusic/v1/search?q=Probe", timeout=10)
        self.assertEqual(err.exception.code, 401)
        entry = dict(kind="track", names=[dict(name="MeowProbe")])
        with self.catalog("/entries", "POST", entry) as res:
            recording = json.load(res)["id"]
        self.assertNotEqual(song, recording)
        path = "/tracks/" + recording
        with self.catalog("/search?q=probe") as res:
            self.assertEqual(json.load(res), [dict(id=recording, title="MeowProbe",
                                                  kind="track", playable=False)])
        with self.catalog(path + "/files", "PUT", dict(mediaId=song)) as res:
            self.assertEqual(res.status, 204)
        # Navidrome's artwork worker can finish after the media index.
        for _ in range(100):
            with self.catalog(path) as res:
                page = json.load(res)
            if page.get("coverUrl"):
                break
            time.sleep(0.1)
        self.assertGreater(page["durationMs"], 0)
        self.assertEqual(page.get("coverUrl"), "/meowmusic/v1" + path + "/cover")
        with self.catalog(path + "/cover") as res:
            self.assertTrue(res.headers["Content-Type"].startswith("image/"))
            self.assertTrue(res.read())
        with self.catalog(path + "/stream", Range="bytes=40-95") as res:
            self.assertEqual(res.status, 206)
            self.assertEqual(res.read(), expected[40:96])
        return path

    def test_scan_stream_and_restart(self):
        with tempfile.TemporaryDirectory() as tmp:
            state = Path(tmp)
            music = state / "music"
            music.mkdir()
            if os.environ.get("MEOWMUSIC_TEST_INTEGRATED") == "1":
                (music / "cover.png").write_bytes(cover_png())
            track = music / "MeowProbe.wav"
            with wave.open(str(track), "wb") as wav:
                wav.setparams((1, 2, 44100, 0, "NONE", ""))
                wav.writeframes(bytes(range(256)) * 1024)
            expected = track.read_bytes()
            with running(state) as self.url:
                if os.environ.get("MEOWMUSIC_TEST_INTEGRATED") == "1":
                    with self.http.open(self.url + "/meowmusic/v1/health", timeout=10) as res:
                        self.assertEqual(res.status, 204)
                        self.assertEqual(res.read(), b"")
                body = json.dumps(dict(username="local", password=self.password)).encode()
                req = urllib.request.Request(self.url + "/auth/createAdmin", data=body,
                                             headers={"Content-Type": "application/json"})
                with self.http.open(req, timeout=10) as res:
                    self.assertTrue(200 <= res.status < 300)
                    self.token = json.load(res)["token"]
                song = self.search()
                integrated = os.environ.get("MEOWMUSIC_TEST_INTEGRATED") == "1"
                if integrated:
                    path = self.check_catalog(song, expected)
                url = self.api("stream", id=song, format="raw")
                with self.http.open(url, timeout=10) as res:
                    self.assertEqual(res.read(), expected)
                req = urllib.request.Request(self.api("stream", id=song, format="raw"),
                                             headers={"Range": "bytes=40-95"})
                with self.http.open(req, timeout=10) as res:
                    self.assertEqual(res.status, 206)
                    self.assertEqual(res.read(), expected[40:96])
            db = state / "data" / "navidrome.db"
            self.assertTrue(db.is_file())
            # Header bytes 18 and 19 identify WAL. The system SQLite may be
            # older than the one Navidrome uses for JSON operators in triggers.
            with db.open("rb") as stream:
                header = stream.read(20)
            self.assertEqual(header[:16], b"SQLite format 3\0")
            self.assertEqual(header[18:20], b"\x02\x02")
            with running(state) as self.url:
                self.assertEqual(self.search(), song)
                if integrated:
                    with self.catalog(path) as res:
                        self.assertTrue(json.load(res)["playable"])
                    track.unlink()
                    with self.catalog(path) as res:
                        self.assertFalse(json.load(res)["playable"])
                    with self.assertRaises(urllib.error.HTTPError) as err:
                        self.catalog(path + "/stream")
                    self.assertEqual(err.exception.code, 404)


if __name__ == "__main__":
    unittest.main()
