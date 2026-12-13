"""Local-only Chinese CLIP. Optional imports are delayed until a caller requests a vector."""
from functools import lru_cache
from hashlib import file_digest
import os
from pathlib import Path
from threading import Lock

MODEL = "chinese-clip-vit-base-patch16:int8:f26904860903e70e050b8f48255e5f48401816e9:v1"
WEIGHTS = "a2c2849329eafb24100acec5a9421a39f8cb445296444c5c98855b69e5e7a751"
TOKENIZER = "7dfbf1966ebf99d471c3796e9b457329d2b2182b817e144f1e904b957745c839"
# Serialize each inference, not the entire video: text queries can run between frames.
_guard = Lock()


def verified(folder, filename, expected):
    path = folder / filename
    with path.open("rb") as stream:
        if file_digest(stream, "sha256").hexdigest() != expected:
            raise ValueError("Unexpected model digest")
    return str(path)


class Encoder:
    def __init__(self, folder):
        import onnxruntime as ort
        from tokenizers import Tokenizer

        self.tokenizer = Tokenizer.from_file(verified(folder, "tokenizer.json", TOKENIZER))
        self.tokenizer.enable_truncation(max_length=52)
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.session = ort.InferenceSession(verified(folder, "model_quantized.onnx", WEIGHTS),
                                            sess_options=options, providers=["CPUExecutionProvider"])
        self.run_options = ort.RunOptions()
        self.run_options.only_execute_path_to_fetches = True

    def encode(self, *, text=None, path=None):
        import numpy as np
        from PIL import Image

        tokens = self.tokenizer.encode(text or "")
        pixels = np.zeros((1, 3, 224, 224), dtype=np.float32)
        if path is not None:
            with Image.open(path) as image:
                rgb = image.convert("RGB").resize((224, 224), Image.Resampling.BICUBIC)
                values = np.asarray(rgb, dtype=np.float32) / 255.0
            values -= np.array([0.48145466, 0.4578275, 0.40821073], dtype=np.float32)
            values /= np.array([0.26862954, 0.26130258, 0.27577711], dtype=np.float32)
            pixels[0] = values.transpose(2, 0, 1)
        inputs = {"input_ids": np.asarray([tokens.ids], dtype=np.int64),
                  "attention_mask": np.asarray([tokens.attention_mask], dtype=np.int64),
                  "pixel_values": pixels}
        name = "image_embeds" if path is not None else "text_embeds"
        vector = self.session.run([name], inputs, self.run_options)[0][0]
        length = np.linalg.norm(vector)
        if vector.shape != (512,) or not np.isfinite(length) or length < 1e-8:
            raise ValueError("Invalid embedding")
        return {"status": "OK", "model": MODEL, "vector": (vector / length).tolist()}


@lru_cache(maxsize=1)
def _load(directory):
    return Encoder(Path(directory))


def model():
    directory = os.getenv("MEDIA_CLIP_DIR")
    return _load(directory) if directory else None


def encode_text(query):
    with _guard:
        try:
            encoder = model()
            if encoder is not None:
                return encoder.encode(text=query)
        except Exception:
            # Never include a user's query, media path or runtime exception in the response.
            return {"status": "FAILED"}
        return {"status": "UNAVAILABLE"}


def encode_frames(frames):
    try:
        with _guard:
            encoder = model()
    except Exception:
        encoder = None
    if encoder is None:
        return {frame.ms: {"status": "UNAVAILABLE"} for frame in frames}
    result = {}
    for frame in frames:
        try:
            with _guard:
                result[frame.ms] = encoder.encode(path=frame.path)
        except Exception:
            result[frame.ms] = {"status": "FAILED"}
    return result
