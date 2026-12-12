"""Bounded CPU sampling of local, self-contained MP4 files."""
from dataclasses import dataclass
from pathlib import Path
import re
import subprocess

from imageio_ffmpeg import get_ffmpeg_exe
from PIL import Image, ImageChops


class InvalidVideo(ValueError):
    pass


@dataclass(frozen=True)
class Candidate:
    ms: int
    path: Path
    digest: int
    rgb: tuple[int, int, int]
    change: float
    thumbnail: Image.Image | None = None


def fingerprint(path, for_ocr):
    with Image.open(path) as image:
        rgb = image.convert("RGB").resize((1, 1)).getpixel((0, 0))
        luminance = image.convert("L")
        gray_preview = luminance.resize((160, 90)) if for_ocr else None
        gray = luminance.resize((17, 16))
        bits = 0
        for y in range(16):
            for x in range(16):
                bits = (bits << 1) | (gray.getpixel((x, y)) > gray.getpixel((x + 1, y)))
        return bits, rgb, gray_preview


def distance(a, b):
    # Include colour: flat slides of different colours all have zero dHash.
    return (a.digest ^ b.digest).bit_count() + max(abs(x-y) for x, y in zip(a.rgb, b.rgb)) / 3


def choose(frames, duration, limit, *, priority=lambda f: f.change, text=None):
    def duplicate(a, b):
        if distance(a, b) > 8:
            return False
        if text is not None:
            return text(a) == text(b)
        if a.thumbnail is not None and b.thumbnail is not None:
            histogram = ImageChops.difference(a.thumbnail, b.thumbnail).histogram()
            return sum(histogram[32:]) < 8
        return True

    groups = [[] for _ in range(limit)]
    for frame in frames:
        groups[min(limit - 1, frame.ms * limit // duration)].append(frame)
    kept = []
    for group in groups:
        for frame in sorted(group, key=priority, reverse=True):
            if not any(duplicate(frame, old) for old in kept):
                kept.append(frame)
                break
    if len(kept) < limit:
        for frame in sorted(frames, key=priority, reverse=True):
            if len(kept) == limit:
                break
            if not any(duplicate(frame, old) for old in kept):
                kept.append(frame)
    return sorted(kept, key=lambda f: f.ms)


def extract(video: Path, limit: int, *, for_ocr=False):
    if not 1 <= limit <= 60:
        raise ValueError("limit")
    command = [get_ffmpeg_exe(), "-nostdin", "-hide_banner", "-nostats",
               "-filter_threads", "1", "-threads", "2", "-protocol_whitelist", "file",
               "-f", "mov", "-enable_drefs", "0", "-i", str(video), "-map", "0:V:0",
               "-an", "-sn", "-dn"]

    def run(args, timeout):
        result = subprocess.run(command + args, stdout=subprocess.DEVNULL,
                                stderr=subprocess.PIPE, timeout=timeout)
        if result.returncode:
            raise InvalidVideo("decode failed")
        return result.stderr.decode("utf8", errors="replace")

    probe = run(["-frames:v", "1", "-f", "null", "-"], 15)
    match = re.search(r"^\s*Duration: (\d+):(\d+):([\d.]+)", probe, re.M)
    if not match:
        raise InvalidVideo("missing duration")
    h, m, sec = map(float, match.groups())
    duration = round((h * 3600 + m * 60 + sec) * 1000)
    if not 0 < duration <= 14_400_000:
        raise InvalidVideo("invalid duration")
    # Bound temporary files; min interval applies even for high-motion video.
    gap = max(0.25, duration / 350_000)
    filters = (f"setpts=PTS-STARTPTS,select='isnan(prev_selected_t)+gte(t-prev_selected_t,{gap})',"
               "scale=w='min(1280,iw)':h='min(1280,ih)':force_original_aspect_ratio=decrease:"
               "force_divisible_by=2,showinfo")
    log = run(["-vf", filters, "-fps_mode", "vfr", "-frames:v", "360",
               "-threads", "1", "-q:v", "3", str(video.parent / "%04d.jpg")], 300)
    timestamps = re.findall(r"^\[Parsed_showinfo_\d+ @ [^]]+\]\s+n:\s*\d+.*?pts_time:\s*([\d.eE+-]+)", log, re.M)
    images = sorted(video.parent.glob("*.jpg"))
    if not images or len(images) != len(timestamps):
        raise InvalidVideo("missing frame timestamps")
    frames = []
    for image, stamp in zip(images, timestamps):
        ms = round(float(stamp) * 1000)
        digest, rgb, preview = fingerprint(image, for_ocr)
        current = Candidate(ms, image, digest, rgb, 0)
        change = distance(current, frames[-1]) if frames else 0
        frames.append(Candidate(ms, image, digest, rgb, change, preview))
    return duration, choose(frames, duration, min(60, limit * 2) if for_ocr else limit)
