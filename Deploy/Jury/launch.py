"""Local jury workstation. Requires Python 3.11+, JDK 21 and MySQL 8 (bin on PATH).
No .env, Docker, global service, production account or provider is used.
"""
import argparse
from contextlib import ExitStack
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess as sp
import tempfile
import threading
import time
from urllib.parse import urlsplit, parse_qs
import uuid
import webbrowser

HOME = Path(__file__).resolve().parent
REPO = HOME.parent.parent
LOCAL = "127.0.0.1"
# Authored visual annotations, not generated transcripts. Adjacent matches may be
# expanded by the search service. Use the returned anchor ordinal for playback.
CUES = [
    "Python 的浮点数相加：0.1 + 0.2 得到 0.30000000000000004，直接用 == 与 0.3 比较是 False。",
    "二进制表示 0.1 时小数无限循环，浮点数位数有限，会发生舍入。format(0.1, '.17f') 得到 0.10000000000000001。",
    "在误差允许范围内比较浮点数：import math 后，math.isclose(0.1 + 0.2, 0.3) 返回 True，可以指定容差。",
    "精确计算金额时，避免先转成浮点数。用字符串构造 Decimal，Decimal('0.1') + Decimal('0.2') 得到 Decimal('0.3')。"
]
WORDS = ["浮点数", "Python", "二进制", "舍入", "isclose", "容差", "Decimal", "金额"]


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def free_port():
    with socket.socket() as sock:
        sock.bind((LOCAL, 0))
        return sock.getsockname()[1]


def environment():
    # Do not forward cloud keys or Spring options from the workstation.
    allowed = "PATH PATHEXT WINDIR SYSTEMROOT TEMP TMP HOME USERPROFILE SYSTEMDRIVE COMSPEC JAVA_HOME APPDATA LOCALAPPDATA LANG".split()
    return {k: v for k, v in os.environ.items() if k.upper() in allowed}


def wait_for(process, predicate, name, timeout=100):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        check(process.poll() is None, name + " exited unexpectedly")
        try:
            if predicate():
                return
        except (OSError, http.client.HTTPException):
            pass
        time.sleep(0.4)
    raise RuntimeError(name + " readiness timeout")


def child(stack, folder, name, args, env):
    log = stack.enter_context((folder / (name + ".log")).open("wb"))
    process = sp.Popen(args, cwd=folder, env=env, stdin=sp.DEVNULL, stdout=log, stderr=log,
                       creationflags=getattr(sp, "CREATE_NO_WINDOW", 0))

    def stop():
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(8)
            except sp.TimeoutExpired:
                process.kill()
                process.wait()
    stack.callback(stop)
    return process


def start_db(stack, folder):
    command = shutil.which("mysqld")
    check(command, "MySQL 8: add the bin directory to PATH")
    base = Path(command).resolve().parent
    cli = str(base / ("mysql.exe" if os.name == "nt" else "mysql"))
    admin = str(base / ("mysqladmin.exe" if os.name == "nt" else "mysqladmin"))
    data = folder / "data"
    port = free_port()
    password = secrets.token_hex(24)
    config = [command, "--no-defaults", f"--basedir={base.parent}", f"--datadir={data}", "--console"]
    sp.run([*config, "--initialize-insecure"], env=environment(), cwd=folder, check=True,
           timeout=100, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
    init = folder / "initialize.sql"
    init.write_text(
        f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{password}';\n"
        "CREATE DATABASE jury CHARACTER SET utf8mb4;\n"
        f"CREATE USER 'picker'@'localhost' IDENTIFIED BY '{password}';\n"
        "GRANT ALL ON jury.* TO 'picker'@'localhost';\n", encoding="ascii")
    db = child(stack, folder, "mysql", [*config, f"--port={port}", f"--bind-address={LOCAL}",
               "--mysqlx=0", "--skip-log-bin", f"--init-file={init}"], environment())
    flags = ["--no-defaults", "--protocol=tcp", f"--host={LOCAL}", f"--port={port}", "--user=root",
             "--connect-timeout=2"]
    env = dict(environment(), MYSQL_PWD=password)

    def sql(text, quiet=False):
        result = sp.run([cli, *flags, "--default-character-set=utf8mb4", "-B", "-N", "-r", "jury"],
                        input=text.encode("utf-8"), stdout=sp.PIPE, stderr=sp.PIPE, env=env,
                        timeout=10, cwd=folder)
        if not quiet:
            check(result.returncode == 0, "Local lesson database query failed")
        return result.stdout.decode("utf-8").strip()

    def ready():
        reported = sql("SELECT @@datadir;", quiet=True)
        return reported and Path(reported).resolve() == data.resolve()

    wait_for(db, ready, "MySQL")
    init.unlink()

    def shutdown():
        if db.poll() is None and ready():
            sp.run([admin, *flags, "shutdown"], env=env, cwd=folder, timeout=30,
                   stdout=sp.DEVNULL, stderr=sp.DEVNULL, check=True)
            db.wait(timeout=15)
    stack.callback(shutdown)
    return sql, port, password


class Backend:
    def __init__(self, port):
        self.port = port
        self.token = None
        self.fragment = None
        self.lock = threading.Lock()
        self.handle = None

    def api(self, path, body=None, headers=None):
        conn = http.client.HTTPConnection(LOCAL, self.port, timeout=60)
        request = {"Content-Type": "application/json", **(headers or {})}
        if self.token:
            request["Authorization"] = "Bearer " + self.token
        try:
            conn.request("GET" if body is None else "POST", path,
                         None if body is None else json.dumps(body).encode(), request)
            response = conn.getresponse()
            check(200 <= response.status < 300, f"{path} HTTP {response.status}")
            return json.loads(response.read())
        finally:
            conn.close()

    def seed(self, sql):
        profile = {"username": "jury_" + secrets.token_hex(5), "password": secrets.token_urlsafe(20)}
        self.api("/api/v1/auth/register", profile)
        login = self.api("/api/v1/auth/login", profile)
        self.token = login["accessToken"]
        owner = int(login["user"]["id"])
        # A local identifier, never submitted to a media provider.
        saved = self.api("/api/v1/fragments", {"shareText": "https://lesson.invalid/float",
                         "note": "自制静音微课 · 人工标注"}, {"Idempotency-Key": str(uuid.uuid4())})
        video = self.fragment = int(saved["fragmentId"])
        job = int(saved["jobId"])
        # Only authored constants and server integer IDs enter the new database.
        rows = ",".join(f"({video},{owner},{i},0,'1',{i},{i*8000},{(i+1)*8000},'{cue.replace(chr(39), chr(39)*2)}')"
                        for i, cue in enumerate(CUES))
        keywords = json.dumps(WORDS, ensure_ascii=False)
        sql(f"""START TRANSACTION;
        INSERT INTO fragment_video_metadata(fragment_id,user_id,title,video_url,author_name,parsed_at)
        VALUES({video},{owner},'为什么 0.1 + 0.2 不等于 0.3？','https://lesson.invalid/float','拾片微课',UTC_TIMESTAMP(3));
        INSERT INTO fragment_knowledge(fragment_id,user_id,duration_ms,summary,keywords,completed_at,categories,
            enriched_summary,bullet_points,enrichment_model,enriched_at)
        VALUES({video},{owner},32000,'用 Python 解释小数加法、浮点误差与金额计算。','{keywords}',UTC_TIMESTAMP(3),
            JSON_ARRAY('LEARNING'),'浮点数用容差比较，十进制金额从字符串构造。',
            JSON_ARRAY('比较近似数','用十进制数相加'),'manual-lesson-v1',UTC_TIMESTAMP(3));
        INSERT INTO fragment_sentences(fragment_id,user_id,ordinal,paragraph_id,speaker_id,sentence_id,start_ms,end_ms,content)
        VALUES {rows};
        UPDATE fragments SET status='INDEX_PENDING' WHERE id={video} AND user_id={owner};
        UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=UTC_TIMESTAMP(3)
        WHERE id={job} AND user_id={owner} AND fragment_id={video};
        COMMIT;""")
        def indexed():
            status = sql(f"SELECT status FROM fragments WHERE id={video};")
            check(status != "FAILED", "Index job failed: " + sql(f"SELECT error_code FROM ingestion_jobs WHERE id={job};"))
            return status == "READY"
        wait_for(self.handle, indexed, "BGE index", 90)
        count = int(sql(f"SELECT COUNT(*) FROM fragment_index_chunks WHERE fragment_id={video} AND source_kind='TRANSCRIPT' AND embedding IS NOT NULL;"))
        check(count == 4, "Expected four embedded source cues")
        print("BGE_READY transcripts=4", flush=True)

    def search(self, query):
        started = time.monotonic()
        with self.lock:
            result = self.api("/api/v1/search/segments?mode=HYBRID&perVideo=4", {"query": query, "limit": 5})
        items = []
        for hit in result["items"]:
            cue = hit["match"]
            i = cue["sourceOrdinal"]
            check(hit["fragmentId"] == self.fragment and cue["sourceKind"] == "TRANSCRIPT"
                  and type(i) is int and 0 <= i < len(CUES) and CUES[i] in cue["text"]
                  and cue["startMs"] <= 8000*i < cue["endMs"], "Source mismatch")
            items.append(dict(kind=cue["sourceKind"], startMs=8000*i, endMs=8000*(i+1), text=CUES[i]))
        return {"items": items, "elapsedMs": round((time.monotonic()-started)*1000)}

    def graph(self):
        concepts = self.api("/api/v1/concepts")["items"]
        center = next(c["id"] for c in concepts if c["name"] == "浮点数")
        graph = self.api(f"/api/v1/graph/{int(center)}")
        return {"nodes": [dict(id=n["id"], name=n["name"]) for n in graph["nodes"]],
                "edges": [dict(source=e["sourceId"], target=e["targetId"]) for e in graph["edges"]]}


def start_api(stack, folder, jar):
    java = Path(os.getenv("JAVA_HOME", "")) / "bin" / ("java.exe" if os.name == "nt" else "java")
    java = str(java) if java.is_file() else shutil.which("java")
    check(java and jar.is_file(), "Need JDK 21 and the packaged Server JAR")
    sql, port, password = start_db(stack, folder)
    backend = Backend(free_port())
    switches = ("AI_CHAT PARSEVIDEO TINGWU OSS MEDIA_WORKER MEDIA_CLEANUP INGESTION_WORKER "
                "KNOWLEDGE_ENRICHMENT DIGEST_WORKER DIGEST_SCHEDULE TRANSCRIPTION_WORKER "
                "REPORT_WORKER OFFLINE_WORKER VISUAL_CLIENT VISUAL_WORKER EXPORT_WORKER DISCOVERY_WORKER")
    env = environment()
    env.update({name + "_ENABLED": "false" for name in switches.split()})
    env.update(DB_URL=f"jdbc:mysql://{LOCAL}:{port}/jury?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&sslMode=DISABLED",
               DB_USERNAME="picker", DB_PASSWORD=password, SERVER_PORT=str(backend.port),
               JWT_SIGNING_KEY=secrets.token_hex(48), JWT_ACCESS_TOKEN_TTL="2h",
               INGESTION_ALLOWED_HOSTS="lesson.invalid", KNOWLEDGE_INDEX_ENABLED="true", INDEX_POLL_DELAY="1s")
    backend.handle = child(stack, folder, "server", [java, "-Xmx1500m", "-jar", str(jar),
                            "--spring.config.location=classpath:/", "--spring.profiles.active=database",
                            "--server.address=" + LOCAL], env)
    wait_for(backend.handle, lambda: backend.api("/actuator/health").get("status") == "UP", "Java")
    print("JAVA_UP local database, providers off", flush=True)
    backend.seed(sql)
    return backend


class Desk(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def respond(self, mime, data, status=200, extra=None):
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.headers.get("Host") != f"{LOCAL}:{self.server.server_port}" or self.headers.get("Sec-Fetch-Site") == "cross-site":
            return self.send_error(403)
        target = urlsplit(self.path)
        try:
            if target.path == "/":
                return self.respond("text/html; charset=utf-8", (HOME/"index.html").read_bytes())
            if target.path == "/float.mp4":
                data = self.server.video
                headers = {"Accept-Ranges": "bytes"}
                if "Range" not in self.headers:
                    return self.respond("video/mp4", data, extra=headers)
                match = re.fullmatch(r"bytes=(\d{1,12})-(\d{0,12})", self.headers["Range"])
                if not match:
                    return self.send_error(416)
                start = int(match[1])
                end = min(int(match[2] or len(data)-1), len(data)-1)
                if start > end:
                    return self.send_error(416)
                headers["Content-Range"] = f"bytes {start}-{end}/{len(data)}"
                return self.respond("video/mp4", data[start:end+1], 206, headers)
            if target.path == "/search":
                q = parse_qs(target.query).get("q", [""])[0].strip()
                if not 1 <= len(q) <= 100:
                    return self.send_error(400)
                result = self.server.backend.search(q)
            elif target.path == "/graph":
                result = self.server.backend.graph()
            else:
                return self.send_error(404)
            self.respond("application/json", json.dumps(result).encode())
        except (ConnectionError, TimeoutError):
            self.close_connection = True
        except Exception:
            self.send_error(503, "Local service unavailable")


def exercise(port):
    from urllib.parse import quote
    def get(path, status=200, headers=None):
        conn = http.client.HTTPConnection(LOCAL, port, timeout=90)
        try:
            conn.request("GET", path, headers=headers or {})
            res = conn.getresponse()
            check(res.status == status, f"Desk HTTP {res.status} at {path}")
            return res.read()
        finally:
            conn.close()
    check("拾片" in get("/").decode("utf-8"), "Missing desk")
    check(get("/float.mp4", 206, {"Range": "bytes=4-7"}) == b"ftyp", "Range read")
    get("/float.mp4", 416, {"Range": "bytes=99999999-"})
    get("/search?q=", 400)
    get("/launch.py", 404)
    get("/graph", 403, {"Host": "other.invalid"})
    graph = json.loads(get("/graph"))
    print("LOCAL_GRAPH", len(graph["nodes"]), len(graph["edges"]), flush=True)
    check(len(graph["nodes"]) >= 6 and graph["edges"], "No projected graph")
    for term, expected in (("isclose", 16000), ("金额", 24000), ("二进制", 8000)):
        result = json.loads(get("/search?q=" + quote(term)))
        anchors = [it["startMs"] for it in result["items"]]
        print("HYBRID", term, anchors, "ms", result["elapsedMs"], flush=True)
        check(anchors and anchors[0] == expected, "Unexpected best hit")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", type=Path, default=HOME/"server.jar")
    parser.add_argument("--video", type=Path, default=HOME/"float.mp4")
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args()
    video = args.video if args.video.is_file() else REPO/"Android/app/src/main/assets/lesson/float.mp4"
    with tempfile.TemporaryDirectory(prefix="FragPicker-") as folder, ExitStack() as stack:
        print("Preparing isolated local MySQL + Java 21 + BGE ...", flush=True)
        desk = stack.enter_context(ThreadingHTTPServer((LOCAL, 0), Desk))
        desk.video = video.read_bytes()
        desk.backend = start_api(stack, Path(folder), args.jar.resolve())
        thread = threading.Thread(target=desk.serve_forever, daemon=True)
        thread.start()
        stack.callback(desk.shutdown)
        if args.check:
            exercise(desk.server_port)
        else:
            url = f"http://{LOCAL}:{desk.server_port}/"
            print("OPEN", url, flush=True)
            if not args.no_browser:
                webbrowser.open(url)
            input("Press Enter to stop the demo and discard its temporary data.\n")
    print("STOPPED cleanly", flush=True)


if __name__ == "__main__":
    main()
