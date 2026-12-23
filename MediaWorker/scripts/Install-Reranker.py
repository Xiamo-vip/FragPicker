"""Explicit pinned model installation; never called by the application."""
import argparse
from hashlib import file_digest
import os
from pathlib import Path
import shutil
import sys
import tempfile
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rerank import FILES, REVISION


def install(directory):
    directory.mkdir(parents=True, exist_ok=True)
    for name, expected in FILES.items():
        target = directory / name
        if target.exists():
            with target.open("rb") as stream:
                if file_digest(stream, "sha256").hexdigest() == expected:
                    print("VERIFIED", name)
                    continue
            raise ValueError("Existing model file has unexpected digest: " + name)
        if shutil.disk_usage(directory).free < 2 * 1024**3:
            raise OSError("At least 2 GiB free space required")
        remote = "onnx/" + name if name.endswith(".onnx") else name
        url = "https://huggingface.co/Xenova/bge-reranker-base/resolve/" + REVISION + "/" + remote
        path = None
        try:
            with tempfile.NamedTemporaryFile(dir=directory, delete=False) as output:
                path = Path(output.name)
                with urllib.request.urlopen(url, timeout=60) as response:
                    total = 0
                    while part := response.read(1024 * 1024):
                        total += len(part)
                        if total > 300 * 1024**2:
                            raise ValueError("Model download exceeds bound")
                        output.write(part)
                output.flush()
                os.fsync(output.fileno())
            with path.open("rb") as stream:
                if file_digest(stream, "sha256").hexdigest() != expected:
                    raise ValueError("Downloaded model digest mismatch")
            path.replace(target)
            print("INSTALLED", name, total, expected, flush=True)
        finally:
            if path is not None:
                path.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    install(parser.parse_args().directory.resolve())
