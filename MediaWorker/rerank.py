"""Opt-in, pinned local cross-encoder. No network access or model download at runtime."""
from functools import lru_cache
import math
import os
from pathlib import Path
from threading import Lock, Timer
import time

from semantic import verified

REVISION = "cbd4c47f870c4bb77534e06b8853de9c6e958b82"
MODEL = "Xenova/bge-reranker-base:" + REVISION + ":int8:v1"
FILES = {
    "model_quantized.onnx": "dd98f3e67837d23210a6b7550c08cced4f61845b940ac45be3565840a10f3244",
    "tokenizer.json": "48564c5c7d3fa64d85d95e65414a542385f88b0f128fd8d4163fd7a57f2be05c",
}
MAX_DOCUMENTS = 16
_guard = Lock()


class Reranker:
    def __init__(self, folder):
        import onnxruntime as ort
        from tokenizers import Tokenizer

        self.tokenizer = Tokenizer.from_file(verified(folder, "tokenizer.json", FILES["tokenizer.json"]))
        # Keep the complete short query; truncate only evidence, never silently drop the query.
        self.tokenizer.enable_truncation(max_length=512, strategy="only_second")
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.session = ort.InferenceSession(verified(folder, "model_quantized.onnx", FILES["model_quantized.onnx"]),
                                            sess_options=options, providers=["CPUExecutionProvider"])
        if {item.name for item in self.session.get_inputs()} != {"input_ids", "attention_mask"}:
            raise ValueError("Unexpected model inputs")

    def score(self, query, documents, deadline):
        import numpy as np
        import onnxruntime as ort

        scores = []
        for document in documents:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("Inference deadline")
            tokens = self.tokenizer.encode(query, pair=document)
            inputs = {"input_ids": np.asarray([tokens.ids], dtype=np.int64),
                      "attention_mask": np.asarray([tokens.attention_mask], dtype=np.int64)}
            options = ort.RunOptions()
            timer = Timer(remaining, lambda: setattr(options, "terminate", True))
            timer.daemon = True
            timer.start()
            try:
                logits = self.session.run(["logits"], inputs, options)[0]
            finally:
                timer.cancel()
                timer.join()
            if time.monotonic() >= deadline:
                raise TimeoutError("Inference deadline")
            if logits.shape != (1, 1) or not np.isfinite(logits).all():
                raise ValueError("Invalid model output")
            logit = float(logits[0, 0])
            # A bounded ranking score, NOT a calibrated probability of evidence support.
            scores.append(1 / (1 + math.exp(-max(-80, min(80, logit)))))
        return scores


@lru_cache(maxsize=1)
def _load(directory):
    return Reranker(Path(directory))


def rank(query, documents, timeout_seconds=10):
    directory = os.getenv("MEDIA_RERANK_DIR")
    if not directory:
        return {"status": "UNAVAILABLE"}
    if not _guard.acquire(blocking=False):
        return {"status": "BUSY"}
    try:
        # Includes cold loading in the request budget; ORT session construction itself cannot
        # be interrupted. The slot stays occupied until it finishes, so no orphan jobs accumulate.
        deadline = time.monotonic() + timeout_seconds
        scores = _load(directory).score(query, documents, deadline)
        if len(scores) != len(documents) or any(not math.isfinite(s) or not 0 <= s <= 1 for s in scores):
            raise ValueError("Invalid scores")
        return {"status": "OK", "model": MODEL,
                "items": [{"index": i, "score": s} for i, s in enumerate(scores)]}
    except Exception:
        # No query, evidence text, token, absolute model path or native exception in the response.
        return {"status": "FAILED"}
    finally:
        _guard.release()
