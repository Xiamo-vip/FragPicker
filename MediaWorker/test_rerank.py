import asyncio
import json
import math
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import time
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
import main
import rerank


class RerankTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="test-only-reranker", MEDIA_RERANK_DIR="test-model"))
        self.client = self.enterContext(TestClient(main.app))
        self.headers = {"Authorization": "Bearer test-only-reranker"}
        self.url = "/internal/v1/rerank"

    def post(self, **kwargs):
        return self.client.post(self.url, headers=self.headers, **kwargs)

    def test_auth_and_content_type_before_model(self):
        with patch("rerank.rank") as rank:
            self.assertEqual(401, self.client.post(self.url).status_code)
            self.assertEqual(415, self.post(content="private").status_code)
            with patch.dict(os.environ, MEDIA_WORKER_TOKEN=""):
                self.assertEqual(503, self.post(json={}).status_code)
            rank.assert_not_called()

    def test_invalid_json_and_stream_size(self):
        self.headers["Content-Type"] = "application/json"
        with patch("rerank.rank") as rank:
            for content in [b"\xff", b"{", b"[" * 1100]:
                self.assertEqual(422, self.post(content=content).status_code)
            response = self.post(content=b" " * (256 * 1024 + 1))
            self.assertEqual(413, response.status_code)
            rank.assert_not_called()

    def test_request_fields_and_bounds(self):
        good = {"query": "如何避免缓存击穿？", "documents": ["使用互斥锁。"]}
        invalid = [[], None, {}, {**good, "userId": 123},
                   *[{**good, "query": q} for q in [True, 4, None, " ", "a" * 257, "a\n"]],
                   *[{**good, "documents": d} for d in [None, "text", [], ["x"] * 17,
                      [False], [None], [" "], ["x" * 4097], ["x\x00"]]]]
        with patch("rerank.rank") as rank:
            for payload in invalid:
                self.headers["Content-Type"] = "application/json"
                self.assertEqual(422, self.post(content=json.dumps(payload)).status_code, repr(payload)[:80])
            rank.assert_not_called()

    def test_ordered_indices_preserve_duplicates_and_multiline_evidence(self):
        documents = ["代码\n if (true) {}", "重复", "重复"]
        expected = {"status": "OK", "model": rerank.MODEL,
                    "items": [{"index": i, "score": score} for i, score in enumerate([.2, .9, .9])]}
        with patch("rerank.rank", return_value=expected) as rank:
            response = self.post(json={"query": "中文", "documents": documents})
            self.assertEqual(200, response.status_code)
            self.assertEqual(expected, response.json())
            rank.assert_called_once_with("中文", documents)

    def test_busy_does_not_start_model(self):
        with patch.object(main.query_slot, "locked", return_value=True), patch("rerank.rank") as rank:
            response = self.post(json={"query": "中文", "documents": ["证据"]})
            self.assertEqual(429, response.status_code)
            self.assertEqual("1", response.headers["retry-after"])
            rank.assert_not_called()

    def test_unconfigured_and_failed_are_explicit_not_fabricated(self):
        with patch.dict(os.environ, MEDIA_RERANK_DIR=""):
            self.assertEqual({"status": "UNAVAILABLE"}, rerank.rank("private", ["private"]))
            self.assertEqual(503, self.post(json={"query": "private", "documents": ["private"]}).status_code)
        with patch("rerank._load", side_effect=ValueError("private path and query")):
            response = self.post(json={"query": "private", "documents": ["private"]})
            self.assertEqual(503, response.status_code)
            self.assertNotIn("private", response.text)

    def test_direct_lock_released_on_failure(self):
        rerank._guard.acquire()
        try:
            self.assertEqual({"status": "BUSY"}, rerank.rank("q", ["d"]))
        finally:
            rerank._guard.release()
        with patch("rerank._load", side_effect=RuntimeError("test")):
            self.assertEqual({"status": "FAILED"}, rerank.rank("q", ["d"]))
        self.assertTrue(rerank._guard.acquire(blocking=False))
        rerank._guard.release()

    def test_reject_invalid_model_scores(self):
        for scores in [[], [math.nan], [math.inf], [-.1], [1.1]]:
            with patch("rerank._load") as load:
                load.return_value.score.return_value = scores
                self.assertEqual({"status": "FAILED"}, rerank.rank("q", ["d"]))

    def test_score_mapping_and_deadline(self):
        with patch("rerank._load") as load:
            load.return_value.score.return_value = [.1, .8]
            before = time.monotonic()
            result = rerank.rank("q", ["a", "b"], 2)
            args = load.return_value.score.call_args.args
            self.assertEqual(("q", ["a", "b"]), args[:2])
            self.assertTrue(before + 2 <= args[2] <= time.monotonic() + 2)
            self.assertEqual([0, 1], [item["index"] for item in result["items"]])

    def test_deadline_prevents_any_inference(self):
        encoder = object.__new__(rerank.Reranker)
        self.assertRaises(TimeoutError, encoder.score, "q", ["d"], time.monotonic() - 1)

    def test_model_files_require_pinned_digests(self):
        with TemporaryDirectory() as folder:
            Path(folder, "tokenizer.json").write_text("{}")
            self.assertRaises(ValueError, rerank.Reranker, Path(folder))

    def test_slot_covers_slow_model_work(self):
        async def scenario():
            with patch("main.run_in_threadpool") as run:
                started, release = asyncio.Event(), asyncio.Event()
                async def slow(*args):
                    started.set()
                    await release.wait()
                    return {"status": "FAILED"}
                run.side_effect = slow
                class Request:
                    headers = {**self.headers, "authorization": self.headers["Authorization"],
                               "content-type": "application/json"}
                    async def stream(self):
                        yield b'{"query":"q","documents":["d"]}'
                task = asyncio.create_task(main.rerank(Request()))
                await started.wait()
                try:
                    with self.assertRaises(main.HTTPException) as error:
                        await main.rerank(Request())
                    self.assertEqual(429, error.exception.status_code)
                finally:
                    release.set()
                    with self.assertRaises(main.HTTPException):
                        await task
        asyncio.run(scenario())
