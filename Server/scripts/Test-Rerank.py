"""Run a real loopback CPU worker with isolated MySQL/Spring acceptance; no cloud calls."""
import argparse
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import threading
import time


def run(directory, server, mysql_bin):
    root = Path(__file__).resolve().parents[2]
    sys.path.insert(0, str(root / "MediaWorker"))
    os.environ["MEDIA_RERANK_DIR"] = str(directory.resolve(strict=True))
    os.environ["MEDIA_WORKER_TOKEN"] = secrets.token_hex(32)
    import uvicorn
    import main
    import rerank
    # Explicit warm-up; measured real tests are not cold-start SLA proof.
    assert rerank.rank("关闭文件", ["try-with-resources 关闭资源"])["status"] == "OK"
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        worker = uvicorn.Server(uvicorn.Config(main.app, log_level="error", access_log=False))
        thread = threading.Thread(target=worker.run, kwargs={"sockets": [sock]}, daemon=True)
        thread.start()
        try:
            for _ in range(100):
                if worker.started:
                    break
                if not thread.is_alive():
                    raise RuntimeError("Worker exited")
                time.sleep(.1)
            if not worker.started:
                raise RuntimeError("Worker readiness timeout")
            env = dict(os.environ, RUN_RERANK_HTTP="1", RERANK_TEST_URL=f"http://127.0.0.1:{sock.getsockname()[1]}")
            subprocess.run(["pwsh", "-NoProfile", "-File", str(server.resolve(strict=True) / "scripts/Test-MySql.ps1"),
                            "-MySqlBin", str(mysql_bin.resolve(strict=True)), "-Offline", "-TestSelection",
                            "UnifiedKnowledgeToolTest,UnifiedKnowledgeToolIntegrationTest,HistorySearchToolTest,VisualEvidenceToolTest,ChatTurnEngineTest,EvidenceReviewTest,UnifiedRerankTest,UnifiedRerankIntegrationTest,RerankIntegrationTest,RerankStageTest,RerankClientTest,RerankServiceTest,SearchServiceTest,SearchSourceFilterTest,SearchSourceFilterIntegrationTest"],
                           cwd=server.resolve(), env=env, check=True)
        finally:
            worker.should_exit = True
            thread.join(10)
            if thread.is_alive():
                raise RuntimeError("Worker did not stop")
    print("REAL_JAVA_RERANK_OK worker=CPU mysql=ISOLATED cloud=NONE stopped=YES")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--server", type=Path, required=True)
    parser.add_argument("--mysql-bin", type=Path, required=True)
    args = parser.parse_args()
    run(args.directory, args.server, args.mysql_bin)
