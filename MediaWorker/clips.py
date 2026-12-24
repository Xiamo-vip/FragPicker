"""CPU-only, bounded edits of an existing local MP4. Never synthesize missing audio."""
from dataclasses import dataclass
import hashlib
import re
import subprocess
from tempfile import TemporaryFile
import time

from imageio_ffmpeg import get_ffmpeg_exe
from frames import InvalidVideo

MAX_DURATION_MS = 120_000
MAX_SOURCE_MS = 14_400_000
MAX_CLIP_BYTES = 16 * 1024 * 1024


class ClipCancelled(Exception):
    pass


class ClipTooLarge(Exception):
    pass


@dataclass(frozen=True)
class Clip:
    start_ms: int
    end_ms: int
    duration_ms: int
    sha256: str
    body: bytes


def bounds(start, end):
    if type(start) is not int or type(end) is not int or not 0 <= start < end <= MAX_SOURCE_MS or not 250 <= end-start <= MAX_DURATION_MS:
        raise InvalidVideo("Invalid clip range")


def execute(args, stop, timeout, output=None, max_bytes=MAX_CLIP_BYTES, log=None):
    if stop.is_set():
        raise ClipCancelled()
    p = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                         stderr=log if log is not None else subprocess.DEVNULL,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    deadline = time.monotonic()+timeout
    try:
        while p.poll() is None:
            if stop.is_set():
                raise ClipCancelled()
            if time.monotonic() >= deadline:
                raise subprocess.TimeoutExpired("clip decoder", timeout)
            if output is not None and output.exists() and output.stat().st_size > max_bytes:
                raise ClipTooLarge()
            if log is not None and log.tell() > 512 * 1024:
                raise InvalidVideo("Invalid metadata")
            time.sleep(.025)
        if p.returncode:
            raise InvalidVideo("Clip decoder failed")
    finally:
        if p.poll() is None:
            p.kill()
            p.wait()  # Do not delete inputs while the owned child is still live.


def probe(path, stop):
    args = [get_ffmpeg_exe(), "-nostdin", "-hide_banner", "-nostats", "-threads", "2",
            "-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0", "-i", str(path),
            "-map", "0:V:0", "-frames:v", "1", "-an", "-sn", "-dn", "-f", "null", "-"]
    with TemporaryFile() as log:
        execute(args, stop, 15, log=log)
        log.seek(0)
        text = log.read(512 * 1024+1).decode("utf8", errors="replace")
    m = re.search(r"^\s*Duration: (\d+):(\d+):([\d.]+)", text, re.M)
    if not m:
        raise InvalidVideo("Missing video duration")
    h, minute, sec = map(float, m.groups())
    duration = round((3600*h+60*minute+sec)*1000)
    if not 0 < duration <= MAX_SOURCE_MS:
        raise InvalidVideo("Invalid video duration")
    return duration, bool(re.search(r"^\s*Stream #.*Audio:", text, re.M))


def render(source, target, start, end, stop):
    bounds(start, end)
    if source.resolve() == target.resolve() or source.is_symlink() or target.exists():
        raise InvalidVideo("Invalid clip paths")
    with source.open("rb") as f:
        if f.read(8)[4:8] != b"ftyp":
            raise InvalidVideo("Expected MP4")
    duration, _ = probe(source, stop)
    if end > duration:
        raise InvalidVideo("Clip exceeds source duration")
    span = (end-start)/1000
    # Retain decoder preroll so the FPS filter can hold the actual preceding source frame
    # at a non-keyframe start, including low-frame-rate slides. Trim before encoding.
    args = [get_ffmpeg_exe(), "-nostdin", "-hide_banner", "-loglevel", "fatal", "-nostats",
            "-filter_threads", "1", "-threads", "2", "-protocol_whitelist", "file",
            "-ss", f"{start/1000:.3f}", "-noaccurate_seek", "-f", "mov", "-enable_drefs", "0", "-i", str(source),
            "-map", "0:V:0", "-map", "0:a:0?", "-sn", "-dn", "-map_metadata", "-1", "-map_chapters", "-1",
            "-vf", "fps=fps=30:start_time=0:round=down,scale=w='min(1280,iw)':h='min(720,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,"
                    f"trim=duration={span:.3f},setpts=PTS-STARTPTS",
            "-af", f"atrim=start=0:duration={span:.3f},asetpts=PTS-STARTPTS",
            "-t", f"{span:.3f}", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
            "-maxrate", "900k", "-bufsize", "1800k", "-pix_fmt", "yuv420p", "-threads", "2",
            "-c:a", "aac", "-b:a", "96k", "-metadata:s:v:0", "rotate=0", "-movflags", "+faststart",
            "-fs", str(MAX_CLIP_BYTES), "-f", "mp4", str(target)]
    try:
        execute(args, stop, 180, target)
        if not target.is_file() or not 32 <= target.stat().st_size <= MAX_CLIP_BYTES:
            raise ClipTooLarge()
        actual, _ = probe(target, stop)
        if abs(actual-(end-start)) > 200:
            raise InvalidVideo("Incomplete clip")
        if stop.is_set():
            raise ClipCancelled()
        body = target.read_bytes()
        return Clip(start, end, actual, hashlib.sha256(body).hexdigest(), body)
    finally:
        # This is our single known output file, never a caller-supplied tree.
        target.unlink(missing_ok=True)
