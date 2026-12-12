import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
from imageio_ffmpeg import get_ffmpeg_exe
from PIL import Image, ImageDraw, ImageFont

import main
from ocr import enrich, recognize
from frames import Candidate


def slides(folder, labels, font):
    for index, label in enumerate(labels):
        image = Image.new("RGB", (960, 540), "white")
        ImageDraw.Draw(image).text((80, 215), label, font=font, fill="black")
        image.save(folder / f"{index}.png")
    video = folder / "silent.mp4"
    subprocess.run([get_ffmpeg_exe(), "-loglevel", "error", "-framerate", "1", "-i",
                    str(folder / "%d.png"), "-c:v", "mpeg4", "-q:v", "2", str(video)], check=True)
    return video.read_bytes()


class OcrTests(unittest.TestCase):
    def setUp(self):
        self.folder = Path(self.enterContext(TemporaryDirectory()))
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="test-token"))
        self.client = self.enterContext(TestClient(main.app))

    def send(self, data, query="ocr=true"):
        response = self.client.post("/internal/v1/frames?" + query, content=data, headers={
            "Authorization": "Bearer test-token", "Content-Type": "video/mp4"})
        self.assertEqual(200, response.status_code, response.text[:100])
        return response.json()["frames"]

    def test_disabled_and_unavailable(self):
        data = slides(self.folder, ["TEXT"], ImageFont.load_default(size=50))
        with patch("ocr.engine", side_effect=ImportError("private detail")) as load:
            self.assertNotIn("ocr", self.send(data, "limit=1")[0])
            load.assert_not_called()
            frame = self.send(data)[0]
            self.assertTrue(frame["jpegBase64"])
            self.assertEqual({"status": "UNAVAILABLE"}, frame["ocr"])

    def test_no_text_and_partial_failure(self):
        path = self.folder / "sample.jpg"
        path.write_bytes(b"x")
        frames = [Candidate(t, path, 0, (t, 0, 0), 0) for t in (0, 100)]
        with patch("ocr.engine", return_value=(None, "test")):
            with patch("ocr.recognize", side_effect=[RuntimeError(), {"status": "EMPTY"}]):
                chosen, results = enrich(frames, 200, 2)
        self.assertEqual(frames, chosen)
        self.assertEqual("FAILED", results[0]["status"])
        self.assertEqual("EMPTY", results[100]["status"])
        self.assertEqual("EMPTY", recognize(lambda _: (None, None), path)["status"])

    def test_text_priority(self):
        frames = [Candidate(t, Path(str(t)), 0, (0, 0, 0), 0) for t in (0, 100)]
        with patch("ocr.engine", return_value=(None, "test")), patch("ocr.recognize", side_effect=[
            {"status": "EMPTY"}, {"status": "OK", "text": "code", "lines": [{"text": "code"}]}
        ]):
            self.assertEqual([frames[1]], enrich(frames, 200, 1)[0])

    @unittest.skipUnless(os.getenv("RUN_OCR_TESTS") == "1", "requires local OCR and Chinese font")
    def test_real_chinese_and_code(self):
        font = ImageFont.truetype(os.getenv("OCR_TEST_FONT", "C:/Windows/Fonts/msyh.ttc"), 52)
        data = slides(self.folder, ["知识检索", "知识检索", "知识复习", "print(12345)"], font)
        frames = self.send(data)
        self.assertEqual([0, 2000, 3000], [frame["atMs"] for frame in frames])
        for frame, expected in zip(frames, ("知识检索", "知识复习", "12345")):
            result = frame["ocr"]
            self.assertEqual("OK", result["status"])
            self.assertIn(expected, result["text"].replace(" ", ""))
            self.assertIn("PP-OCR/rapidocr-onnxruntime@", result["engine"])
            self.assertEqual(4, len(result["lines"][0]["polygon"]))
            self.assertGreaterEqual(result["lines"][0]["confidence"], 0.5)
