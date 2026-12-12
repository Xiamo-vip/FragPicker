"""Local PP-OCR via ONNX. No model download or cloud fallback at runtime."""
from functools import lru_cache
from importlib.metadata import version
import logging
import math

from frames import choose

logger = logging.getLogger(__name__)


@lru_cache(maxsize=1)
def engine():
    from rapidocr_onnxruntime import RapidOCR
    return RapidOCR(intra_op_num_threads=2, inter_op_num_threads=1), version("rapidocr-onnxruntime")


def recognize(model, path):
    rows, _ = model(path.read_bytes())
    lines = []
    for box, text, score in rows or ():
        score = float(score)
        text = text.strip()
        if not text or not 0.5 <= score <= 1:
            continue
        if len(box) != 4 or not all(math.isfinite(v) for point in box for v in point):
            raise ValueError("invalid OCR geometry")
        lines.append({"text": text, "confidence": round(score, 4),
                      "polygon": [[round(x), round(y)] for x, y in box]})
    return {"status": "OK" if lines else "EMPTY",
            "text": "\n".join(line["text"] for line in lines), "lines": lines}


def enrich(candidates, duration, limit):
    results = {}
    try:
        model, runtime = engine()
    except Exception as exc:
        logger.warning("OCR initialization failed: %s", type(exc).__name__)
        return choose(candidates, duration, limit), {
            frame.ms: {"status": "UNAVAILABLE"} for frame in candidates
        }
    for frame in candidates:
        try:
            result = recognize(model, frame.path)
        except Exception as exc:
            logger.warning("OCR inference failed: %s", type(exc).__name__)
            result = {"status": "FAILED"}
        result["engine"] = "PP-OCR/rapidocr-onnxruntime@" + runtime
        results[frame.ms] = result

    # Preserve newly appearing words even when the visual layout barely changes.
    changes = {}
    previous = set()
    for frame in candidates:
        lines = {line["text"] for line in results[frame.ms].get("lines", [])}
        changes[frame.ms] = min(10, len(lines - previous)) * 12
        previous = lines
    selected = choose(candidates, duration, limit,
                      priority=lambda f: f.change + changes[f.ms],
                      text=lambda f: results[f.ms].get("text", ""))
    return selected, results
