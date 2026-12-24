FROM python:3.12-slim-bookworm
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN apt-get update && apt-get install -y --no-install-recommends libgl1 libgomp1 libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 fragpicker && useradd --uid 10001 --gid 10001 --no-create-home fragpicker
COPY requirements.txt requirements-ocr.txt requirements-semantic.txt ./
RUN pip install --no-cache-dir -r requirements-ocr.txt -r requirements-semantic.txt
COPY main.py frames.py ocr.py semantic.py rerank.py caption.py ./
USER 10001:10001
EXPOSE 8091
CMD ["python", "-m", "uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8091", "--workers", "1", "--no-access-log"]
