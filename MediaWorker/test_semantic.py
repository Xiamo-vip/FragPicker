import math
import io
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
from imageio_ffmpeg import get_ffmpeg_exe
from PIL import Image, ImageDraw

import main
import semantic


def shape_video(folder):
    for i, (shape, color) in enumerate([("ellipse", "red"), ("rectangle", "blue")]):
        image = Image.new("RGB", (480, 480), "white")
        getattr(ImageDraw.Draw(image), shape)((50, 50, 430, 430), fill=color)
        image.save(folder / f"{i}.png")
    video = folder / "shapes.mp4"
    subprocess.run([get_ffmpeg_exe(), "-loglevel", "error", "-framerate", "1", "-i",
                    str(folder / "%d.png"), "-c:v", "mpeg4", "-q:v", "2", str(video)], check=True)
    return video


class SemanticTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="clip-test"))
        self.client = self.enterContext(TestClient(main.app))
        self.auth = {"Authorization": "Bearer clip-test"}
        self.text_url = "/internal/v1/semantic/text"
        self.video = Path(__file__).resolve().parents[1] / "Android/app/src/androidTest/assets/player-test.mp4"

    def text(self, data):
        return self.client.post(self.text_url, headers={**self.auth, "Content-Type": "text/plain; charset=utf-8"},
                                content=data)

    def image(self, data, content_type="image/jpeg"):
        return self.client.post("/internal/v1/semantic/image", content=data,
                                headers={**self.auth, "Content-Type": content_type})

    def jpeg(self, size=(100, 80)):
        output = io.BytesIO()
        Image.new("RGB", size, "royalblue").save(output, format="JPEG")
        return output.getvalue()

    def test_image_auth_type_and_bounds_before_model(self):
        self.assertEqual(401, self.client.post("/internal/v1/semantic/image").status_code)
        with patch("semantic.model") as model:
            self.assertEqual(415, self.image(b"", "image/png").status_code)
            self.assertEqual(413, self.image(b"a" * (3 * 1024 * 1024 + 1)).status_code)
            png = io.BytesIO()
            Image.new("RGB", (30, 30), "red").save(png, format="PNG")
            for data in (b"", b"private invalid image", self.jpeg((2049, 2049)),
                         png.getvalue(), self.jpeg()[:-50]):
                response = self.image(data)
                self.assertEqual(422, response.status_code)
                self.assertNotIn("private", response.text)
            model.assert_not_called()

    def test_image_busy_and_unavailable_are_explicit(self):
        with patch.object(main.query_slot, "locked", return_value=True):
            self.assertEqual(429, self.image(self.jpeg()).status_code)
        with patch("semantic.model", return_value=None):
            self.assertEqual(503, self.image(self.jpeg()).status_code)
        with patch("semantic.model", side_effect=ValueError("private model path")):
            response = self.image(self.jpeg())
            self.assertEqual(503, response.status_code)
            self.assertNotIn("private", response.text)

    def test_image_uses_existing_encoder_and_removes_temporary_file(self):
        seen = []
        with patch("semantic.model") as model:
            def encode(**kwargs):
                seen.append(kwargs["path"])
                self.assertTrue(kwargs["path"].is_file())
                return {"status": "OK", "model": "fixture-only", "vector": [1.0] + [0.0]*511}
            model.return_value.encode.side_effect = encode
            response = self.image(self.jpeg())
            self.assertEqual(200, response.status_code)
            self.assertEqual(512, len(response.json()["vector"]))
        self.assertEqual(1, len(seen))
        self.assertFalse(seen[0].exists())

    @unittest.skipUnless(os.getenv("RUN_CLIP_TESTS") == "1", "needs verified local Chinese CLIP")
    def test_actual_cpu_image_route_matches_existing_encoder(self):
        data = self.jpeg()
        response = self.image(data)
        self.assertEqual(200, response.status_code)
        with TemporaryDirectory() as directory:
            path = Path(directory) / "original.jpg"
            path.write_bytes(data)
            direct = semantic.model().encode(path=path)
        self.assertEqual(semantic.MODEL, response.json()["model"])
        self.assertGreater(sum(a*b for a,b in zip(direct["vector"], response.json()["vector"], strict=True)), 0.9999)

    def frames(self, video, query="semantic=true"):
        response = self.client.post("/internal/v1/frames?" + query,
                                    headers={**self.auth, "Content-Type": "video/mp4"}, content=video)
        self.assertEqual(200, response.status_code, response.text[:80])
        return response.json()["frames"]

    def test_text_auth_bounds_and_privacy(self):
        self.assertEqual(401, self.client.post(self.text_url).status_code)
        self.assertEqual(415, self.client.post(self.text_url, headers=self.auth).status_code)
        with patch("semantic.model", side_effect=ValueError("private location")) as model:
            for bad in (b"", b"\xff", "  ", "a\x00b", "测" * 257):
                self.assertEqual(422, self.text(bad).status_code)
            self.assertEqual(413, self.text(b"a" * 1025).status_code)
            with patch.object(main.query_slot, "locked", return_value=True):
                self.assertEqual(429, self.text("中文").status_code)
            model.assert_not_called()
            response = self.text("private query")
            self.assertEqual(503, response.status_code)
            self.assertNotIn("private", response.text)

    def test_optional_and_failure_preserves_frames(self):
        video = self.video.read_bytes()
        with patch("semantic.model", return_value=None) as model:
            original = self.frames(video, "")
            self.assertNotIn("semantic", original[0])
            model.assert_not_called()
            missing = self.frames(video)
            self.assertEqual({"status": "UNAVAILABLE"}, missing[0].pop("semantic"))
            self.assertEqual(original[0], missing[0])
        with patch("semantic.model") as model:
            model.return_value.encode.side_effect = RuntimeError("private frame")
            with patch("ocr.engine", side_effect=ImportError()):
                frame = self.frames(video, "semantic=true&ocr=true")[0]
            self.assertEqual({"status": "FAILED"}, frame["semantic"])
            self.assertIn("ocr", frame)
            self.assertTrue(frame["jpegBase64"])

    def test_wrong_weights_never_loaded(self):
        with TemporaryDirectory() as directory:
            folder = Path(directory)
            (folder / "model_quantized.onnx").write_bytes(b"incomplete")
            with self.assertRaises(ValueError):
                semantic.verified(folder, "model_quantized.onnx", semantic.WEIGHTS)

    @unittest.skipUnless(os.getenv("RUN_CLIP_TESTS") == "1", "needs verified local Chinese CLIP")
    def test_cpu_chinese_query_ranks_silent_shapes_without_ocr(self):
        with TemporaryDirectory() as directory:
            folder = Path(directory)
            frames = self.frames(shape_video(folder).read_bytes())
        self.assertEqual([0, 1000], [frame["atMs"] for frame in frames])
        for expected, query in enumerate(("红色的圆形", "蓝色的正方形")):
            response = self.text(query)
            self.assertEqual(200, response.status_code)
            text = response.json()
            scores = []
            for frame in frames:
                self.assertNotIn("ocr", frame)
                visual = frame["semantic"]
                for entry in (text, visual):
                    self.assertEqual("OK", entry["status"])
                    self.assertEqual(semantic.MODEL, entry["model"])
                    self.assertEqual(512, len(entry["vector"]))
                    self.assertAlmostEqual(1.0, math.hypot(*entry["vector"]), places=5)
                scores.append(sum(a*b for a, b in zip(text["vector"], visual["vector"], strict=True)))
            print(f"CLIP query {expected}: {scores}")
            self.assertGreater(scores[expected], scores[1-expected])

    @unittest.skipUnless(os.getenv("RUN_CLIP_TESTS") == "1", "needs verified local Chinese CLIP")
    def test_chart_type_without_labels(self):
        # Same data and color in the first two charts: matching color alone is insufficient.
        with TemporaryDirectory() as directory:
            vectors = []
            for style in ("bar", "line", "pie"):
                image = Image.new("RGB", (640, 480), "white")
                draw = ImageDraw.Draw(image)
                if style == "pie":
                    for a, b, color in [(0, 90, "red"), (90, 270, "royalblue"), (270, 360, "gold")]:
                        draw.pieslice((130, 50, 510, 430), a, b, fill=color)
                else:
                    draw.line([(60, 30), (60, 420), (600, 420)], fill="black", width=4)
                    points = [(110+i*70, y) for i, y in enumerate([350, 220, 285, 120, 200, 140, 60])]
                    if style == "line":
                        draw.line(points, fill="royalblue", width=7)
                        for x, y in points:
                            draw.ellipse((x-8, y-8, x+8, y+8), fill="royalblue")
                    else:
                        for x, y in points:
                            draw.rectangle((x-22, y, x+22, 418), fill="royalblue")
                path = Path(directory) / "chart.jpg"
                image.save(path)
                vectors.append(semantic.model().encode(path=path)["vector"])
        for expected, query in enumerate(("柱状图", "折线图", "饼图")):
            text = self.text(query).json()["vector"]
            scores = [sum(a*b for a, b in zip(text, vector, strict=True)) for vector in vectors]
            print(f"CLIP chart {expected}: {scores}")
            self.assertGreater(scores[expected], max(s for i, s in enumerate(scores) if i != expected))
