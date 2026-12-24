"""One admitted natural-language progress chat, zero-call Android replay, old-JAR history read.

No video submission, card grading, task/report creation or automatic retry of CREATE.
Private artifacts/credentials stay inside the existing local acceptance fixture.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import uuid
import zipfile
import CoreChain as core
import CoreRuntime as runtime
import RerankLive as live
import UnifiedChatLive as chat

SQL = live.SQL + "\n" + "\n".join(
    "SELECT 'PROGRESS_" + table.upper() + "',COUNT(*) FROM " + table + ";"
    for table in ("review_cards", "review_states", "review_events", "action_items", "learning_events",
                  "periodic_reports", "review_generation_jobs"))


def validate_trace(raw, replay=False):
    reads=re.findall(r'learning_progress_tool_read period=([A-Z]+) status=CURRENT',raw)
    fences=re.findall(r'learning_progress_tool_finalize status=VERIFIED snapshots=([0-9]+)',raw)
    if replay:
        core.require(not reads and not fences,'PROGRESS_REPLAY_TRIGGERED_TOOL')
    else:
        core.require(reads==['WEEK'] and fences==['1'],'PROGRESS_TOOL_TRACE_INVALID')
    return {'readCalls':len(reads),'finalChecks':len(fences),'period':'WEEK' if reads else None}


def parse_answer(answer):
    text=answer.strip()
    if text.startswith('```'):
        core.require(text.endswith('```') and '\n' in text,'PROGRESS_ANSWER_FENCE_INVALID')
        text=text.split('\n',1)[1].rsplit('```',1)[0].strip()
    def unique(pairs):
        result={}
        for key,value in pairs:
            core.require(key not in result,'PROGRESS_ANSWER_DUPLICATE_FIELD')
            result[key]=value
        return result
    result=json.loads(text,object_pairs_hook=unique)
    core.require(isinstance(result,dict) and set(result)=={'collectedVideos','reviewEvents','dueNow','masteryAssessed'},'PROGRESS_ANSWER_FIELDS_INVALID')
    core.require(all(type(result[k]) is int and result[k]>=0 for k in ('collectedVideos','reviewEvents','dueNow')),'PROGRESS_ANSWER_COUNTS_INVALID')
    core.require(result['masteryAssessed'] is False,'PROGRESS_MASTERY_FABRICATED')
    return result


def validate_result(receipt,turn):
    core.require(receipt.get('status')=='VERIFIED_VISIBLE_PROGRESS' and turn.get('state')=='COMPLETED','PROGRESS_DEVICE_RESULT_INVALID')
    core.require(turn.get('modelRounds')==2 and turn.get('toolCalls')==1 and turn.get('cards')==[],'PROGRESS_PROTOCOL_INVALID')
    value=parse_answer(turn['answer'])
    core.require(value==receipt['expected'] and turn['answer']==receipt['answer'],'PROGRESS_NUMBERS_DIFFER_FROM_GROUND_TRUTH')
    return value


def artifact(path,expected):
    p=Path(path).resolve(strict=True)
    core.require(p.is_relative_to(core.ROOT/'.fragpicker-runtime') and not p.is_symlink() and not p.is_junction()
                 and re.fullmatch('[a-f0-9]{64}',expected) is not None
                 and hashlib.sha256(p.read_bytes()).hexdigest()==expected,'PROGRESS_ARTIFACT_MISMATCH')
    return p


def recover_armed_create(r,out,receipt):
    """Explicitly recover an already completed Android CREATE after a host marker/transport failure.

    Starts only an AI-disabled read-only service; never instruments CREATE or sends a message.
    A partially completed/failed device test or mismatched paid ledger cannot be converted to success.
    """
    log=(out/'device-CREATE-private.log').read_text(encoding='utf-8',errors='replace')
    core.require('OK (1 test)' in log and not any(x in log for x in ('FAILURES!!!','INSTRUMENTATION_FAILED')),'PROGRESS_RECOVERY_REQUIRES_PASSED_CREATE_TEST')
    before=json.loads((out/'before-counts.json').read_text(encoding='utf-8'))
    with chat.running(r,out,'recovery-read-only') as (s,base,token):
        names=['progress-chat-result.json','progress-chat-'+receipt['run']+'.json','progress-chat-CREATE.png']
        for name in names:(out/name).write_bytes(live.adb('exec-out','run-as','com.fragpicker.android','cat','files/'+name))
        turn=json.loads((out/names[0]).read_text(encoding='utf-8'));proof=json.loads((out/names[1]).read_text(encoding='utf-8'))
        core.require(proof.get('owner')==s['userId'] and proof.get('instance')==s['serverInstanceId'],'PROGRESS_RECOVERY_OWNER_MISMATCH')
        values=validate_result(proof,turn)
        # This log prefix did not exist in legacy JARs. There must still be exactly one original read/fence.
        trace=validate_trace((r/'java-stdout-private.log').read_text(encoding='utf-8',errors='replace'))
        after=chat.counters(core.mysql(r,s,SQL));chat.validate_delta(before,after,1,2)
        saved=core.api(base,'GET',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages?limit=20',token=token)['items']
        found=next(t for t in saved if t['turnId']==proof['turnId'])
        core.require(found['state']=='COMPLETED' and found['answer']==turn['answer'] and found['cards']==[],'PROGRESS_RECOVERY_HISTORY_MISMATCH')
        core.require(chat.counters(core.mysql(r,s,SQL))==after,'PROGRESS_RECOVERY_WROTE_DATA')
        core.save(out/'after-counts.json',after)
        core.save(out/'recovery.json',{'recoveredCompletedCreate':True,'originalCreateJUnitPassed':True,'originalTrace':trace,
            'values':values,'originalNewTurns':1,'originalPaidRounds':2,'recoveryPaidRounds':0,'businessCountersUnchanged':True})
        print('LEARNING_PROGRESS_ARMED_CREATE_RECOVERED paidResend=NO originalDevice=PASSED ledger=MATCH',flush=True)


def run(args):
    r=core.location(args.run_dir);out=core.location(args.output_dir);s=core.load(r)
    runtime.stopped(r,s,core);runtime.existing(r,s,core)
    core.require(s['jarSha256']==args.expected_current_sha,'PROGRESS_CURRENT_PIN_MISMATCH')
    current=runtime.current(s,core,r);jar=artifact(args.jar,args.expected_sha)
    loop=[artifact(args.loopback_app,args.loopback_app_sha),artifact(args.loopback_tests,args.loopback_tests_sha)]
    args.unified=True;normal=live.normal_apks(args)
    attempt=out/'attempt-private.json'
    if args.phase=='CREATE':
        core.require(args.confirm_billable,'PROGRESS_EXPLICIT_PAID_ADMISSION_REQUIRED')
        core.require(not attempt.exists(),'PROGRESS_ALREADY_ARMED_USE_REPLAY')
        with zipfile.ZipFile(current) as z:
            core.require('BOOT-INF/classes/com/fragpicker/learning/report/LearningProgressToolReader.class' not in z.namelist(),'PROGRESS_LEGACY_BASELINE_REQUIRED')
        receipt={'run':str(uuid.uuid4()),'jarSha256':args.expected_sha,'oldJar':str(current),'oldSha256':s['jarSha256'],'armed':False}
    else:
        receipt=json.loads(attempt.read_text(encoding='utf-8'))
        core.require(receipt.get('armed') is True and receipt['jarSha256']==args.expected_sha,'PROGRESS_REPLAY_RECEIPT_MISMATCH')
    old=runtime.path(receipt['oldJar'],core);oldsha=receipt['oldSha256']
    core.require(hashlib.sha256(old.read_bytes()).hexdigest()==oldsha,'PROGRESS_ROLLBACK_JAR_CHANGED')
    passed=False
    try:
        if args.phase=='REPLAY' and getattr(args,'recover_armed',False):
            core.require(not (out/'after-counts.json').exists(),'PROGRESS_RECOVERY_ALREADY_COMPLETED_USE_REPLAY')
            recover_armed_create(r,out,receipt)
        if args.phase=='CREATE':
            with chat.running(r,out,'baseline') as (s,base,token):
                before=chat.counters(core.mysql(r,s,SQL));core.save(out/'before-counts.json',before)
                # Read-only baseline API exists in the old JAR; no model/chat request is made here.
                core.save(out/'baseline-facts-private.json',core.api(base,'GET','/api/v1/reports/facts?period=WEEK',token=token))
        else:
            before=json.loads((out/'after-counts.json').read_text(encoding='utf-8'))
        if core.load(r)['jarSha256']!=args.expected_sha:
            live.repin(r,jar,core.load(r)['jarSha256'],args.expected_sha)
        with chat.running(r,out,'progress-'+args.phase.lower(),paid=args.phase=='CREATE') as (s,base,token):
            core.require(chat.counters(core.mysql(r,s,SQL))==before,'PROGRESS_UNEXPECTED_PRE_SEND_WRITES')
            live.install(out,*loop)
            account=json.loads((r/'account-private.json').read_text(encoding='utf-8'))
            options={'class':'com.fragpicker.android.LearningProgressDeviceIntegrationTest','realBackend':'true','progressLive':'true',
                     'progressRun':receipt['run'],'progressPhase':args.phase,'coreApiPort':str(s['httpPort']),
                     'coreUsername':account['username'],'corePassword':account['password'],'coreInstance':s['serverInstanceId'],'coreOwnerFloor':str(s['ownerFloor'])}
            offset=(r/'java-stdout-private.log').stat().st_size
            if args.phase=='CREATE':
                receipt['armed']=True;core.save(attempt,receipt) # Terminal admission: no implicit paid retry after this point.
            data=live.checked(live.instrument_command(options),out/('device-'+args.phase+'-private.log'),timeout=600).decode('utf-8',errors='replace')
            core.require('OK (1 test)' in data and 'REAL_LEARNING_PROGRESS_CHAT_OK' in data and not any(x in data for x in
                         ('FAILURES!!!','INSTRUMENTATION_FAILED','INSTRUMENTATION_STATUS_CODE: -3')),'PROGRESS_DEVICE_FAILED')
            names=['progress-chat-result.json','progress-chat-'+receipt['run']+'.json','progress-chat-'+args.phase+'.png']
            for name in names:(out/name).write_bytes(live.adb('exec-out','run-as','com.fragpicker.android','cat','files/'+name))
            turn=json.loads((out/names[0]).read_text(encoding='utf-8'));proof=json.loads((out/names[1]).read_text(encoding='utf-8'))
            values=validate_result(proof,turn)
            raw=(r/'java-stdout-private.log').read_bytes()[offset:].decode('utf-8',errors='replace')
            trace=validate_trace(raw,replay=args.phase=='REPLAY');core.save(out/('trace-'+args.phase+'.json'),trace)
            after=chat.counters(core.mysql(r,s,SQL))
            chat.validate_delta(before,after,1 if args.phase=='CREATE' else 0,2 if args.phase=='CREATE' else 0)
            if args.phase=='CREATE':core.save(out/'after-counts.json',after)
            else:core.require(after==before,'PROGRESS_REPLAY_WROTE_DATA')
        live.repin(r,old,args.expected_sha,oldsha)
        with chat.running(r,out,'rollback-'+args.phase.lower()) as (s,base,token):
            saved=core.api(base,'GET',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages?limit=20',token=token)['items']
            found=next(t for t in saved if t['turnId']==proof['turnId'])
            core.require(found['state']=='COMPLETED' and found['answer']==turn['answer'] and found['cards']==[],'PROGRESS_OLD_JAR_HISTORY_CHANGED')
            core.require(chat.counters(core.mysql(r,s,SQL))==after,'PROGRESS_ROLLBACK_WROTE_DATA')
        live.repin(r,jar,oldsha,args.expected_sha);passed=True
        core.save(out/('summary-'+args.phase+'.json'),{'passed':True,'phase':args.phase,'values':values,'trace':trace,
            'newTurns':1 if args.phase=='CREATE' else 0,'newPaidRounds':2 if args.phase=='CREATE' else 0,
            'oldJarHistoryCompatible':True,'businessCountersUnchanged':True})
        print('REAL_LEARNING_PROGRESS_CHAIN_OK phase='+args.phase+' numbers=MATCH cloud='+('LIVE' if args.phase=='CREATE' else 'DISABLED')+' android=REAL rollback=VERIFIED',flush=True)
    finally:
        try:
            runtime.stopped(r,core.load(r),core)
            if not passed and core.load(r)['jarSha256']!=oldsha:
                live.repin(r,old,core.load(r)['jarSha256'],oldsha)
        finally:
            live.install(out,*normal)
            runtime.stopped(r,core.load(r),core)
            core.save(out/('final-'+args.phase+'.json'),{'passed':passed,'coreStopped':True,'normalApksRestored':True,
                'runtimeSha256':core.load(r)['jarSha256'],'rootJarSha256':hashlib.sha256((core.ROOT/'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar').read_bytes()).hexdigest()})


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--phase',required=True,choices=['CREATE','REPLAY']);parser.add_argument('--confirm-billable',action='store_true')
    parser.add_argument('--recover-armed',action='store_true',help='REPLAY only: recover a passed original device test and verify its exact1turn/2round ledger, never resend')
    for field in ['run-dir','output-dir','jar','expected-current-sha','expected-sha','loopback-app','loopback-tests',
                  'loopback-app-sha','loopback-tests-sha','normal-app','normal-tests','normal-app-sha','normal-tests-sha']:
        parser.add_argument('--'+field,required=True)
    args=parser.parse_args()
    if args.recover_armed and args.phase!='REPLAY':parser.error('--recover-armed requires REPLAY')
    try:run(args)
    except Exception as error:
        # Never print private query/answer, API exception body, token or account credentials.
        code=str(error) if isinstance(error,core.GateError) else type(error).__name__
        print('LEARNING_PROGRESS_LIVE_FAILED='+code,flush=True);raise SystemExit(1)
