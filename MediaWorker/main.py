"""Internal media worker. Never accepts a remote URL or caller-supplied path."""
import asyncio
from base64 import b64encode
from hmac import compare_digest
import os
from pathlib import Path
from subprocess import TimeoutExpired
from tempfile import TemporaryDirectory

from fastapi import FastAPI, HTTPException, Query, Request
from starlette.concurrency import run_in_threadpool

from frames import InvalidVideo, extract

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slot = asyncio.Lock()
MAX_BYTES = 512 * 1024 * 1024


def analyze(path, limit, ocr=False):
    duration, frames = extract(path, limit, for_ocr=ocr)
    results = {}
    if ocr:
        from ocr import enrich
        frames, results = enrich(frames, duration, limit)
    return {"durationMs": duration, "frames": [
        {**({"ocr": results[frame.ms]} if ocr else {}),
         "atMs": frame.ms, "dHash": f"{frame.digest:064x}",
         "jpegBase64": b64encode(frame.path.read_bytes()).decode("ascii")}
        for frame in frames
    ]}


@app.post("/internal/v1/frames")
async def frames(request: Request, ocr: bool = False, limit: int = Query(60, ge=1, le=60)):
    token = os.getenv("MEDIA_WORKER_TOKEN", "")
    if not token:
        raise HTTPException(503, "Worker not configured")
    auth = request.headers.get("authorization", "")
    if not compare_digest(auth.encode(), ("Bearer " + token).encode()):
        raise HTTPException(401, "Unauthorized")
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
                return await run_in_threadpool(analyze, path, limit, ocr)
            except TimeoutError:
                raise HTTPException(408, "Upload timeout") from None
            except TimeoutExpired:
                raise HTTPException(504, "Decoder timeout") from None
            except InvalidVideo:
                raise HTTPException(422, "Invalid or unsupported video") from None
