"""Persistent, loopback-only real core-chain acceptance environment. No production database import."""
from __future__ import annotations
import argparse
from datetime import datetime, timezone, timedelta
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import uuid

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('cloud_dns', Path(__file__).with_name('New-CloudTestHosts.py'))
dns = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dns)
VERSION = 'CORE_CHAIN_V1'
CLOUD_KEYS = ['PARSEVIDEO_BASE_URL', 'OSS_BUCKET', 'OSS_ENDPOINT', 'TINGWU_APP_KEY',
              'ALIBABA_CLOUD_ACCESS_KEY_ID', 'ALIBABA_CLOUD_ACCESS_KEY_SECRET', 'ALIBABA_CLOUD_SECURITY_TOKEN',
              'AI_CHAT_API_KEY', 'AI_CHAT_BASE_URL', 'AI_CHAT_MODEL']


class GateError(RuntimeError):
    pass


def require(value, code):
    if not value:
        raise GateError(code)


def location(value):
    path = Path(value).resolve()
    parent = (ROOT / '.fragpicker-runtime').resolve()
    require(path.is_relative_to(parent) and path != parent, 'RUN_DIRECTORY_OUTSIDE_PRIVATE_ROOT')
    path.mkdir(parents=True, exist_ok=True)
    return path


def save(path, value):
    tmp = path.with_suffix(path.suffix + '.tmp')
    with tmp.open('w', encoding='utf-8') as f:
        json.dump(value, f, ensure_ascii=False, indent=2)
        f.flush()
        os.fsync(f.fileno())
    tmp.replace(path)


def load(r):
    state = json.loads((r / 'state-private.json').read_text(encoding='utf-8'))
    require(state['version'] == VERSION and str(uuid.UUID(state['runId'])) == state['runId'], 'BAD_RUN_STATE')
    require(all(type(state[n]) is int and 1024 <= state[n] <= 65535 for n in ['mysqlPort', 'httpPort', 'mediaPort']), 'BAD_RUN_PORTS')
    require(len({state[n] for n in ['mysqlPort', 'httpPort', 'mediaPort']}) == 3, 'DUPLICATE_RUN_PORTS')
    require(re.fullmatch(r'core_[a-f0-9]{12}', state['username']) and type(state['ownerFloor']) is int and state['ownerFloor'] >= 1_000_000_000_000, 'BAD_RUN_ACCOUNT')
    return state


def port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def process(pid):
    if type(pid) is not int or pid <= 0:
        return None
    script = "$p=Get-CimInstance Win32_Process -Filter 'ProcessId=" + str(pid) + "'; if($p){@{pid=$p.ProcessId;born=$p.CreationDate.ToUniversalTime().ToString('o');cmd=$p.CommandLine}|ConvertTo-Json -Compress}"
    result = subprocess.run(['pwsh', '-NoProfile', '-NonInteractive', '-Command', script], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True)
    return json.loads(result.stdout.decode('utf-8-sig')) if result.stdout.strip() else None


def birth_stamp(value):
    # PowerShell JSON round-trips drop trailing fractional zeros; retain all 100ns precision.
    match = re.fullmatch(r'(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,7}))?Z', value)
    require(match is not None, 'INVALID_PROCESS_BIRTH')
    datetime.fromisoformat(value)
    return match[1] + '.' + (match[2] or '').ljust(7, '0') + 'Z'


def alive(meta):
    if not meta:
        return False
    actual = process(meta['pid'])
    return bool(actual and birth_stamp(actual['born']) == birth_stamp(meta['born']) and meta['marker'].lower() in (actual['cmd'] or '').lower())


def spawn(r, name, args, env, marker, cwd=ROOT):
    with (r / (name + '-stdout-private.log')).open('ab') as out, (r / (name + '-stderr-private.log')).open('ab') as err:
        p = subprocess.Popen(args, cwd=cwd, env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=err,
                             creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    for _ in range(20):
        meta = process(p.pid)
        if meta:
            meta.pop('cmd', None)
            meta['marker'] = marker
            return meta
        require(p.poll() is None, 'PROCESS_START_FAILED_' + name.upper())
        time.sleep(0.2)
    raise GateError('PROCESS_HANDLE_MISSING_' + name.upper())


def checked(args, env=None, data=None, log=None):
    result = subprocess.run(args, input=data, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    if log:
        log.write_bytes(result.stdout)
    require(result.returncode == 0, 'LOCAL_COMMAND_FAILED_' + Path(args[0]).stem.upper())
    return result.stdout


def api(base, method, path, body=None, token=None):
    require(re.fullmatch(r'http://127\.0\.0\.1:[0-9]{4,5}', base), 'NON_LOCAL_BACKEND_REJECTED')
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    request = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None, headers=headers, method=method)
    try:
        opener = urllib.request.build_opener(dns.NoRedirect())
        with opener.open(request, timeout=60) as response:
            raw = response.read(8 * 1024 * 1024 + 1)
            require(len(raw) <= 8 * 1024 * 1024, 'API_RESPONSE_TOO_LARGE')
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        # Status only: no bearer, signed URLs, request body or supplier credentials in exceptions.
        code = e.code
        e.close()
        raise GateError('API_HTTP_' + str(code)) from None


def mysql(r, s, sql):
    env = dict(os.environ)
    env['MYSQL_PWD'] = dns.configuration(r / 'run.env')['DB_PASSWORD']
    return checked([str(Path(s['mysqlBin']) / 'mysql.exe'), '--no-defaults', '--host=127.0.0.1', '--port=' + str(s['mysqlPort']), '--user=root', '--batch', '--skip-column-names'], env, sql.encode())


def probe_local_clip(directory):
    """Verify pinned local assets and actual CPU inference before starting any service."""
    spec = importlib.util.spec_from_file_location('core_semantic_assets', ROOT / 'MediaWorker/semantic.py')
    semantic = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(semantic)
    folder = Path(directory).resolve(strict=True)
    require(folder.is_dir(), 'CLIP_DIRECTORY_REQUIRED')
    for name, checksum in [('model_quantized.onnx', semantic.WEIGHTS), ('tokenizer.json', semantic.TOKENIZER)]:
        semantic.verified(folder, name, checksum)
    code = ("import math,semantic; e=semantic.model(); "
            "assert e is not None; "
            "assert e.session.get_providers()==['CPUExecutionProvider']; "
            "r=semantic.encode_text('本地画面检索启动检查'); "
            "assert r.get('status')=='OK' and r.get('model')==semantic.MODEL; "
            "v=r['vector']; assert len(v)==512 and all(math.isfinite(x) for x in v); "
            "assert abs(sum(x*x for x in v)-1)<0.001; print('LOCAL_CLIP_READY')")
    env = dict(os.environ, MEDIA_CLIP_DIR=str(folder))
    result = subprocess.run([str(ROOT / '.tools/media-env/Scripts/python.exe'), '-c', code],
                            cwd=ROOT / 'MediaWorker', env=env, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, timeout=180,
                            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    require(result.returncode == 0 and result.stdout.strip() == b'LOCAL_CLIP_READY', 'CLIP_CPU_PREFLIGHT_FAILED')
    return {'directory': str(folder), 'model': semantic.MODEL,
            'weightsSha256': semantic.WEIGHTS, 'tokenizerSha256': semantic.TOKENIZER}


def configure_local_clip(r, s, args):
    directory = getattr(args, 'clip_dir', None)
    stored = s.get('localClip')
    if directory is None:
        require(stored is None, 'CLIP_RESUME_REQUIRES_EXPLICIT_DIRECTORY')
        return None
    requested = str(Path(directory).resolve())
    if stored:
        require(stored.get('directory') == requested, 'CLIP_RESUME_DIRECTORY_CHANGED')
    else:
        require(not any(alive(p) for p in s['processes'].values()), 'CLIP_ENABLE_REQUIRES_STOPPED_SERVICES')
    config = probe_local_clip(requested)
    require(not stored or stored == config, 'CLIP_RESUME_MODEL_CHANGED')
    if stored is None:
        s['localClip'] = config
        save(r / 'state-private.json', s)
    return config


def account(r, s):
    base = 'http://127.0.0.1:' + str(s['httpPort'])
    credentials = json.loads((r / 'account-private.json').read_text())
    try:
        auth = api(base, 'POST', '/api/v1/auth/login', credentials)
    except GateError as e:
        if str(e) != 'API_HTTP_401' or s.get('userId'):
            raise
        api(base, 'POST', '/api/v1/auth/register', credentials)
        auth = api(base, 'POST', '/api/v1/auth/login', credentials)
    require(auth['user']['id'] >= s['ownerFloor'] and auth['user']['businessZone'] == 'Asia/Shanghai', 'ACCOUNT_NAMESPACE_MISMATCH')
    identity = api(base, 'GET', '/api/v1/sync/identity', token=auth['accessToken'])['instanceId']
    require(not s.get('serverInstanceId') or s['serverInstanceId'] == identity, 'SERVER_INSTANCE_CHANGED')
    require(not s.get('userId') or s['userId'] == auth['user']['id'], 'ACCOUNT_ID_CHANGED')
    s['serverInstanceId'] = identity
    s['userId'] = auth['user']['id']
    save(r / 'state-private.json', s)
    return base, auth['accessToken']


def initialize(r, args):
    require(args.confirm_billable and args.video_url, 'EXPLICIT_CLOUD_ADMISSION_AND_VIDEO_REQUIRED')
    require(not (r / 'run.env').exists() and not (r / 'mysql').exists(), 'PARTIAL_RUN_REQUIRES_RECONCILIATION')
    config = dns.configuration(Path(args.env_file))
    for k in CLOUD_KEYS:
        if k not in ['ALIBABA_CLOUD_SECURITY_TOKEN', 'AI_CHAT_BASE_URL']:
            require(bool(config.get(k)), 'MISSING_' + k)
    source = urllib.parse.urlsplit(args.video_url)
    allowed = re.search(r'allowed-hosts:\s*\$\{INGESTION_ALLOWED_HOSTS:([^}]+)\}', (ROOT / 'Server/src/main/resources/application.yml').read_text()).group(1).split(',')
    require(source.scheme == 'https' and source.hostname in allowed and not source.username and not source.fragment and source.port in (None, 443), 'BAD_SHARE_URL')
    s = {'version': VERSION, 'runId': str(uuid.uuid4()), 'createdAt': datetime.now(timezone.utc).isoformat(),
         'mysqlPort': port(), 'httpPort': port(), 'mediaPort': port(), 'ownerFloor': int(time.time() * 1000) * 1000,
         'username': 'core_' + secrets.token_hex(6), 'sourceUrl': args.video_url, 'processes': {}, 'phase': 'CREATED',
         'mysqlBin': str(Path(args.mysql_bin).resolve())}
    credentials = {'username': s['username'], 'password': 'Core_test_' + secrets.token_hex(12)}
    save(r / 'account-private.json', credentials)
    env = {k: v for k, v in config.items() if k in CLOUD_KEYS}
    env.update({'DB_PASSWORD': secrets.token_hex(24), 'JWT_SIGNING_KEY': __import__('base64').b64encode(secrets.token_bytes(32)).decode(),
                'MEDIA_WORKER_TOKEN': secrets.token_hex(32)})
    with (r / 'run.env').open('x', encoding='utf-8') as f:
        f.write('\n'.join(k + '=' + v for k, v in env.items()) + '\n')
    save(r / 'state-private.json', s)
    return s


def existing_chat_admission(args):
    allowed = getattr(args, 'allow_existing_chat', False)
    if allowed:
        require(getattr(args, 'read_only', False) and args.confirm_billable and bool(getattr(args, 'rerank_dir', None)),
                'EXISTING_CHAT_REQUIRES_READ_ONLY_BILLABLE_AND_RERANK')
    return allowed


def serve(r, args):
    require(os.name == 'nt', 'WINDOWS_CORE_RUNNER_REQUIRED')
    existing_chat = existing_chat_admission(args)
    s = load(r) if (r / 'state-private.json').exists() else initialize(r, args)
    require(args.confirm_billable, 'EXPLICIT_CLOUD_ADMISSION_REQUIRED')
    require(not args.video_url or args.video_url == s['sourceUrl'], 'RESUME_SOURCE_CHANGED')
    require(not (r / 'stop.request').exists(), 'STOP_MARKER_PRESENT')
    readonly = getattr(args, 'read_only', False)
    if readonly:
        import CoreRuntime
        CoreRuntime.stopped(r, s, sys.modules[__name__])
        CoreRuntime.existing(r, s, sys.modules[__name__])
    # Verify an existing pin BEFORE starting any service, not after MySQL has already booted.
    if s.get('jarSha256'):
        import CoreRuntime
        jar = CoreRuntime.current(s, sys.modules[__name__], r)
    else:
        jar = ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar'
    clip = configure_local_clip(r, s, args)
    secret = dns.configuration(r / 'run.env')
    dbdir = r / 'mysql'
    mysqlbin = Path(s['mysqlBin'])
    if not dbdir.exists():
        checked([str(mysqlbin / 'mysqld.exe'), '--no-defaults', '--initialize-insecure', '--basedir=' + str(mysqlbin.parent), '--datadir=' + str(dbdir), '--console'], log=r / 'mysql-initialize-private.log')
    env = dict(os.environ)
    env.pop('MYSQL_PWD', None)
    if not alive(s['processes'].get('mysql')):
        s['processes']['mysql'] = spawn(r, 'mysql', [str(mysqlbin / 'mysqld.exe'), '--no-defaults', '--basedir=' + str(mysqlbin.parent), '--datadir=' + str(dbdir), '--bind-address=127.0.0.1', '--port=' + str(s['mysqlPort']), '--mysqlx=0', '--skip-log-bin', '--console'], env, str(dbdir))
        save(r / 'state-private.json', s)
    for _ in range(80):
        with socket.socket() as sock:
            if sock.connect_ex(('127.0.0.1', s['mysqlPort'])) == 0:
                break
        time.sleep(0.5)
    if not s.get('dbInitialized'):
        try:
            mysql(r, s, 'SELECT 1;')
        except GateError:
            sql = "CREATE DATABASE fragpicker_core CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; ALTER USER 'root'@'localhost' IDENTIFIED BY '" + secret['DB_PASSWORD'] + "';"
            checked([str(mysqlbin / 'mysql.exe'), '--no-defaults', '--host=127.0.0.1', '--port=' + str(s['mysqlPort']), '--user=root'], env, sql.encode())
        s['dbInitialized'] = True
        save(r / 'state-private.json', s)
    appenv = dict(os.environ, **secret)
    appenv.pop('MEDIA_CLIP_DIR', None)
    appenv.update({'DB_URL': 'jdbc:mysql://127.0.0.1:' + str(s['mysqlPort']) + '/fragpicker_core?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&sslMode=DISABLED', 'DB_USERNAME': 'root', 'SERVER_PORT': str(s['httpPort']),
                   'MEDIA_WORKER_TOKEN': secret['MEDIA_WORKER_TOKEN'], 'VISUAL_CLIENT_ENDPOINT': 'http://127.0.0.1:' + str(s['mediaPort']), 'INDEX_RUNTIME_DIRECTORY': str(r / 'native'), 'MEDIA_TEMP_DIR': str(r / 'media-temp')})
    for k in ['AI_CHAT_ENABLED','PARSEVIDEO_ENABLED','OSS_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED','MEDIA_WORKER_ENABLED','TRANSCRIPTION_WORKER_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED','KNOWLEDGE_INDEX_ENABLED','MEDIA_CLEANUP_ENABLED','VISUAL_CLIENT_ENABLED','VISUAL_WORKER_ENABLED','VISUAL_OCR_ENABLED','VISUAL_INDEX_REFRESH_ENABLED']:
        appenv[k] = 'true'
    for k in ['DIGEST_WORKER_ENABLED','DIGEST_SCHEDULE_ENABLED','VISUAL_SEMANTIC_ENABLED','CLAIMS_EXTRACT_WITH_ENRICHMENT','CLAIMS_COMPARE_WITH_ENRICHMENT','CONCEPTS_EXTRACT_WITH_ENRICHMENT','CLAIMS_MANUAL_COMPARE_ENABLED','REVIEW_GENERATION_ENABLED','FEYNMAN_GENERATION_ENABLED','ACTION_AI_ENABLED']:
        appenv[k] = 'false'
    if clip:
        appenv.update(MEDIA_CLIP_DIR=clip['directory'], VISUAL_SEMANTIC_ENABLED='true')
    appenv['SEARCH_RERANK_ENABLED'] = 'false'
    if getattr(args, 'rerank_dir', None):
        # Pinned worker implementation verifies both files before loading; no runtime download.
        directory = Path(args.rerank_dir).resolve(strict=True)
        code = "import rerank; r=rerank.rank('本地启动检查',['本地模型启动检查']); assert r.get('status')=='OK'; print('LOCAL_RERANK_READY')"
        envcheck = dict(os.environ, MEDIA_RERANK_DIR=str(directory))
        result = subprocess.run([str(ROOT / '.tools/media-env/Scripts/python.exe'), '-c', code], cwd=ROOT / 'MediaWorker',
                                env=envcheck, capture_output=True, timeout=60, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        require(result.returncode == 0 and result.stdout.strip() == b'LOCAL_RERANK_READY', 'RERANK_CPU_PREFLIGHT_FAILED')
        appenv.update(MEDIA_RERANK_DIR=str(directory), SEARCH_RERANK_ENABLED='true',
                      SEARCH_RERANK_ENDPOINT='http://127.0.0.1:' + str(s['mediaPort']), SEARCH_RERANK_TIMEOUT='5s')
    if readonly:
        for k in ['AI_CHAT_ENABLED','PARSEVIDEO_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED',
                  'MEDIA_WORKER_ENABLED','TRANSCRIPTION_WORKER_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED',
                  'KNOWLEDGE_INDEX_ENABLED','MEDIA_CLEANUP_ENABLED','VISUAL_WORKER_ENABLED','VISUAL_INDEX_REFRESH_ENABLED',
                  'VISUAL_EMBEDDING_WORKER_ENABLED','DISCOVERY_WORKER_ENABLED','OFFLINE_WORKER_ENABLED',
                  'EXPORT_WORKER_ENABLED','REPORT_WORKER_ENABLED']:
            appenv[k] = 'false'
    if existing_chat:
        # An explicit exception for one manually initiated chat acceptance; workers above remain off.
        appenv.update(AI_CHAT_ENABLED='true', CHAT_MAX_CONCURRENT='1', AI_CHAT_MAX_OUTPUT_TOKENS='1024')
    appenv.update({'VISUAL_FRAME_LIMIT': '12', 'TRANSCRIPTION_QUERY_DELAY': '15s'})
    if not alive(s['processes'].get('media')):
        python = ROOT / '.tools/media-env/Scripts/python.exe'
        s['processes']['media'] = spawn(r, 'media', [str(python), '-m', 'uvicorn', 'main:app', '--host', '127.0.0.1', '--port', str(s['mediaPort']), '--workers', '1', '--log-level', 'error'], appenv, '--port ' + str(s['mediaPort']), ROOT / 'MediaWorker')
        save(r / 'state-private.json', s)
    if not alive(s['processes'].get('java')):
        extra = []
        if not readonly:
            parser = urllib.request.Request(config_url := appenv['PARSEVIDEO_BASE_URL'].rstrip('/') + '/video/share/url/parse?' + urllib.parse.urlencode({'url': s['sourceUrl']}))
            with urllib.request.urlopen(parser, timeout=45) as response:
                parsed = json.loads(response.read(1048577))
            require(parsed.get('code') == 200, 'PARSER_NOT_READY')
            extra = [urllib.parse.urlsplit(parsed['data'][k]).hostname for k in ['video_url', 'cover_url'] if parsed['data'].get(k)]
        hosts = dns.cloud_hosts(secret, True)
        for h in extra:
            require(dns.hostname(h), 'BAD_CDN_HOST')
            if h not in hosts:
                hosts.append(h)
        text, proof = dns.snapshot(hosts)
        (r / 'test-jvm.hosts').write_text(text, encoding='ascii')
        save(r / 'dns-evidence.json', proof)
        checksum = hashlib.sha256(jar.read_bytes()).hexdigest()
        require(not s.get('jarSha256') or s['jarSha256'] == checksum, 'RESUME_JAR_CHANGED')
        s['jarSha256'] = checksum
        java = Path(os.environ['JAVA_HOME']) / 'bin/java.exe'
        marker = '-Dfragpicker.core.run=' + s['runId']
        s['processes']['java'] = spawn(r, 'java', [str(java), '-Xmx2048m', marker, '-Djdk.net.hosts.file=' + str(r / 'test-jvm.hosts'), '-jar', str(jar), '--spring.profiles.active=database', '--server.address=127.0.0.1'], appenv, marker)
        save(r / 'state-private.json', s)
    base = 'http://127.0.0.1:' + str(s['httpPort'])
    for _ in range(240):
        require(alive(s['processes']['java']), 'BACKEND_EXITED_INSPECT_PRIVATE_LOGS')
        try:
            if api(base, 'GET', '/actuator/health').get('status') == 'UP':
                break
        except Exception:
            time.sleep(0.5)
    else:
        raise GateError('BACKEND_HEALTH_DEADLINE')
    if not s.get('ownerNamespaceReady'):
        count = int(mysql(r, s, 'SELECT COUNT(*) FROM fragpicker_core.users;').strip())
        require(count == 0, 'NON_EMPTY_TEST_DATABASE_REQUIRES_RECONCILIATION')
        mysql(r, s, 'ALTER TABLE fragpicker_core.users AUTO_INCREMENT=' + str(s['ownerFloor']) + ';')
        s['ownerNamespaceReady'] = True
        save(r / 'state-private.json', s)
    account(r, s)
    s['phase'] = 'SERVICES_READY'
    save(r / 'state-private.json', s)
    print('CORE_SERVICES_READY: isolated persistent database, high-id test owner, real production JAR/OCR service; no new video submitted by this runner', flush=True)
    print('CORE_API_PORT=' + str(s['httpPort']), flush=True)
    while not (r / 'stop.request').exists():
        time.sleep(5)
        if (r / 'stop.request').exists():
            break
        require(all(alive(v) for v in s['processes'].values()), 'CORE_CHILD_PROCESS_EXITED_STATE_RETAINED')
    stop_children(r, s)


def stop_children(r, s):
    # Only exact PID+creation timestamp+command marker matches belong to this run.
    for name in ['java', 'media']:
        meta = s['processes'].get(name)
        if alive(meta):
            checked(['taskkill', '/PID', str(meta['pid']), '/T', '/F'])
    if alive(s['processes'].get('mysql')):
        env = dict(os.environ, MYSQL_PWD=dns.configuration(r / 'run.env')['DB_PASSWORD'])
        checked([str(Path(s['mysqlBin']) / 'mysqladmin.exe'), '--no-defaults', '--host=127.0.0.1', '--port=' + str(s['mysqlPort']), '--user=root', 'shutdown'], env)
    print('CORE_SERVICES_STOPPED: database/files retained; no remote media/tasks automatically deleted', flush=True)


def status(r):
    s = load(r)
    print(json.dumps({'phase': s['phase'], 'httpPort': s['httpPort'], 'processes': {k: alive(v) for k, v in s['processes'].items()}, 'fragmentRecorded': bool(s.get('fragmentId'))}))


def capture(r, wait_seconds):
    s = load(r)
    base, token = account(r, s)
    deadline = time.monotonic() + wait_seconds
    last = None
    while True:
        if not s.get('fragmentId'):
            dates = {datetime.now(timezone(timedelta(hours=8))).date(), datetime.fromisoformat(s['createdAt']).astimezone(timezone(timedelta(hours=8))).date()}
            hits = []
            for day in dates:
                hits += api(base, 'GET', '/api/v1/fragments?date=' + str(day) + '&limit=20', token=token)['items']
            ids = {v['fragmentId'] for v in hits}
            require(len(ids) == 1, 'EXPECTED_ONE_SUBMITTED_VIDEO_FROM_ANDROID')
            s['fragmentId'] = next(iter(ids))
            save(r / 'state-private.json', s)
        id = s['fragmentId']
        state = api(base, 'GET', '/api/v1/fragments/' + str(id), token=token)
        visual = api(base, 'GET', '/api/v1/visual/' + str(id) + '?limit=20', token=token)
        require(state['sourceUrl'] == s['sourceUrl'], 'SUBMITTED_SOURCE_CHANGED')
        current = (state['status'], state['errorCode'], visual['status'])
        if current != last:
            print('CORE_PIPELINE_STATUS=' + json.dumps(current), flush=True)
            last = current
        if state['status'] == 'READY' and visual['status'] in ['READY', 'PARTIAL', 'FAILED']:
            content = api(base, 'GET', '/api/v1/fragments/' + str(id) + '/content', token=token)
            transcript = api(base, 'GET', '/api/v1/fragments/' + str(id) + '/transcript?limit=20', token=token)
            require(content['sentenceCount'] > 0 and transcript['items'], 'REAL_SPEECH_EVIDENCE_MISSING')
            candidates = [v for v in transcript['items'] if 8 <= len(v['text']) <= 200 and v['startMs'] >= 5000]
            require(candidates, 'NO_NONINTRO_TIMED_EVIDENCE')
            evidence = candidates[0]
            query = evidence['text'][:80]
            results = api(base, 'POST', '/api/v1/search/segments?mode=HYBRID&perVideo=3', {'query': query, 'limit': 5}, token)
            own = [v for v in results['items'] if v['fragmentId'] == id and v.get('match', {}).get('startMs') is not None]
            require(own, 'REAL_INDEX_RETRIEVAL_FAILED')
            save(r / 'api-evidence-private.json', {'version': VERSION, 'fragmentId': id, 'content': content, 'transcript': transcript, 'visual': visual, 'query': query, 'hit': own[0]})
            s['phase'] = 'API_VERIFIED'
            save(r / 'state-private.json', s)
            print('CORE_API_VERIFIED: same real video, private media, transcription, local BGE index and timed hybrid hit; visual=' + visual['status'], flush=True)
            return
        require(state['status'] != 'FAILED', 'CORE_PIPELINE_FAILED_' + str(state['errorCode']))
        require(time.monotonic() < deadline, 'OBSERVATION_DEADLINE_STATE_RETAINED_NO_RESUBMISSION')
        time.sleep(5)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('action', choices=['serve', 'status', 'capture', 'stop', 'repin-runtime'])
    p.add_argument('--run-dir', required=True)
    p.add_argument('--env-file', default=str(ROOT / 'Server/.env'))
    p.add_argument('--video-url')
    p.add_argument('--confirm-billable', action='store_true')
    p.add_argument('--clip-dir', help='Explicit verified local Chinese CLIP directory; CPU preflight, no download')
    p.add_argument('--rerank-dir', help='Explicit pinned local CPU reranker; no model download')
    p.add_argument('--read-only', action='store_true', help='Existing corpus only; disable cloud AI, parser and ingestion/enrichment workers')
    p.add_argument('--allow-existing-chat', action='store_true', help='Explicit paid-chat exception with --read-only, --confirm-billable and --rerank-dir; does not enable ingestion')
    p.add_argument('--runtime-jar', help='Explicit tested JAR for a stopped-fixture pin transition')
    p.add_argument('--expected-current-sha')
    p.add_argument('--expected-sha')
    p.add_argument('--mysql-bin', default='C:/Program Files/MySQL/MySQL Server 8.0/bin')
    p.add_argument('--wait-seconds', type=int, default=1800)
    args = p.parse_args()
    try:
        r = location(args.run_dir)
        if args.action == 'serve':
            import CoreRuntime
            with CoreRuntime.lease(r):
                serve(r, args)
        elif args.action == 'repin-runtime':
            import CoreRuntime
            with CoreRuntime.lease(r):
                CoreRuntime.repin(r, args, sys.modules[__name__])
        elif args.action == 'status':
            status(r)
        elif args.action == 'capture':
            capture(r, args.wait_seconds)
        else:
            load(r)
            (r / 'stop.request').write_text('requested\n')
            print('Stop requested; state retained, no new task submission')
        return 0
    except Exception as e:
        print('CORE_GATE_FAILED: ' + (str(e) if isinstance(e, GateError) else type(e).__name__) + '; private state retained; no automatic resubmission', flush=True)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
