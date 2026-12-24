"""Real selected offline package -> private SDK loopback -> CPU worker -> MySQL resource reopen. Silent source only."""
import argparse
from pathlib import Path
import os
import secrets
import socket
import subprocess
from tempfile import TemporaryDirectory
import threading
import time
from unittest.mock import patch

import uvicorn
import main
from clips import probe
from test_clips import fixture, pixel


def run(server):
    root = Path(__file__).resolve().parents[1]
    server = Path(server).resolve(strict=True)
    if server != root/"Server" and not server.is_relative_to(root/".fragpicker-runtime"):
        raise ValueError("Expected explicit project server source copy")
    if server.name != "Server" or not (server/"pom.xml").is_file():
        raise ValueError("Expected Java server project")
    token = secrets.token_hex(32)
    with TemporaryDirectory() as directory, socket.socket() as sock:
        folder = Path(directory);work = folder/"worker";work.mkdir()
        source = fixture(folder, 1)
        output = folder/"java-result.mp4"
        sock.bind(("127.0.0.1", 0))
        worker = uvicorn.Server(uvicorn.Config(main.app, log_level="error"))
        env = dict(os.environ, CLIP_REAL="1", CLIP_TEST_URL=f"http://127.0.0.1:{sock.getsockname()[1]}",
                   CLIP_TEST_TOKEN=token, CLIP_TEST_SOURCE=str(source), CLIP_TEST_RESULT=str(output))
        with patch.dict(os.environ, MEDIA_WORKER_TOKEN=token), patch("main.TemporaryDirectory", side_effect=lambda: TemporaryDirectory(dir=work)):
            thread = threading.Thread(target=worker.run, kwargs={"sockets": [sock]}, daemon=True);thread.start()
            try:
                for _ in range(150):
                    if worker.started:
                        break
                    time.sleep(.1)
                if not worker.started:
                    raise RuntimeError("Clip worker startup failed")
                wrapper = "mvnw.cmd" if os.name == "nt" else "mvnw"
                result = subprocess.run(["pwsh", "-NoProfile", "-File", str(server/"scripts/Test-MySql.ps1"), "-MySqlBin", os.environ.get("MYSQL_TEST_BIN", "C:/Program Files/MySQL/MySQL Server 8.0/bin"), "-Offline", "-TestSelection", "OfflineClip*Test,OfflinePackage*Test"], cwd=server, env=env)
                if result.returncode:
                    raise RuntimeError("Java clip integration failed")
                duration, audio = probe(output, threading.Event())
                if abs(duration-1000) > 100 or audio:
                    raise AssertionError("Clip duration/silence mismatch")
                a, b = pixel(output), pixel(output, .8)
                if not (a[0] > 180 and a[2] < 70 and b[2] > 180 and b[0] < 70):
                    raise AssertionError("Clip does not represent the requested source interval")
                for _ in range(100):
                    if not list(work.iterdir()):
                        break
                    time.sleep(.05)
                if list(work.iterdir()):
                    raise AssertionError("Worker temporary input/output leaked")
                print("REAL_OFFLINE_PACKAGE_CLIP_OK source=LOCAL_SILENT_VIDEO sdk=LOCAL_HTTP database=MYSQL worker=REAL_CPU duration=MATCH pixels=MATCH cleanup=EMPTY")
            finally:
                worker.should_exit = True
                thread.join(15)
                if thread.is_alive():
                    raise RuntimeError("Clip worker still live")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--server", required=True, help="Explicit source copy; never overwrites a pinned runtime JAR")
    run(p.parse_args().server)
