"""Existing real corpus acceptance. No video submission, cloud chat, reindex or paid analysis."""
from contextlib import contextmanager
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import time

import CoreChain as core
import CoreRuntime as runtime

MODEL = 'Xenova/bge-reranker-base:cbd4c47f870c4bb77534e06b8853de9c6e958b82:int8:v1'
ADB = Path(os.environ.get('ANDROID_HOME', 'D:/Android/Sdk')) / 'platform-tools/adb.exe'
SQL = """USE fragpicker_core; SET SESSION group_concat_max_len=16777216;
SELECT 'FRAGMENTS',COUNT(*) FROM fragments;
SELECT 'TINGWU',COUNT(*) FROM fragment_transcriptions;
SELECT 'FRAME_TASKS',COUNT(*) FROM visual_embedding_backfills;
SELECT 'VECTORS',COUNT(*),SHA2(GROUP_CONCAT(SHA2(vector_bytes,256) ORDER BY fragment_id,at_ms SEPARATOR ''),256) FROM visual_embeddings;
SELECT 'CHAT_TURNS',COUNT(*) FROM chat_turns;
SELECT 'USAGE',COUNT(*) FROM model_usage;
SELECT 'ACTIVE_TOPICS',COUNT(*) FROM learning_topics WHERE deleted_at IS NULL;
SELECT 'MEMBERSHIPS',COUNT(*) FROM learning_topic_fragments;
SELECT 'MIGRATIONS',COUNT(*),MAX(version) FROM flyway_schema_history WHERE success=1;
"""


def checked(args, log=None, timeout=900, env=None):
    if log:
        with log.open('wb') as out:
            p = subprocess.run(args, cwd=core.ROOT, stdout=out, stderr=subprocess.STDOUT,
                               env=env, timeout=timeout, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        core.require(p.returncode == 0, 'LIVE_COMMAND_FAILED_' + log.stem)
        return log.read_bytes()
    return core.checked(args, env=env)


@contextmanager
def running(r, output, phase, rerank):
    s = core.load(r); runtime.stopped(r, s, core)
    (r / 'stop.request').unlink(missing_ok=True)
    log = output / (phase + '-services-private.log')
    command = ['python', '-X', 'utf8', str(core.ROOT / 'Server/scripts/CoreChain.py'), 'serve', '--run-dir', str(r),
               '--confirm-billable', '--read-only', '--clip-dir', str(core.ROOT / '.tools/clip')]
    if rerank:
        command += ['--rerank-dir', str(core.ROOT / '.tools/reranker')]
    with log.open('wb') as stream:
        process = subprocess.Popen(command, cwd=core.ROOT, stdout=stream, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    try:
        deadline = time.monotonic() + 240
        while 'CORE_SERVICES_READY' not in log.read_text(encoding='utf-8', errors='replace'):
            core.require(process.poll() is None, 'LIVE_SERVICES_EXITED_' + phase)
            core.require(time.monotonic() < deadline, 'LIVE_SERVICES_OBSERVATION_DEADLINE')
            time.sleep(1)
        s = core.load(r); base, token = core.account(r, s)
        print('LIVE_PHASE_READY=' + phase, flush=True)
        yield s, base, token
    finally:
        (r / 'stop.request').write_text('requested\n')
        if process.poll() is None:
            process.wait(timeout=120)
        with runtime.lease(r):
            s = core.load(r)
            if any(core.alive(v) for v in s['processes'].values()):
                core.stop_children(r, s)
            runtime.stopped(r, s, core)


def repin(r, jar, old, new):
    args = argparse.Namespace(runtime_jar=str(jar), expected_current_sha=old, expected_sha=new)
    with runtime.lease(r):
        runtime.repin(r, args, core)


def search(base, token, mode, query):
    return core.api(base, 'POST', '/api/v1/search/segments?mode=' + mode + '&perVideo=3', {'query': query, 'limit': 20}, token)


def old_api(base, token, query):
    result = search(base, token, 'HYBRID', query)
    core.require(result['items'], 'OLD_HYBRID_EMPTY')
    try:
        search(base, token, 'HYBRID_RERANK', query)
    except core.GateError as e:
        core.require(str(e) == 'API_HTTP_400', 'UNEXPECTED_OLD_MODE_RESULT')
    else:
        raise core.GateError('OLD_RUNTIME_UNEXPECTEDLY_SUPPORTS_RERANK')
    return result


def adb(*args):
    return checked([str(ADB), '-s', 'emulator-5586', *args])


def instrument_command(options):
    remote = ['am', 'instrument', '-w', '-r']
    for key, value in options.items():
        remote += ['-e', key, value]
    remote += ['com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner']
    return [str(ADB), '-s', 'emulator-5586', 'shell', shlex.join(remote)]


def install(output, app, tests):
    core.require(shutil.disk_usage(output).free > 2 * 1024**3, 'LIVE_DISK_HEADROOM_REQUIRED')
    for pkg, path in [('com.fragpicker.android', app), ('com.fragpicker.android.test', tests)]:
        core.require(b'Success' in adb('install', '-r', str(path)), 'LIVE_APK_INSTALL_FAILED')
        remote = adb('shell', 'pm', 'path', pkg).decode().strip()
        core.require(remote.startswith('package:/data/app/') and '\n' not in remote, 'LIVE_APK_PATH_INVALID')
        digest = adb('shell', 'sha256sum', remote[8:]).decode().split()[0]
        core.require(digest == hashlib.sha256(path.read_bytes()).hexdigest(), 'LIVE_APK_HASH_MISMATCH')
        core.require(adb('shell', 'cmd', 'package', 'compile', '-m', 'speed', pkg).strip() == b'Success', 'LIVE_PACKAGE_COMPILE_FAILED')


def run(args):
    r = core.location(args.run_dir); output = core.location(args.output_dir)
    s = core.load(r); old = runtime.current(s, core, r); oldsha = s['jarSha256']
    core.require(oldsha == args.expected_current_sha, 'LIVE_OLD_PIN_MISMATCH')
    jar = runtime.path(str(Path(args.jar).resolve()), core)
    core.require(hashlib.sha256(jar.read_bytes()).hexdigest() == args.expected_sha, 'LIVE_NEW_JAR_MISMATCH')
    # These are the last normal HTTPS binaries actually verified by the preceding module.
    normal = core.ROOT / '.fragpicker-runtime/android-rerank-d14dae5'
    main_apk, test_apk = normal / 'modified.apk', normal / 'modified-tests.apk'
    for path, digest in [(main_apk, '27e581f28146a56d68135cdd51b0c1a92c5672459a71eee7c18f3cad5a5be0ea'),
                         (test_apk, '65f38cd4213145060484d2bd21262f9f25cfd1b2f5807ee0fa60612883d3aa2d')]:
        core.require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, 'NORMAL_DELIVERY_CHANGED')
    upgraded = False; passed = False
    try:
        with running(r, output, 'baseline', False) as (s, base, token):
            before = core.mysql(r, s, SQL); (output / 'baseline-counts.txt').write_bytes(before)
            transcript = core.api(base, 'GET', '/api/v1/fragments/' + str(s['fragmentId']) + '/transcript?limit=20', token=token)['items']
            sentence = next(x for x in transcript if 8 <= len(x['text']) <= 200 and 5000 <= x['startMs'] <= 200000)
            query = sentence['text'][:80]
            baseline = old_api(base, token, query)
            core.save(output / 'baseline-result-private.json', baseline)
        repin(r, jar, oldsha, args.expected_sha); upgraded = True
        with running(r, output, 'upgraded', True) as (s, base, token):
            core.require(core.mysql(r, s, SQL) == before, 'LIVE_CORPUS_CHANGED_BEFORE_DEVICE')
            secret = core.dns.configuration(r / 'run.env')
            warm = core.api('http://127.0.0.1:' + str(s['mediaPort']), 'POST', '/internal/v1/rerank',
                            {'query': '本地启动检查', 'documents': ['本地启动检查']}, secret['MEDIA_WORKER_TOKEN'])
            core.require(warm.get('model') == MODEL, 'LIVE_MODEL_IDENTITY_MISMATCH')
            baseline_new = search(base, token, 'HYBRID', query)
            core.require(baseline_new['items'] == baseline['items'], 'LIVE_HYBRID_BASELINE_CHANGED')
            ranked = search(base, token, 'HYBRID_RERANK', query)
            core.require(ranked.get('ranking', {}).get('state') == 'APPLIED' and ranked['ranking'].get('model') == MODEL, 'LIVE_MODEL_NOT_APPLIED')
            hit = next(x for x in ranked['items'] if x['fragmentId'] == s['fragmentId'] and x['match']['startMs'] >= 5000)
            target = hit['match']['startMs']
            core.save(output / 'reranked-result-private.json', ranked)
            print('LIVE_API_APPLIED target=' + str(target), flush=True)
            command = ['cmd', '/c', str(core.ROOT / 'Android/gradlew.bat'), '-p', str(core.ROOT / 'Android'), '--offline', '--no-daemon',
                       '-PAPI_BASE_URL=http://10.0.2.2:' + str(s['httpPort']), ':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:lintDebug']
            checked(command, output / 'android-build.log', timeout=900)
            loopapp, looptests = output / 'loopback.apk', output / 'loopback-tests.apk'
            shutil.copyfile(core.ROOT / 'Android/app/build/outputs/apk/debug/app-debug.apk', loopapp)
            shutil.copyfile(core.ROOT / 'Android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk', looptests)
            install(output, loopapp, looptests)
            account = json.loads((r / 'account-private.json').read_text())
            options = {'class': 'com.fragpicker.android.RerankLiveDeviceIntegrationTest', 'realBackend': 'true', 'rerankLive': 'true',
                       'coreApiPort': str(s['httpPort']), 'coreFragment': str(s['fragmentId']), 'coreUsername': account['username'],
                       'corePassword': account['password'], 'coreInstance': s['serverInstanceId'], 'coreOwnerFloor': str(s['ownerFloor']),
                       'query': query, 'targetMs': str(target)}
            command = instrument_command(options)
            data = checked(command, output / 'device-private.log', timeout=600).decode('utf-8', errors='replace')
            core.require('OK (1 test)' in data and 'REAL_RERANK_DEVICE_OK' in data and not any(x in data for x in
                         ['FAILURES!!!', 'INSTRUMENTATION_FAILED', 'INSTRUMENTATION_STATUS_CODE: -3']), 'LIVE_DEVICE_TEST_FAILED')
            for name in ['rerank-live-device.json', 'rerank-live-result.png', 'rerank-live-playback.png', 'rerank-live-surface.png']:
                (output / name).write_bytes(adb('exec-out', 'run-as', 'com.fragpicker.android', 'cat', 'files/' + name))
            after = core.mysql(r, s, SQL); (output / 'upgraded-counts.txt').write_bytes(after)
            core.require(before == after, 'LIVE_CORPUS_OR_PAID_USAGE_CHANGED')
        repin(r, old, args.expected_sha, oldsha); upgraded = False
        with running(r, output, 'rollback', False) as (s, base, token):
            restored = old_api(base, token, query)
            core.require(restored['items'] == baseline['items'], 'LIVE_ROLLBACK_SEARCH_CHANGED')
            core.require(core.mysql(r, s, SQL) == before, 'LIVE_ROLLBACK_CORPUS_CHANGED')
        repin(r, jar, oldsha, args.expected_sha); upgraded = True
        passed = True
        print('REAL_RERANK_CHAIN_OK android=REAL java=REAL bge=REAL reranker=CPU playback=DECODED corpus=UNCHANGED rollback=VERIFIED', flush=True)
    finally:
        if not passed and upgraded:
            repin(r, old, args.expected_sha, oldsha)
        install(output, main_apk, test_apk)
        core.save(output / 'final-status.json', {'passed': passed, 'coreStopped': True, 'normalApkRestored': True,
                  'runtimeSha256': core.load(r)['jarSha256'], 'rootJarSha256': hashlib.sha256((core.ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar').read_bytes()).hexdigest()})
        print('NORMAL_HTTPS_APK_RESTORED services=STOPPED', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run-dir', required=True); parser.add_argument('--output-dir', required=True)
    parser.add_argument('--jar', required=True); parser.add_argument('--expected-current-sha', required=True)
    parser.add_argument('--expected-sha', required=True)
    try:
        run(parser.parse_args())
    except Exception as e:
        print('LIVE_GATE_FAILED: ' + (str(e) if isinstance(e, core.GateError) else type(e).__name__) + '; inspect private phase logs', flush=True)
        raise SystemExit(1)
