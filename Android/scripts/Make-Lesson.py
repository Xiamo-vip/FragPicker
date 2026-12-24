"""Build the silent, bundled Python lesson with FFmpeg on Windows (no media inputs)."""

from decimal import Decimal
import math
import os
from pathlib import Path
import random
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
FFMPEG = ROOT / ".tools/media-env/Lib/site-packages/imageio_ffmpeg/binaries/ffmpeg-win-x86_64-v9.0.2.exe"
OUTPUT = ROOT / "Android/app/src/main/assets/lesson/float.mp4"
WORK = ROOT / ".fragpicker-runtime/contest-lesson"
FONTS = (Path(os.environ.get("WINDIR", "C:/Windows")) / "Fonts").as_posix().replace(":", r"\:")
FPS = 24
SECONDS = 8
WHITE, MINT, LILAC = "F5FAFF", "62F5DB", "BDBAFF"

# Display each expression exactly as in the interactive Python console.
LESSON = [
    ("为什么 0.1 + 0.2 不等于 0.3？", "", "0.1 + 0.2", 0.1 + 0.2,
     f"直接用 == 比较，结果是 {0.1 + 0.2 == 0.3}。"),
    ("0.1 的二进制表示无限循环", "", "format(0.1, '.17f')", format(0.1, ".17f"),
     "浮点数只能存有限位，0.1 会被舍入。"),
    ("比较近似值，用 math.isclose", "import math", "math.isclose(0.1 + 0.2, 0.3)",
     math.isclose(0.1 + 0.2, 0.3), "误差在允许范围内，就返回 True。"),
    ("精确相加：从字符串构造 Decimal", "from decimal import Decimal",
     "Decimal('0.1') + Decimal('0.2')", Decimal("0.1") + Decimal("0.2"),
     "带引号的 '0.1' 不会先转成浮点数。"),
]
DURATION = SECONDS * len(LESSON)


def layout(work):
    # Render the static sky and rounded console once, then reuse that frame.
    distance = "hypot(max(abs(X-640)-548,0),max(abs(Y-362)-116,0))"
    channels = [
        f"{ch}='st(0,{distance});if(lt(ld(0),26),{fill},if(lt(ld(0),28),{rim},{ch}(X,Y)))'"
        for ch, fill, rim in zip("rgb", (7, 15, 38), (63, 85, 139))
    ]
    filters = ["format=gbrp", "geq=" + ":".join(channels), "format=yuv420p"]

    def box(x, y, w, h, color, enable=""):
        filters.append(f"drawbox=x={x}:y={y}:w={w}:h={h}:c=0x{color}:t=fill{enable}")

    def label(text, x, y, size, color=WHITE, font="msyhbd.ttc", enable=""):
        # Text files avoid quoting Python syntax as FFmpeg filter expressions.
        path = work / f"label-{len(filters)}.txt"
        path.write_text(text, encoding="utf-8")
        filters.append(
            f"drawtext=fontfile='{FONTS}/{font}':textfile={path.name}:fontsize={size}:"
            f"fontcolor=0x{color}:x={x}:y={y}-text_h/2{enable}"
        )

    def sparkle(x, y, radius, color):
        for a, b in [(1, radius), (2, radius // 2), (3, radius // 3)]:
            box(x - a, y - b, 2 * a, 2 * b, color)
            box(x - b, y - a, 2 * b, 2 * a, color)

    rng = random.Random(41)
    for _ in range(100):
        x, y = rng.randrange(1280), rng.randrange(720)
        if y < 34 or (x > 445 and y < 90) or x < 45 or x > 1230 or y > 690:
            box(x, y, 2, 2, "DFEBFF@0.56")
    sparkle(84, 62, 20, MINT)
    sparkle(106, 44, 8, LILAC)
    sparkle(1000, 56, 10, WHITE)
    sparkle(962, 76, 6, LILAC)
    label("拾片  /  Python 微课", 130, 60, 34, MINT)
    box(106, 378, 1068, 2, "2D4060")
    label("结果", 106, 444, 38, MINT)
    filters.append("loop=loop=-1:size=1:start=0")

    for index, (title, setup, expression, value, note) in enumerate(LESSON):
        begin = SECONDS * index
        show = f":enable='gte(t,{begin})*lt(t,{begin + SECONDS})'"
        label(f"{index+1:02} / {len(LESSON):02}", "1216-text_w", 60, 40, WHITE, "consolab.ttf", show)
        label(title, 64, 148, 64, enable=show)
        if setup:
            label(">>>", 106, 264, 50, LILAC, "consolab.ttf", show)
            label(setup, 218, 264, 50, "CAD8F7", "consola.ttf", show)
        row = 334 if setup else 300
        label(">>>", 106, row, 50, LILAC, "consolab.ttf", show)
        label(expression, 218, row, 54, WHITE, "consolab.ttf", show)
        label(repr(value), 218, 444, 62, MINT, "consolab.ttf", show)
        label(note, 64, 568, 44, "E1EBFF", enable=show)

    for second in range(DURATION):
        x = 64 + second * 26 + (second // SECONDS) * 14
        box(x, 650, 22, 10, "344B77")
        box(x, 650, 22, 10, MINT, f":enable='gte(t,{second})'")
    label("00:%{eif:trunc(t):d:2}" + f" / 00:{DURATION}", "1216-text_w", 654, 36, WHITE, "consolab.ttf")
    (work / "lesson.ffgraph").write_text(",\n".join(filters), encoding="utf-8")


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK) as temp:
        work = Path(temp)
        layout(work)
        ffmpeg = [FFMPEG, "-nostdin", "-loglevel", "error", "-xerror"]
        subprocess.run([
            *ffmpeg, "-f", "lavfi", "-i",
            f"gradients=s=1280x720:r={FPS}:d=0.04:c0=0x353F91:c1=0x0A1835:c2=0x060F24:"
            "n=3:type=radial:x0=1170:y0=0:x1=0:y1=720:speed=0:seed=1",
            "-/filter:v", "lesson.ffgraph", "-an", "-frames:v", str(DURATION * FPS),
            "-c:v", "libx264", "-crf", "16", "-g", str(FPS * 4), "-pix_fmt", "yuv420p",
            "-movflags", "+faststart", "-metadata", f"title={LESSON[0][0]}", "float.mp4",
        ], check=True, cwd=work)
        # Decode the entire candidate before replacing the app's asset.
        check = subprocess.run([
            *ffmpeg, "-progress", "pipe:1", "-i", "float.mp4", "-f", "null", "-",
        ], check=True, cwd=work, stdout=subprocess.PIPE, text=True)
        if f"frame={DURATION * FPS}" not in check.stdout.splitlines():
            raise RuntimeError("Incomplete lesson")
        OUTPUT.parent.mkdir(parents=True, exist_ok=True)
        (work / "float.mp4").replace(OUTPUT)
        print(f"{OUTPUT}: {DURATION}s, {DURATION * FPS} frames, {OUTPUT.stat().st_size} bytes")


if __name__ == "__main__":
    main()
