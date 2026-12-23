"""Real CPU model acceptance, explicitly selected; no mock, network or paid API calls."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fastapi.testclient import TestClient
import main
import rerank

CASES = [
    ("Redis 怎么防止热点键失效时大量请求同时访问数据库？", [
        "Redis 使用互斥锁重建热点缓存，使同一时刻只有一个请求查询数据库，其他请求等待或读取旧值。",
        "Redis 缓存穿透可以使用布隆过滤器过滤不存在的键。",
        "Photoshop 调整曝光可以让照片变亮。"], 0),
    ("Java 怎么确保异常发生后也关闭文件？", [
        "Java 继承使用 extends 关键字。",
        "try-with-resources 在语句结束时自动关闭资源，包括发生异常的情况。",
        "文件可以用 UTF-8 编码保存。"], 1),
    ("Excel 如何只保留一份相同的记录？", [
        "Excel 点击数据选项卡的删除重复项，选择判断重复的列，即可保留唯一记录。",
        "Excel 使用筛选功能只显示满足条件的行。",
        "把单元格背景设为蓝色。"], 0),
]


def run(directory, report):
    import numpy
    import onnxruntime
    import tokenizers
    os.environ["MEDIA_RERANK_DIR"] = str(directory.resolve(strict=True))
    os.environ["MEDIA_WORKER_TOKEN"] = "synthetic-local-acceptance-only"
    start = time.perf_counter()
    encoder = rerank._load(os.environ["MEDIA_RERANK_DIR"])
    cold = time.perf_counter() - start
    assert encoder.session.get_providers() == ["CPUExecutionProvider"]
    results = []
    with TestClient(main.app) as client:
        for repeat in range(2):
            for query, documents, expected in CASES:
                start = time.perf_counter()
                response = client.post("/internal/v1/rerank", json={"query": query, "documents": documents},
                                       headers={"Authorization": "Bearer " + os.environ["MEDIA_WORKER_TOKEN"]})
                elapsed = time.perf_counter() - start
                assert response.status_code == 200, (response.status_code, response.text)
                payload = response.json()
                assert payload["model"] == rerank.MODEL
                assert [item["index"] for item in payload["items"]] == list(range(len(documents)))
                winner = max(payload["items"], key=lambda item: item["score"])["index"]
                assert winner == expected, payload
                results.append({"repeat": repeat, "query": query, "scores": payload["items"],
                                "winner": winner, "seconds": elapsed})
        # Exercise actual truncation, not a fake tokenizer, and then actual model expiry.
        tokens = encoder.tokenizer.encode("如何关闭文件？", pair="异常发生后关闭文件。" * 600)
        assert len(tokens.ids) <= 512
        assert rerank.rank("q", ["d"], timeout_seconds=0) == {"status": "FAILED"}
        assert rerank.rank("如何关闭文件？", ["异常发生后关闭文件。" * 400],
                           timeout_seconds=.001) == {"status": "FAILED"}
        assert rerank.rank("如何关闭文件？", ["使用 try-with-resources 关闭文件。"])["status"] == "OK"
    output = {"model": rerank.MODEL, "providers": encoder.session.get_providers(), "coldLoadSeconds": cold,
              "versions": {"python": platform.python_version(), "onnxruntime": onnxruntime.__version__,
                           "numpy": numpy.__version__, "tokenizers": tokenizers.__version__},
              "files": {name: hashlib.sha256((directory / name).read_bytes()).hexdigest() for name in rerank.FILES},
              "logicalCPUs": os.cpu_count(), "results": results,
              "scope": "Three synthetic ranking cases repeated twice; NOT an independent retrieval benchmark"}
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("REAL_RERANK_OK requests=6 top1=6/6 cpu=ONLY truncation=VERIFIED expired=FAILED recovery=OK")
    print("COLD_LOAD_SECONDS", round(cold, 3))
    print("WARM_REQUEST_SECONDS", [round(row["seconds"], 3) for row in results])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    run(args.directory, args.report)
