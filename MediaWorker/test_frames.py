import base64
from io import BytesIO
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
from imageio_ffmpeg import get_ffmpeg_exe
from PIL import Image

import main


class FrameTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="unit-test"))
        self.client = self.enterContext(TestClient(main.app))
        self.headers = {"Authorization": "Bearer unit-test", "Content-Type": "video/mp4"}
        self.url = "/internal/v1/frames"

    def send(self, body, limit=60):
        return self.client.post(self.url, params={"limit": limit}, headers=self.headers, content=body)

    def test_access(self):
        self.assertEqual(401, self.client.post(self.url).status_code)
        with patch.dict(os.environ, MEDIA_WORKER_TOKEN=""):
            self.assertEqual(503, self.send(b"").status_code)
        self.headers["Content-Type"] = "application/json"
        self.assertEqual(415, self.send(b"{}").status_code)

    def test_bounds(self):
        for limit in (0, 61):
            self.assertEqual(422, self.send(b"", limit).status_code)
        with patch.object(main, "MAX_BYTES", 2):
            self.assertEqual(413, self.send(b"abc").status_code)
        self.assertEqual(422, self.send(b"invalid video").status_code)
        with patch.object(main.slot, "locked", return_value=True):
            self.assertEqual(429, self.send(b"").status_code)

    def test_player_asset(self):
        video = Path(__file__).resolve().parents[1] / "Android/app/src/androidTest/assets/player-test.mp4"
        response = self.send(video.read_bytes(), 3)
        self.assertEqual(200, response.status_code, response.text[:100])
        data = response.json()
        self.assertTrue(0 < len(data["frames"]) <= 3)
        for frame in data["frames"]:
            self.assertTrue(0 <= frame["atMs"] < data["durationMs"])
            self.assertEqual(64, len(frame["dHash"]))
            with Image.open(BytesIO(base64.b64decode(frame["jpegBase64"]))) as image:
                self.assertEqual("JPEG", image.format)
                image.verify()

    def test_late_transition_and_cleanup(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "long.mp4"
            subprocess.run([get_ffmpeg_exe(), "-loglevel", "error", "-f", "lavfi", "-i",
                            "color=c=white:s=128x96:r=4:d=180,drawbox=color=black:t=fill:enable='gte(t,175)'",
                            "-c:v", "mpeg4", str(path)], check=True)
            body = path.read_bytes()
            with patch("main.TemporaryDirectory", side_effect=lambda: TemporaryDirectory(dir=folder)):
                data = self.send(body, 2).json()
                self.assertEqual(422, self.send(b"invalid").status_code)
            self.assertEqual([path], list(Path(folder).iterdir()))
        self.assertEqual(2, len(data["frames"]))
        self.assertTrue(175000 <= data["frames"][-1]["atMs"] < 176000)

    def test_silent_slides(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "slides.mp4"
            args = [get_ffmpeg_exe(), "-loglevel", "error"]
            for color in ["red", "red", "green", "blue"]:
                args.extend(["-f", "lavfi", "-i", f"color=c={color}:s=160x120:r=8:d=1"])
            subprocess.run(args + ["-filter_complex", "concat=n=4:v=1:a=0", "-c:v", "mpeg4", str(path)], check=True)
            body = path.read_bytes()
        data = self.send(body).json()
        self.assertEqual(4000, data["durationMs"])
        self.assertEqual([0, 2000, 3000], [f["atMs"] for f in data["frames"]])
        self.assertEqual(2, len(self.send(body, 2).json()["frames"]))


if __name__ == "__main__":
    unittest.main()
