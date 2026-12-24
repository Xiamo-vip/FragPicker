"""Explicit stopped-fixture JAR transitions. Does not replace the project's runtime JAR."""
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import os
from pathlib import Path
import re
import shutil
import socket
import uuid
import zipfile


@contextmanager
def lease(r):
    with (r / 'runtime.lock').open('a+b') as lock:
        if lock.seek(0, 2) == 0:
            lock.write(b'0'); lock.flush()
        lock.seek(0)
        if os.name == 'nt':
            import msvcrt
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        try:
            yield
        finally:
            lock.seek(0)
            if os.name == 'nt':
                msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(lock, fcntl.LOCK_UN)


def closed(port):
    try:
        with socket.create_connection(('127.0.0.1', port), timeout=5):
            return False
    except ConnectionRefusedError:
        return True
    except OSError:
        # A timeout, firewall drop or failed observation is NOT proof that a port is unused.
        return False


def stopped(r, s, core):
    core.require(not any(core.alive(v) for v in s['processes'].values()), 'RUNTIME_OWNED_PROCESS_LIVE')
    core.require(all(closed(s[k]) for k in ['mysqlPort', 'httpPort', 'mediaPort']), 'RUNTIME_PORT_NOT_CONFIRMED_CLOSED')


def existing(r, s, core):
    core.require(s.get('dbInitialized') and s.get('ownerNamespaceReady')
                 and type(s.get('userId')) is int and s['userId'] >= s['ownerFloor']
                 and type(s.get('fragmentId')) is int and s['fragmentId'] > 0, 'EXISTING_ACCEPTANCE_REQUIRED')
    folder = r / 'mysql'
    core.require(folder.is_dir() and not folder.is_symlink() and not folder.is_junction(), 'READ_ONLY_DATABASE_MISSING_OR_LINKED')


def path(value, core):
    p = Path(value)
    core.require(p.is_absolute(), 'RUNTIME_JAR_ABSOLUTE_PATH_REQUIRED')
    core.require(not any(v.is_symlink() or v.is_junction() for v in [p, *p.parents]), 'RUNTIME_JAR_LINK_REJECTED')
    p = p.resolve(strict=True)
    canonical = core.ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar'
    core.require(p == canonical.resolve() or p.is_relative_to((core.ROOT / '.fragpicker-runtime').resolve()), 'RUNTIME_JAR_OUTSIDE_WORKSPACE')
    core.require(p.is_file() and p.suffix == '.jar', 'RUNTIME_JAR_REQUIRED')
    return p


def current(s, core, r=None):
    p = path(s.get('runtimeJar', str(core.ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar')), core)
    core.require(hashlib.sha256(p.read_bytes()).hexdigest() == s.get('jarSha256'), 'RESUME_JAR_CHANGED')
    if r is not None and s.get('runtimeTransition'):
        identity = s['runtimeTransition']
        core.require(isinstance(identity, str) and re.fullmatch('[a-f0-9]{32}', identity), 'BAD_RUNTIME_TRANSITION')
        import json
        record = json.loads((r / ('runtime-' + identity + '.json')).read_text())
        core.require(record.get('status') == 'APPLIED' and record.get('id') == identity
                     and record.get('new') == {'path': str(p), 'sha256': s['jarSha256']}, 'RUNTIME_TRANSITION_INCOMPLETE')
    return p


def repin(r, args, core):
    s = core.load(r)
    stopped(r, s, core)
    existing(r, s, core)
    for value in [args.expected_current_sha, args.expected_sha]:
        core.require(isinstance(value, str) and re.fullmatch('[a-f0-9]{64}', value), 'EXPLICIT_RUNTIME_HASHES_REQUIRED')
    core.require(s.get('jarSha256') == args.expected_current_sha, 'RUNTIME_COMPARE_AND_SWAP_FAILED')
    old = current(s, core, r)
    new = path(args.runtime_jar, core)
    core.require(hashlib.sha256(new.read_bytes()).hexdigest() == args.expected_sha, 'NEW_RUNTIME_HASH_MISMATCH')
    with zipfile.ZipFile(new) as archive:
        core.require(archive.testzip() is None and 'Start-Class: com.fragpicker.FragPickerApplication' in
                     archive.read('META-INF/MANIFEST.MF').decode(), 'UNEXPECTED_RUNTIME_PACKAGE')
    folder = r / 'runtimes'
    core.require(not folder.is_symlink() and not folder.is_junction(), 'RUNTIME_BACKUP_LINK_REJECTED')
    folder.mkdir(exist_ok=True)
    core.require(shutil.disk_usage(folder).free > old.stat().st_size + 2 * 1024**3, 'RUNTIME_BACKUP_HEADROOM_REQUIRED')
    backup = folder / (args.expected_current_sha + '.jar')
    core.require(not backup.is_symlink() and not backup.is_junction(), 'RUNTIME_BACKUP_LINK_REJECTED')
    if not backup.exists():
        with old.open('rb') as source, backup.open('xb') as output:
            shutil.copyfileobj(source, output); output.flush(); os.fsync(output.fileno())
    core.require(hashlib.sha256(backup.read_bytes()).hexdigest() == args.expected_current_sha, 'RUNTIME_BACKUP_MISMATCH')
    identity = uuid.uuid4().hex
    before = r / ('runtime-' + identity + '-before-private.json')
    core.save(before, s)
    record = {'id': identity, 'at': datetime.now(timezone.utc).isoformat(), 'status': 'PREPARED',
              'old': {'path': str(old), 'sha256': args.expected_current_sha},
              'new': {'path': str(new), 'sha256': args.expected_sha}, 'backup': str(backup)}
    journal = r / ('runtime-' + identity + '.json')
    core.save(journal, record)
    s.update(runtimeJar=str(new), jarSha256=args.expected_sha, runtimeTransition=identity)
    core.save(r / 'state-private.json', s)
    record['status'] = 'APPLIED'; core.save(journal, record)
    print('CORE_RUNTIME_REPINNED old=' + args.expected_current_sha + ' new=' + args.expected_sha, flush=True)
