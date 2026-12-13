"""Optional CPU-only SmolVLM inference. No remote code, URLs or caller-supplied prompts."""
from functools import lru_cache
import logging
import os
from pathlib import Path
from time import monotonic

from semantic import verified

MODEL = "smolvlm-256m-instruct:int8:d039ab0d4b9311b617e8ffec1d06c8464364aeb3:v1"
FILES = {
    "tokenizer.json": "5ece781dc8d2b2f3e2f289ca0ae50b17cfc27dd27bfe7971bb8241e0b964331a",
    "embed_tokens_int8.onnx": "4b919b829fe2bf225e42431230c56891116f0149e5170e36c99bcc0cfae0d2ef",
    "vision_encoder_int8.onnx": "d534ab668d3563e6d1d809bbbf1ff18308ded48651178614dbcc4a1de13d16f7",
    "decoder_model_merged_int8.onnx": "306fad6cec3b5b7613600b74abf1e410fa50000fbc81292c0d083bd8d85b5fe2"
}
log = logging.getLogger(__name__)
MAX_TOKENS = 48
MAX_SECONDS = 90


class Captioner:
    def __init__(self, folder):
        import onnxruntime as ort
        from tokenizers import Tokenizer

        paths = {name: verified(folder, name, digest) for name, digest in FILES.items()}
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")

        def session(name):
            return ort.InferenceSession(paths[name + "_int8.onnx"], sess_options=options,
                                        providers=["CPUExecutionProvider"])

        self.tokenizer = Tokenizer.from_file(paths["tokenizer.json"])
        self.embed = session("embed_tokens")
        self.vision = session("vision_encoder")
        self.decoder = session("decoder_model_merged")
        # A single global 512px view: 32x32 patches after 4x4 pixel shuffle give 64 image tokens.
        marker = "<fake_token_around_image>"
        prompt = ("<|im_start|>User:" + marker + "<global-img>" + "<image>" * 64 + marker
                  + "Describe this image in one sentence.<end_of_utterance>\nAssistant:")
        self.prompt = self.tokenizer.encode(prompt, add_special_tokens=False).ids
        self.stop = {2, self.tokenizer.token_to_id("<end_of_utterance>")}

    def generate(self, path, deadline):
        import numpy as np
        from PIL import Image

        with Image.open(path) as image:
            rgb = image.convert("RGB").resize((512, 512), Image.Resampling.LANCZOS)
            pixels = np.asarray(rgb, dtype=np.float32).transpose(2, 0, 1) / 127.5 - 1
        features = self.vision.run(None, {
            "pixel_values": pixels[None, None],
            "pixel_attention_mask": np.ones((1, 1, 512, 512), dtype=np.bool_),
        })[0]
        ids = np.asarray([self.prompt], dtype=np.int64)
        embeds = self.embed.run(None, {"input_ids": ids})[0]
        embeds[ids == self.tokenizer.token_to_id("<image>")] = features.reshape(64, 576)

        cache = {f"past_key_values.{layer}.{kind}": np.empty((1, 3, 0, 64), dtype=np.float32)
                 for layer in range(30) for kind in ("key", "value")}
        tokens = []
        past = 0
        for _ in range(MAX_TOKENS):
            if monotonic() >= deadline:
                raise TimeoutError()
            length = past + embeds.shape[1]
            outputs = self.decoder.run(None, {
                **cache, "inputs_embeds": embeds,
                "attention_mask": np.ones((1, length), dtype=np.int64),
                "position_ids": np.arange(past, length, dtype=np.int64)[None],
            })
            token = int(np.argmax(outputs[0][0, -1]))
            if token in self.stop:
                break
            tokens.append(token)
            if len(tokens) > 3 and self.tokenizer.decode([token]).endswith((".", "!", "?")):
                break
            cache = {meta.name.replace("present.", "past_key_values."): value
                     for meta, value in zip(self.decoder.get_outputs()[1:], outputs[1:], strict=True)}
            past = length
            embeds = self.embed.run(None, {"input_ids": np.array([[token]], dtype=np.int64)})[0]
        else:
            raise ValueError("Incomplete caption")
        text = " ".join(self.tokenizer.decode(tokens, skip_special_tokens=True).split())
        if not text or not text.isprintable() or len(text) > 512:
            raise ValueError("No usable caption")
        return text


@lru_cache(maxsize=1)
def _load(directory):
    return Captioner(Path(directory))


def select(frames, limit):
    """Choose distinct frames near equally spaced timestamps, including both ends."""
    count = min(len(frames), limit)
    if count <= 0:
        return []
    first, last = frames[0].ms, frames[-1].ms
    if count == 1:
        return [min(frames, key=lambda f: abs(2 * f.ms - first - last))]
    chosen = []
    start = 0
    for i in range(count):
        target = first + (last - first) * i / (count - 1)
        # Reserve at least one candidate per remaining position, even for uneven scenes.
        stop = len(frames) - (count - i - 1)
        pos = min(range(start, stop), key=lambda j: abs(frames[j].ms - target))
        chosen.append(frames[pos])
        start = pos + 1
    return chosen


def describe(frames, limit):
    selected = select(frames, limit)
    if not selected:
        return {}
    directory = os.getenv("MEDIA_CAPTION_DIR")
    deadline = monotonic() + MAX_SECONDS
    try:
        model = _load(directory) if directory else None
    except Exception as exc:
        log.warning("Caption initialization failed: %s", type(exc).__name__)
        model = None
    if model is None:
        return {frame.ms: {"status": "UNAVAILABLE"} for frame in selected}
    results = {}
    for frame in selected:
        try:
            if monotonic() >= deadline:
                raise TimeoutError()
            text = model.generate(frame.path, deadline)
            results[frame.ms] = {"status": "OK", "model": MODEL, "text": text}
        except Exception as exc:
            log.warning("Caption inference failed: %s", type(exc).__name__)
            results[frame.ms] = {"status": "FAILED"}
    return results
