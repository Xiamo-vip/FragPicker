"""Run manually from the repository root with the OCR dependencies installed."""
import os
from pathlib import Path
import secrets
import socket
import subprocess
import threading
import time
from tempfile import TemporaryDirectory

from PIL import ImageFont
import uvicorn

from main import app
from test_ocr import slides


def run():
    root = Path(__file__).resolve().parents[1]
    token = secrets.token_hex(32)
    os.environ["MEDIA_WORKER_TOKEN"] = token
    with TemporaryDirectory() as folder, socket.socket() as sock:
        font = ImageFont.truetype(os.getenv("OCR_TEST_FONT", "C:/Windows/Fonts/msyh.ttc"), 52)
        slides(Path(folder), ["知识检索", "知识检索", "知识复习", "print(12345)"], font)
        sock.bind(("127.0.0.1", 0))
        worker = uvicorn.Server(uvicorn.Config(app, log_level="error"))
        thread = threading.Thread(target=worker.run, kwargs={"sockets": [sock]}, daemon=True)
        thread.start()
        try:
            for _ in range(100):
                if worker.started:
                    break
                time.sleep(0.1)
            if not worker.started:
                raise RuntimeError("Media worker failed to start")
            env = dict(os.environ, VISUAL_TEST_LOCAL="1", VISUAL_TEST_TOKEN=token,
                       VISUAL_TEST_URL=f"http://127.0.0.1:{sock.getsockname()[1]}",
                       VISUAL_TEST_FILE=str(Path(folder) / "silent.mp4"))
            if os.getenv("VISUAL_TEST_MYSQL") == "1":
                if os.getenv("RUN_CLIP_TESTS") == "1":
                    from test_semantic import shape_video
                    shapes = Path(folder) / "shapes"
                    shapes.mkdir()
                    env["VISUAL_TEST_SHAPES"] = str(shape_video(shapes))
                env["MAVEN_ARGS"] = (env.get("MAVEN_ARGS", "") +
                    " -Dtest=FragmentMediaIntegrationTest,MediaWorkerIntegrationTest,DeletionIntegrationTest,OssStorageContractTest,OssCleanupContractTest")
                subprocess.run(["pwsh", "-NoProfile", "-File", "Server/scripts/Test-MySql.ps1"],
                               cwd=root, env=env, check=True)
                return
            wrapper = "mvnw.cmd" if os.name == "nt" else "mvnw"
            subprocess.run([str(root / "Server" / wrapper), "-B", "-ntp",
                            "-Dtest=VisualClientTest,OssStorageContractTest", "test"],
                           cwd=root / "Server", env=env, check=True)
        finally:
            worker.should_exit = True
            thread.join(5)


if __name__ == "__main__":
    run()
