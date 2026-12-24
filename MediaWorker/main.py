"""Internal media worker. Never accepts a remote URL or caller-supplied path."""
import asyncio
import json
from base64 import b64encode
from hmac import compare_digest
import os
from pathlib import Path
from subprocess import TimeoutExpired
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import threading
import re

from fastapi import FastAPI, HTTPException, Query, Request
from starlette.concurrency import run_in_threadpool
from starlette.requests import ClientDisconnect
from starlette.responses import Response

from frames import InvalidVideo, extract
from clips import bounds as clip_bounds, render as render_clip, ClipCancelled, ClipTooLarge

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slot = asyncio.Lock()
query_slot = asyncio.Lock()
MAX_BYTES = 512 * 1024 * 1024


@app.post("/internal/v1/clips")
async def clips(request: Request):
    authorize(request)
    pairs = list(request.query_params.multi_items())
    if len(pairs) != 2 or {k for k, _ in pairs} != {"startMs", "endMs"} or any(not re.fullmatch(r"[0-9]{1,8}", v) for _, v in pairs):
        raise HTTPException(422, "Expected one explicit startMs/endMs range")
    values = dict(pairs)
    start, end = int(values["startMs"]), int(values["endMs"])
    try:
        clip_bounds(start, end)
    except InvalidVideo:
        raise HTTPException(422, "Invalid clip range") from None
    if request.headers.get("content-type", "").split(";")[0].strip().lower() != "video/mp4":
        raise HTTPException(415, "Expected video/mp4")
    if slot.locked():
        raise HTTPException(429, "Worker busy", headers={"Retry-After": "10"})
    async with slot:
        with TemporaryDirectory() as directory:
            source, target = Path(directory)/"input.mp4", Path(directory)/"clip.mp4"
            stop = threading.Event()
            task = None
            try:
                size = 0
                async with asyncio.timeout(180):
                    with source.open("wb") as output:
                        async for chunk in request.stream():
                            size += len(chunk)
                            if size > MAX_BYTES:
                                raise HTTPException(413, "Video too large")
                            await run_in_threadpool(output.write, chunk)
                task = asyncio.create_task(run_in_threadpool(render_clip, source, target, start, end, stop))
                while not task.done():
                    await asyncio.wait({task}, timeout=.2)
                    if not task.done() and await request.is_disconnected():
                        stop.set()
                clip = await task
                return Response(clip.body, media_type="video/mp4", headers={
                    "X-Clip-Version": "CPU_MP4_CLIP_V1", "X-Clip-Start-Ms": str(clip.start_ms),
                    "X-Clip-End-Ms": str(clip.end_ms), "X-Clip-Duration-Ms": str(clip.duration_ms),
                    "X-Content-SHA256": clip.sha256, "Cache-Control": "no-store"})
            except (TimeoutError, TimeoutExpired):
                raise HTTPException(504, "Clip operation timed out") from None
            except (ClientDisconnect, ClipCancelled):
                raise HTTPException(499, "Clip operation cancelled") from None
            except ClipTooLarge:
                raise HTTPException(413, "Clip too large") from None
            except InvalidVideo:
                raise HTTPException(422, "Invalid or unsupported clip") from None
            except FileNotFoundError:
                raise HTTPException(503, "Clip codec unavailable") from None
            finally:
                stop.set()
                if task is not None:
                    while not task.done():
                        try:
                            await asyncio.shield(task)
                        except asyncio.CancelledError:
                            continue
                        except Exception:
                            break


def analyze(path, limit, ocr=False, semantic=False, captions=0):
    duration, frames = extract(path, limit, for_ocr=ocr)
    results = {}
    if ocr:
        from ocr import enrich
        frames, results = enrich(frames, duration, limit)
    vectors = {}
    if semantic:
        from semantic import encode_frames
        vectors = encode_frames(frames)
    descriptions = {}
    if captions:
        from caption import describe
        descriptions = describe(frames, captions)
    return {"durationMs": duration, "frames": [
        {**({"ocr": results[frame.ms]} if ocr else {}),
         **({"semantic": vectors[frame.ms]} if semantic else {}),
         **({"caption": descriptions[frame.ms]} if frame.ms in descriptions else {}),
         "atMs": frame.ms, "dHash": f"{frame.digest:064x}",
         "jpegBase64": b64encode(frame.path.read_bytes()).decode("ascii")}
        for frame in frames
    ]}


def authorize(request: Request):
    token = os.getenv("MEDIA_WORKER_TOKEN", "")
    if not token:
        raise HTTPException(503, "Worker not configured")
    auth = request.headers.get("authorization", "")
    if not compare_digest(auth.encode(), ("Bearer " + token).encode()):
        raise HTTPException(401, "Unauthorized")


def analyze_image(path):
    from PIL import Image
    from semantic import encode_frames
    try:
        with Image.open(path) as image:
            if image.format != "JPEG" or image.width * image.height > 4_194_304:
                raise ValueError("Invalid image")
            image.load()
    except (OSError, ValueError, Image.DecompressionBombError):
        raise HTTPException(422, "Invalid or oversized JPEG") from None
    return encode_frames([SimpleNamespace(ms=0, path=path)])[0]


@app.post("/internal/v1/semantic/image")
async def image_embedding(request: Request):
    authorize(request)
    if request.headers.get("content-type", "").split(";")[0].strip().lower() != "image/jpeg":
        raise HTTPException(415, "Expected image/jpeg")
    if query_slot.locked():
        raise HTTPException(429, "Query busy", headers={"Retry-After": "1"})
    async with query_slot:
        with TemporaryDirectory() as directory:
            path = Path(directory) / "frame.jpg"
            size = 0
            try:
                async with asyncio.timeout(10):
                    with path.open("wb") as output:
                        async for part in request.stream():
                            size += len(part)
                            if size > 3 * 1024 * 1024:
                                raise HTTPException(413, "Image too large")
                            await run_in_threadpool(output.write, part)
            except TimeoutError:
                raise HTTPException(408, "Upload timeout") from None
            result = await run_in_threadpool(analyze_image, path)
    if result["status"] != "OK":
        raise HTTPException(503, "Semantic model unavailable")
    return result


@app.post("/internal/v1/semantic/text")
async def text_embedding(request: Request):
    authorize(request)
    if request.headers.get("content-type", "").split(";")[0].strip().lower() != "text/plain":
        raise HTTPException(415, "Expected text/plain")
    body = bytearray()
    try:
        async with asyncio.timeout(10):
            async for part in request.stream():
                if len(body) + len(part) > 1024:
                    raise HTTPException(413, "Query too large")
                body.extend(part)
        query = body.decode("utf-8").strip()
    except UnicodeDecodeError:
        raise HTTPException(422, "Invalid UTF-8") from None
    except TimeoutError:
        raise HTTPException(408, "Upload timeout") from None
    if not 1 <= len(query) <= 256 or not query.isprintable():
        raise HTTPException(422, "Invalid query")
    from semantic import encode_text
    if query_slot.locked():
        raise HTTPException(429, "Query busy", headers={"Retry-After": "1"})
    async with query_slot:
        result = await run_in_threadpool(encode_text, query)
    if result["status"] != "OK":
        raise HTTPException(503, "Semantic model unavailable")
    return result


@app.post("/internal/v1/rerank")
async def rerank(request: Request):
    authorize(request)
    if request.headers.get("content-type", "").split(";")[0].strip().lower() != "application/json":
        raise HTTPException(415, "Expected application/json")
    if query_slot.locked():
        raise HTTPException(429, "Query busy", headers={"Retry-After": "1"})
    async with query_slot:
        body = bytearray()
        try:
            async with asyncio.timeout(10):
                async for part in request.stream():
                    if len(body) + len(part) > 256 * 1024:
                        raise HTTPException(413, "Request too large")
                    body.extend(part)
            payload = json.loads(body.decode("utf-8"))
        except (UnicodeDecodeError, ValueError, RecursionError):
            raise HTTPException(422, "Invalid JSON") from None
        except TimeoutError:
            raise HTTPException(408, "Upload timeout") from None
        from rerank import MAX_DOCUMENTS, rank
        if not isinstance(payload, dict) or set(payload) != {"query", "documents"}:
            raise HTTPException(422, "Invalid request")
        query, documents = payload["query"], payload["documents"]
        if not isinstance(query, str) or not query.strip() or len(query) > 256 or not query.isprintable():
            raise HTTPException(422, "Invalid query")
        if not isinstance(documents, list) or not 1 <= len(documents) <= MAX_DOCUMENTS or any(
                not isinstance(text, str) or not text.strip() or len(text) > 4096
                or any(ord(char) < 32 and char not in "\n\r\t" for char in text) for text in documents):
            raise HTTPException(422, "Invalid documents")
        result = await run_in_threadpool(rank, query, documents)
    if result["status"] == "BUSY":
        raise HTTPException(429, "Query busy", headers={"Retry-After": "1"})
    if result["status"] != "OK":
        raise HTTPException(503, "Reranker unavailable")
    return result


@app.post("/internal/v1/frames")
async def frames(request: Request, ocr: bool = False, limit: int = Query(60, ge=1, le=60),
                 semantic: bool = False, captions: int = Query(0, ge=0, le=8)):
    authorize(request)
    if request.headers.get("content-type", "").split(";")[0] != "video/mp4":
        raise HTTPException(415, "Expected video/mp4")
    if slot.locked():
        raise HTTPException(429, "Worker busy", headers={"Retry-After": "10"})
    async with slot:
        with TemporaryDirectory() as directory:
            path = Path(directory) / "input.mp4"
            size = 0
            try:
                async with asyncio.timeout(180):
                    with path.open("wb") as output:
                        async for chunk in request.stream():
                            size += len(chunk)
                            if size > MAX_BYTES:
                                raise HTTPException(413, "Video too large")
                            await run_in_threadpool(output.write, chunk)
                return await run_in_threadpool(analyze, path, limit, ocr, semantic, captions)
            except TimeoutError:
                raise HTTPException(408, "Upload timeout") from None
            except TimeoutExpired:
                raise HTTPException(504, "Decoder timeout") from None
            except InvalidVideo:
                raise HTTPException(422, "Invalid or unsupported video") from None
