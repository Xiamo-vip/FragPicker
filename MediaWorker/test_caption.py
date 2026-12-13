import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

import caption
import main
from test_semantic import shape_video


class CaptionTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="test-caption"))
        self.client = self.enterContext(TestClient(main.app))
        self.video = shape_video(Path(self.enterContext(TemporaryDirectory()))).read_bytes()

    def send(self, query, expected=200, data=None):
        response = self.client.post("/internal/v1/frames?" + query, content=self.video if data is None else data, headers={
            "Authorization": "Bearer test-caption", "Content-Type": "video/mp4"})
        self.assertEqual(expected, response.status_code, response.text[:80])
        if expected == 200:
            return response.json()["frames"]

    def test_disabled_limit_and_missing_model(self):
        with patch("caption._load", side_effect=ImportError("private directory")) as load:
            with patch.dict(os.environ, MEDIA_CAPTION_DIR="missing"):
                original = self.send("")
                self.send("captions=-1", 422)
                self.send("captions=9", 422)
                load.assert_not_called()
                actual = self.send("captions=2")
                for frame in actual:
                    self.assertEqual({"status": "UNAVAILABLE"}, frame.pop("caption"))
                self.assertEqual(original, actual)

    def test_corrupt_assets_keep_existing_results(self):
        with TemporaryDirectory() as folder, patch.dict(os.environ, MEDIA_CAPTION_DIR=folder):
            (Path(folder) / "tokenizer.json").write_bytes(b"incomplete")
            with patch("semantic.encode_frames", return_value={0: {"status": "OK"}, 1000: {"status": "OK"}}):
                with self.assertLogs("caption", level="WARNING") as logs:
                    frames = self.send("captions=2&semantic=true")
                self.assertNotIn(folder, str(logs.output))
                for frame in frames:
                    self.assertEqual("UNAVAILABLE", frame["caption"]["status"])
                    self.assertEqual("OK", frame["semantic"]["status"])
                    self.assertTrue(frame["jpegBase64"])

    def test_sample_coverage(self):
        times = [0, 2, 40, 1000, 2000, 3000, 12000, 20000]
        frames = [SimpleNamespace(ms=t) for t in times]
        self.assertEqual([0, 12000, 20000], [f.ms for f in caption.select(frames, 3)])
        self.assertEqual([12000], [f.ms for f in caption.select(frames, 1)])
        for count in range(1, 9):
            chosen = [f.ms for f in caption.select(frames, count)]
            self.assertEqual(count, len(set(chosen)))
            self.assertEqual(sorted(chosen), chosen)
        self.assertEqual([], caption.select([], 3))

    def test_failure_and_deadline_are_local_to_captions(self):
        with patch.dict(os.environ, MEDIA_CAPTION_DIR="mock"), patch("caption._load") as load:
            model = load.return_value
            model.generate.side_effect = [RuntimeError("private text"), "A blue square."]
            frames = self.send("captions=2")
            self.assertEqual({"status": "FAILED"}, frames[0]["caption"])
            self.assertEqual("A blue square.", frames[1]["caption"]["text"])
            self.assertNotIn("ocr", frames[1])
            with patch("caption.MAX_SECONDS", 0):
                limited = self.send("captions=1")
                self.assertEqual({"status": "FAILED"}, limited[0]["caption"])
                self.assertNotIn("caption", limited[1])
            self.assertEqual(2, model.generate.call_count)

    @unittest.skipUnless(os.getenv("RUN_CAPTION_TESTS") == "1", "needs verified SmolVLM files")
    def test_silent_shapes_with_local_model(self):
        frames = self.send("captions=2")
        self.assertEqual([0, 1000], [frame["atMs"] for frame in frames])
        for frame, expected in zip(frames, (("red", "circle"), ("blue", "square")), strict=True):
            result = frame["caption"]
            self.assertEqual("OK", result["status"])
            self.assertEqual(caption.MODEL, result["model"])
            print(f"Caption {frame['atMs']} ms: {result['text']}")
            for word in expected:
                self.assertIn(word, result["text"].lower())
            self.assertNotIn("ocr", frame)

    @unittest.skipUnless(all(os.getenv(key) == "1" for key in
                             ("RUN_CAPTION_TESTS", "RUN_OCR_TESTS", "RUN_CLIP_TESTS")), "needs all local models")
    def test_caption_does_not_overwrite_chinese_ocr_or_clip(self):
        from PIL import ImageFont
        from test_ocr import slides

        font = ImageFont.truetype(os.getenv("OCR_TEST_FONT", "C:/Windows/Fonts/msyh.ttc"), 52)
        with TemporaryDirectory() as folder:
            data = slides(Path(folder), ["知识检索"], font)
        frame = self.send("captions=1&semantic=true&ocr=true", data=data)[0]
        self.assertIn("知识检索", frame["ocr"]["text"].replace(" ", ""))
        self.assertEqual("OK", frame["semantic"]["status"])
        self.assertEqual("OK", frame["caption"]["status"])
        self.assertTrue(frame["caption"]["text"])
        self.assertNotEqual(frame["caption"]["model"], frame["semantic"]["model"])
