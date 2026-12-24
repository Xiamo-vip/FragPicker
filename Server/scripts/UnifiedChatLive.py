"""One explicitly admitted cloud chat on existing private corpus, then zero-call replay/rollback.

No submission, OCR, enrichment or reindex. Never retries CREATE after an armed receipt.
"""
from contextlib import contextmanager
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import time
import uuid
import CoreChain as core
import CoreRuntime as runtime
import RerankLive as live


def counters(raw):
    result = {}
    for line in raw.decode('utf-8').splitlines():
        row = line.split('\t')
        core.require(len(row) >= 2 and row[0] not in result, 'CHAT_COUNTERS_INVALID')
        result[row[0]] = row[1:]
    core.require('CHAT_TURNS' in result and 'USAGE' in result, 'CHAT_COUNTERS_MISSING')
    return result


def validate_delta(before, after, turns, rounds):
    core.require(set(before) == set(after), 'CHAT_COUNTER_KEYS_CHANGED')
    for key in before:
        if key not in ('CHAT_TURNS', 'USAGE'):
            core.require(before[key] == after[key], 'CHAT_CORPUS_CHANGED_' + key)
    core.require(int(after['CHAT_TURNS'][0]) - int(before['CHAT_TURNS'][0]) == turns, 'CHAT_TURN_COUNT_MISMATCH')
    core.require(int(after['USAGE'][0]) - int(before['USAGE'][0]) == rounds, 'CHAT_PAID_ROUND_COUNT_MISMATCH')


def validate_trace(text):
    entries = re.findall(r'knowledge_tool_read mode=UNIFIED_RERANK ranking=([A-Z_]+) policy=([A-Z_]+) sources=([0-9]+) partial=(true|false)', text)
    core.require(1 <= len(entries) <= 3, 'CHAT_UNIFIED_TRACE_MISSING')
    core.require(all(state == 'APPLIED' and policy == 'TEXT_SLOTS_VISUAL_ANCHORED' and 1 <= int(count) <= 5
                     for state, policy, count, partial in entries), 'CHAT_RERANK_NOT_APPLIED')
    return [{'ranking': state, 'policy': policy, 'sources': int(count), 'partial': partial == 'true'}
            for state, policy, count, partial in entries]


def validate_playback(proof, video):
    core.require(proof.get('video') == video and proof.get('status') == 'VERIFIED_VISIBLE_FRAME', 'CHAT_DEVICE_PROOF_INVALID')
    fields = ['targetMs', 'initialMs', 'advancedMs', 'framePositionMs', 'citationKey']
    core.require(all(type(proof.get(k)) is int for k in fields), 'CHAT_DEVICE_TIMES_INVALID')
    t = proof['targetMs']
    core.require(t >= 0 and t <= proof['initialMs'] <= t + 5000
                 and proof['initialMs'] + 700 <= proof['advancedMs'] <= t + 5000
                 and t <= proof['framePositionMs'] <= t + 5000, 'CHAT_DEVICE_SEEK_INVALID')
    core.require(type(proof.get('visiblePixelRatio')) in (int, float) and .03 <= proof['visiblePixelRatio'] <= .90,
                 'CHAT_DEVICE_SURFACE_INVALID')
    core.require(proof.get('sourceKind') in ('TRANSCRIPT', 'OCR', 'IMAGE_SIMILARITY'), 'CHAT_DEVICE_SOURCE_INVALID')
    core.require(proof['citationKey'] >= 0, 'CHAT_CITATION_KEY_INVALID')
    if proof['sourceKind'] == 'IMAGE_SIMILARITY':
        core.require(1999999980 <= proof['citationKey'] <= 2000000000, 'CHAT_ALIAS_NOT_PRESERVED')


@contextmanager
def running(r, output, phase, paid=False):
    with runtime.lease(r):
        runtime.stopped(r, core.load(r), core)
        (r / 'stop.request').unlink(missing_ok=True)
    log = output / (phase + '-services-private.log')
    command = ['python', '-X', 'utf8', str(core.ROOT / 'Server/scripts/CoreChain.py'), 'serve', '--run-dir', str(r),
               '--confirm-billable', '--read-only', '--clip-dir', str(core.ROOT / '.tools/clip'),
               '--rerank-dir', str(core.ROOT / '.tools/reranker')]
    if paid:
        command.append('--allow-existing-chat')
    with log.open('wb') as stream:
        process = subprocess.Popen(command, cwd=core.ROOT, stdout=stream, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    try:
        deadline = time.monotonic() + 240
        while 'CORE_SERVICES_READY' not in log.read_text(encoding='utf-8', errors='replace'):
            core.require(process.poll() is None, 'CHAT_SERVICES_EXITED_' + phase)
            core.require(time.monotonic() < deadline, 'CHAT_SERVICES_OBSERVATION_DEADLINE')
            time.sleep(1)
        s = core.load(r); base, token = core.account(r, s)
        live.warm_visual(r, s)
        yield s, base, token
    finally:
        (r / 'stop.request').write_text('requested\n')
        try:
            if process.poll() is None:
                try: process.wait(timeout=120)
                except subprocess.TimeoutExpired: pass  # Still live/unknown; inspect same owned handles.
        finally:
            try:
                with runtime.lease(r):
                    s = core.load(r)
                    if any(core.alive(v) for v in s['processes'].values()): core.stop_children(r, s)
                    runtime.stopped(r, s, core)
            finally:
                if process.poll() is None:
                    process.terminate(); process.wait(timeout=30)


def run(args):
    r = core.location(args.run_dir); out = core.location(args.output_dir)
    s = core.load(r); runtime.stopped(r, s, core)
    old = runtime.current(s, core, r); oldsha = s['jarSha256']
    core.require(oldsha == args.expected_current_sha, 'CHAT_OLD_PIN_MISMATCH')
    jar = runtime.path(str(Path(args.jar).resolve()), core)
    core.require(hashlib.sha256(jar.read_bytes()).hexdigest() == args.expected_sha, 'CHAT_NEW_JAR_MISMATCH')
    args.unified = True
    normal = live.normal_apks(args)
    loop = [Path(args.loopback_app).resolve(strict=True), Path(args.loopback_tests).resolve(strict=True)]
    for p, sha in zip(loop, [args.loopback_app_sha, args.loopback_tests_sha]):
        core.require(p.is_relative_to(core.ROOT / '.fragpicker-runtime') and p.suffix == '.apk'
                     and hashlib.sha256(p.read_bytes()).hexdigest() == sha, 'CHAT_LOOPBACK_APK_CHANGED')
    attempt = out / 'question-attempt-private.json'
    if args.phase == 'CREATE':
        core.require(not attempt.exists(), 'CHAT_ALREADY_ARMED_USE_EXPLICIT_REPLAY')
        receipt = {'run': str(uuid.uuid4()), 'jarSha256': args.expected_sha, 'armed': False}
    else:
        receipt = json.loads(attempt.read_text(encoding='utf-8'))
        core.require(receipt['armed'] and receipt['jarSha256'] == args.expected_sha, 'CHAT_REPLAY_RECEIPT_MISMATCH')
    upgraded = False; passed = False
    try:
        with running(r, out, 'baseline') as (s, base, token):
            before = counters(core.mysql(r, s, live.SQL)); core.save(out / 'before-counts.json', before)
            baseline = live.search(base, token, 'RRF', '面部练习', True)
            core.save(out / 'baseline-search-private.json', baseline)
        live.repin(r, jar, oldsha, args.expected_sha); upgraded = True
        with running(r, out, 'chat', paid=args.phase == 'CREATE') as (s, base, token):
            live.install(out, *loop)
            account = json.loads((r / 'account-private.json').read_text())
            options = {'class': 'com.fragpicker.android.VisualChatDeviceIntegrationTest', 'realBackend': 'true', 'chatLive': 'true',
                       'unifiedKnowledge': 'true', 'visualRun': receipt['run'], 'visualPhase': args.phase,
                       'coreApiPort': str(s['httpPort']), 'coreFragment': str(s['fragmentId']), 'coreUsername': account['username'],
                       'corePassword': account['password'], 'coreInstance': s['serverInstanceId'], 'coreOwnerFloor': str(s['ownerFloor'])}
            offset = (r / 'java-stdout-private.log').stat().st_size
            if args.phase == 'CREATE':
                receipt['armed'] = True; core.save(attempt, receipt)  # Never retry a paid send after this point.
            data = live.checked(live.instrument_command(options), out / ('device-' + args.phase + '-private.log'), timeout=600).decode('utf-8', errors='replace')
            core.require('OK (1 test)' in data and 'REAL_UNIFIED_CHAT_PLAYBACK_OK' in data and not any(x in data for x in
                         ['FAILURES!!!', 'INSTRUMENTATION_FAILED', 'INSTRUMENTATION_STATUS_CODE: -3']), 'CHAT_DEVICE_FAILED')
            names = ['unified-chat-result.json', 'unified-chat-' + receipt['run'] + '.json',
                     'unified-chat-candidates.png', 'unified-chat-playback.png', 'unified-chat-surface.png']
            for name in names: (out / name).write_bytes(live.adb('exec-out', 'run-as', 'com.fragpicker.android', 'cat', 'files/' + name))
            proof = json.loads((out / names[1]).read_text(encoding='utf-8')); validate_playback(proof, s['fragmentId'])
            turn = json.loads((out / names[0]).read_text(encoding='utf-8'))
            core.require(turn['state'] == 'COMPLETED' and 1 <= turn['toolCalls'] <= 3 and 2 <= turn['modelRounds'] <= 4,
                         'CHAT_PERSISTED_RESULT_INVALID')
            raw = (r / 'java-stdout-private.log').read_bytes()[offset:].decode('utf-8', errors='replace')
            if args.phase == 'CREATE': core.save(out / 'retrieval-trace.json', validate_trace(raw))
            else: core.require('knowledge_tool_read' not in raw, 'CHAT_REPLAY_TRIGGERED_RETRIEVAL')
            after = counters(core.mysql(r, s, live.SQL)); core.save(out / 'after-counts.json', after)
            validate_delta(before, after, 1 if args.phase == 'CREATE' else 0, turn['modelRounds'] if args.phase == 'CREATE' else 0)
            session = proof['sessionId']; turnid = proof['turnId']
        live.repin(r, old, args.expected_sha, oldsha); upgraded = False
        with running(r, out, 'rollback') as (s, base, token):
            restored = live.search(base, token, 'RRF', '面部练习', True)
            core.require(restored['items'] == baseline['items'], 'CHAT_ROLLBACK_SEARCH_CHANGED')
            saved = core.api(base, 'GET', f'/api/v1/chat/sessions/{session}/messages?limit=20', token=token)['items']
            found = next(t for t in saved if t['turnId'] == turnid)
            core.require(found['state'] == turn['state'] and found['cards'] == turn['cards'] and found['answer'] == turn['answer'], 'CHAT_OLD_RUNTIME_HISTORY_CHANGED')
            core.require(counters(core.mysql(r, s, live.SQL)) == after, 'CHAT_ROLLBACK_COUNTS_CHANGED')
        live.repin(r, jar, oldsha, args.expected_sha); upgraded = True; passed = True
        print('REAL_UNIFIED_CHAT_CHAIN_OK phase=' + args.phase + ' model=LIVE reranker=CPU android=REAL persisted=YES playback=DECODED rollback=VERIFIED', flush=True)
    finally:
        try:
            if upgraded and not passed: live.repin(r, old, args.expected_sha, oldsha)
        finally:
            live.install(out, *normal)
            runtime.stopped(r, core.load(r), core)
            core.save(out / 'final-status.json', {'passed': passed, 'coreStopped': True, 'normalApkRestored': True,
                      'runtimeSha256': core.load(r)['jarSha256'], 'rootJarSha256': hashlib.sha256((core.ROOT / 'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar').read_bytes()).hexdigest()})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ['run-dir', 'output-dir', 'jar', 'expected-current-sha', 'expected-sha', 'loopback-app', 'loopback-tests',
                  'loopback-app-sha', 'loopback-tests-sha', 'normal-app', 'normal-tests', 'normal-app-sha', 'normal-tests-sha']:
        parser.add_argument('--' + field, required=True)
    parser.add_argument('--phase', choices=['CREATE', 'REPLAY'], required=True)
    try: run(parser.parse_args())
    except Exception as error:
        print('UNIFIED_CHAT_GATE_FAILED: ' + (str(error) if isinstance(error, core.GateError) else type(error).__name__) + '; no automatic paid resend')
        raise SystemExit(1)
