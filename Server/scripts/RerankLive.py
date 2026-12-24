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
import urllib.request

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
SELECT 'OCR_OK',COUNT(*) FROM fragment_visual_frames WHERE ocr_status='OK';
SELECT 'NOTES',COUNT(*) FROM knowledge_segments WHERE note IS NOT NULL AND CHAR_LENGTH(TRIM(note))>0;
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
        try:
            if process.poll() is None:
                try:
                    process.wait(timeout=120)
                except subprocess.TimeoutExpired:
                    pass  # Not terminal: inspect and stop only owned handles below.
        finally:
            try:
                with runtime.lease(r):
                    s = core.load(r)
                    if any(core.alive(v) for v in s['processes'].values()):
                        core.stop_children(r, s)
                    runtime.stopped(r, s, core)
            finally:
                if process.poll() is None:
                    process.terminate()  # This exact Popen handle, never an unrelated PID.
                    process.wait(timeout=30)
        with runtime.lease(r):
            runtime.stopped(r, core.load(r), core)


def repin(r, jar, old, new):
    args = argparse.Namespace(runtime_jar=str(jar), expected_current_sha=old, expected_sha=new)
    with runtime.lease(r):
        runtime.repin(r, args, core)


def search(base, token, mode, query, unified=False):
    endpoint = '/api/v1/search/unified' if unified else '/api/v1/search/segments'
    return core.api(base, 'POST', endpoint + '?mode=' + mode + '&perVideo=3', {'query': query, 'limit': 20}, token)


def old_api(base, token, query, unified=False, evidence=None):
    result = search(base, token, 'RRF' if unified else 'HYBRID', query, unified)
    core.require(result['items'], 'OLD_HYBRID_EMPTY')
    try:
        requested = search(base, token, 'LOCAL_RERANK' if unified else 'HYBRID_RERANK', query, unified)
    except core.GateError as e:
        core.require(str(e) == 'API_HTTP_400', 'UNEXPECTED_OLD_MODE_RESULT')
        behavior = 'HTTP_400'
    else:
        # Older unified controllers had no mode parameter: Spring ignored the new query
        # parameter and returned RRF without ranking metadata, not HTTP400.
        core.require(unified and 'ranking' not in requested and 'policy' not in requested
                     and requested.get('items') == result['items'], 'OLD_RUNTIME_UNEXPECTEDLY_SUPPORTS_RERANK')
        behavior = 'IGNORED_RRF_NO_APPLIED'
    if evidence is not None:
        evidence.update(mode='UNIFIED' if unified else 'SEGMENTS', oldRuntimeBehavior=behavior)
    return result


def normal_apks(args):
    values = [getattr(args, name, None) for name in ['normal_app', 'normal_tests', 'normal_app_sha', 'normal_tests_sha']]
    if any(values):
        core.require(all(values), 'NORMAL_DELIVERY_ARGUMENTS_INCOMPLETE')
        paths = [Path(value) for value in values[:2]]
        digests = values[2:]
        for path, digest in zip(paths, digests):
            core.require(not any(p.is_symlink() or p.is_junction() for p in [path, *path.parents]), 'NORMAL_DELIVERY_LINK_REJECTED')
            core.require(path.resolve(strict=True).is_relative_to(core.ROOT / '.fragpicker-runtime') and path.suffix == '.apk', 'NORMAL_DELIVERY_PATH_REJECTED')
            core.require(re.fullmatch('[a-f0-9]{64}', digest) is not None, 'NORMAL_DELIVERY_HASH_REQUIRED')
    else:
        core.require(not getattr(args, 'unified', False), 'UNIFIED_NORMAL_DELIVERY_REQUIRED')
        normal = core.ROOT / '.fragpicker-runtime/android-rerank-d14dae5'
        paths = [normal / 'modified.apk', normal / 'modified-tests.apk']
        digests = ['27e581f28146a56d68135cdd51b0c1a92c5672459a71eee7c18f3cad5a5be0ea',
                   '65f38cd4213145060484d2bd21262f9f25cfd1b2f5807ee0fa60612883d3aa2d']
    for path, digest in zip(paths, digests):
        core.require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, 'NORMAL_DELIVERY_CHANGED')
    return paths


def warm_visual(r, s):
    # The separate CLI preflight does not warm the long-lived HTTP worker. Warm that
    # worker explicitly so old/new/rollback RRF comparisons use the same readiness state.
    secret = core.dns.configuration(r / 'run.env')
    request = urllib.request.Request('http://127.0.0.1:' + str(s['mediaPort']) + '/internal/v1/semantic/text',
        data='本地启动检查'.encode('utf-8'), method='POST',
        headers={'Authorization': 'Bearer ' + secret['MEDIA_WORKER_TOKEN'], 'Content-Type':'text/plain; charset=utf-8'})
    with urllib.request.build_opener(core.dns.NoRedirect()).open(request, timeout=60) as response:
        raw=response.read(32769)
        core.require(len(raw)<=32768, 'LIVE_VISUAL_WARM_RESPONSE_TOO_LARGE')
        value=json.loads(raw)
    core.require(value.get('status')=='OK' and len(value.get('vector',[]))==512, 'LIVE_VISUAL_WARM_FAILED')


def validate_ranking(result, unified):
    ranking = result.get('ranking', {})
    core.require(ranking.get('state') == 'APPLIED' and ranking.get('model') == MODEL
                 and type(ranking.get('candidates')) is int and 1 <= ranking['candidates'] <= 16, 'LIVE_MODEL_NOT_APPLIED')
    if unified:
        core.require(result.get('policy') == 'TEXT_SLOTS_VISUAL_ANCHORED', 'LIVE_UNIFIED_POLICY_MISMATCH')


def playback_hit(result, fragment, unified):
    for hit in result['items']:
        match = hit.get('match', {})
        if hit.get('fragmentId') != fragment or type(match.get('startMs')) is not int or match['startMs'] < 5000:
            continue
        if unified and (match.get('sourceKind') != 'TRANSCRIPT' or not any(
                evidence.get('channel') == 'HYBRID' and evidence.get('match') == match for evidence in hit.get('evidence', []))):
            continue
        return hit
    raise core.GateError('LIVE_OWNED_TRANSCRIPT_PLAYBACK_HIT_MISSING')


def validate_device_proof(proof, fragment, target, unified):
    validate_ranking(proof, unified)
    core.require(proof.get('searchMode') == ('UNIFIED' if unified else 'SEGMENTS'), 'LIVE_DEVICE_MODE_MISMATCH')
    fields = ['fragmentId','targetMs','firstMs','advancedMs','surfacePositionMs','durationMs']
    core.require(all(type(proof.get(field)) is int for field in fields), 'LIVE_DEVICE_TIME_INVALID')
    core.require(proof['fragmentId'] == fragment and proof['targetMs'] == target
                 and target <= proof['firstMs'] <= target + 3500
                 and proof['firstMs'] + 700 <= proof['advancedMs'] <= target + 5000
                 and target <= proof['surfacePositionMs'] <= target + 5000
                 and proof['durationMs'] > proof['surfacePositionMs'], 'LIVE_DEVICE_PLAYBACK_MISMATCH')
    core.require(type(proof.get('surfaceRatio')) in (int,float)
                 and .03 <= proof['surfaceRatio'] <= .90, 'LIVE_DEVICE_FRAME_MISMATCH')
    if unified:
        channels=proof.get('channels')
        core.require(isinstance(channels,list) and all(type(c) is str for c in channels)
                     and len(channels)==len(set(channels)) and 'HYBRID' in channels
                     and set(channels) <= {'HYBRID','NOTES','SCREEN','IMAGES'}, 'LIVE_DEVICE_CHANNELS_INVALID')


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
    unified = getattr(args, 'unified', False)
    main_apk, test_apk = normal_apks(args)
    upgraded = False; passed = False
    try:
        with running(r, output, 'baseline', False) as (s, base, token):
            if unified: warm_visual(r, s)
            before = core.mysql(r, s, SQL); (output / 'baseline-counts.txt').write_bytes(before)
            transcript = core.api(base, 'GET', '/api/v1/fragments/' + str(s['fragmentId']) + '/transcript?limit=20', token=token)['items']
            sentence = next(x for x in transcript if 8 <= len(x['text']) <= 200 and 5000 <= x['startMs'] <= 200000)
            query = sentence['text'][:80]
            compatibility = {}
            baseline = old_api(base, token, query, unified, compatibility)
            core.save(output / 'baseline-compatibility.json', compatibility)
            core.save(output / 'baseline-result-private.json', baseline)
        repin(r, jar, oldsha, args.expected_sha); upgraded = True
        with running(r, output, 'upgraded', True) as (s, base, token):
            if unified: warm_visual(r, s)
            core.require(core.mysql(r, s, SQL) == before, 'LIVE_CORPUS_CHANGED_BEFORE_DEVICE')
            secret = core.dns.configuration(r / 'run.env')
            warm = core.api('http://127.0.0.1:' + str(s['mediaPort']), 'POST', '/internal/v1/rerank',
                            {'query': '本地启动检查', 'documents': ['本地启动检查']}, secret['MEDIA_WORKER_TOKEN'])
            core.require(warm.get('model') == MODEL, 'LIVE_MODEL_IDENTITY_MISMATCH')
            baseline_new = search(base, token, 'RRF' if unified else 'HYBRID', query, unified)
            core.require(baseline_new['items'] == baseline['items'], 'LIVE_HYBRID_BASELINE_CHANGED')
            ranked = search(base, token, 'LOCAL_RERANK' if unified else 'HYBRID_RERANK', query, unified)
            validate_ranking(ranked, unified)
            hit = playback_hit(ranked, s['fragmentId'], unified)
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
                       'query': query, 'targetMs': str(target), 'searchMode': 'UNIFIED' if unified else 'SEGMENTS'}
            command = instrument_command(options)
            data = checked(command, output / 'device-private.log', timeout=600).decode('utf-8', errors='replace')
            core.require('OK (1 test)' in data and 'REAL_RERANK_DEVICE_OK' in data and not any(x in data for x in
                         ['FAILURES!!!', 'INSTRUMENTATION_FAILED', 'INSTRUMENTATION_STATUS_CODE: -3']), 'LIVE_DEVICE_TEST_FAILED')
            for name in ['rerank-live-device.json', 'rerank-live-result.png', 'rerank-live-playback.png', 'rerank-live-surface.png']:
                (output / name).write_bytes(adb('exec-out', 'run-as', 'com.fragpicker.android', 'cat', 'files/' + name))
            validate_device_proof(json.loads((output / 'rerank-live-device.json').read_text()), s['fragmentId'], target, unified)
            after = core.mysql(r, s, SQL); (output / 'upgraded-counts.txt').write_bytes(after)
            core.require(before == after, 'LIVE_CORPUS_OR_PAID_USAGE_CHANGED')
        repin(r, old, args.expected_sha, oldsha); upgraded = False
        with running(r, output, 'rollback', False) as (s, base, token):
            if unified: warm_visual(r, s)
            compatibility = {}
            restored = old_api(base, token, query, unified, compatibility)
            core.save(output / 'rollback-compatibility.json', compatibility)
            core.require(restored['items'] == baseline['items'], 'LIVE_ROLLBACK_SEARCH_CHANGED')
            core.require(core.mysql(r, s, SQL) == before, 'LIVE_ROLLBACK_CORPUS_CHANGED')
        repin(r, jar, oldsha, args.expected_sha); upgraded = True
        passed = True
        print(('REAL_UNIFIED_RERANK_CHAIN_OK' if unified else 'REAL_RERANK_CHAIN_OK') + ' android=REAL java=REAL bge=REAL reranker=CPU playback=DECODED corpus=UNCHANGED rollback=VERIFIED', flush=True)
    finally:
        try:
            if not passed and upgraded:
                repin(r, old, args.expected_sha, oldsha)
        finally:
            # A failed CAS must remain a failure, but must not strand the phone on a
            # loopback test APK. Restore the exact normal delivery independently.
            install(output, main_apk, test_apk)
            with runtime.lease(r):
                runtime.stopped(r, core.load(r), core)
            core.save(output / 'final-status.json', {'passed': passed, 'coreStopped': True, 'normalApkRestored': True,
                      'runtimeSha256': core.load(r)['jarSha256'], 'rootJarSha256': hashlib.sha256((core.ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar').read_bytes()).hexdigest()})
            print('NORMAL_HTTPS_APK_RESTORED services=STOPPED', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run-dir', required=True); parser.add_argument('--output-dir', required=True)
    parser.add_argument('--jar', required=True); parser.add_argument('--expected-current-sha', required=True)
    parser.add_argument('--expected-sha', required=True)
    parser.add_argument('--unified', action='store_true', help='Exercise final fusion and explicit unified UI policy')
    parser.add_argument('--normal-app'); parser.add_argument('--normal-tests')
    parser.add_argument('--normal-app-sha'); parser.add_argument('--normal-tests-sha')
    try:
        run(parser.parse_args())
    except Exception as e:
        print('LIVE_GATE_FAILED: ' + (str(e) if isinstance(e, core.GateError) else type(e).__name__) + '; inspect private phase logs', flush=True)
        raise SystemExit(1)
