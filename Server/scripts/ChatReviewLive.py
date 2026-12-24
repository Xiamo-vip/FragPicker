"""Existing teaching-video chat -> human approval -> FSRS, with one admitted cloud question.

CREATE is terminally armed before the sole send. STUDY/REPLAY run with cloud chat disabled.
No video ingestion, automatic backfill, production DB import or deletion of test results.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import uuid
import zipfile
import CoreChain as core
import CoreRuntime as runtime
import RerankLive as live
import UnifiedChatLive as chat
from LearningProgressLive import artifact

COUNTERS={'SEGMENTS':'knowledge_segments','REVIEW_CARDS':'review_cards','REVIEW_STATES':'review_states',
          'REVIEW_EVENTS':'review_events','REVIEW_DRAFTS':'chat_review_drafts','REVIEW_APPROVALS':'chat_review_approvals',
          'GENERATION_JOBS':'review_generation_jobs','LEARNING_EVENTS':'learning_events','REPORTS':'periodic_reports'}
SQL=live.SQL.replace('MAX(version)','MAX(CAST(version AS UNSIGNED))')+'\n'+ '\n'.join("SELECT '"+key+"',COUNT(*) FROM "+table+';' for key,table in COUNTERS.items())
CREATE_DELTA={'CHAT_TURNS':1,'USAGE':2,'REVIEW_DRAFTS':1}
STUDY_DELTA={'SEGMENTS':1,'REVIEW_CARDS':1,'REVIEW_STATES':1,'REVIEW_EVENTS':1,'REVIEW_APPROVALS':1}


def delta(before,after,expected):
    core.require(set(before)==set(after),'REVIEW_COUNTER_KEYS_CHANGED')
    for key in before:
        if key in expected:
            core.require(len(before[key])==len(after[key])==1 and int(after[key][0])-int(before[key][0])==expected[key],
                         'REVIEW_COUNTER_DELTA_'+key)
        else:core.require(before[key]==after[key],'REVIEW_UNEXPECTED_WRITE_'+key)


def partial(draft,current):
    core.require(set(draft)==set(current),'REVIEW_COUNTER_KEYS_CHANGED')
    for key in draft:
        if key in STUDY_DELTA:
            core.require(len(current[key])==len(draft[key])==1 and int(current[key][0])-int(draft[key][0]) in (0,1),
                         'REVIEW_PARTIAL_COUNT_'+key)
        else:core.require(draft[key]==current[key],'REVIEW_UNEXPECTED_WRITE_'+key)


def validate(proof,turn,drafts,phase,owner,instance):
    core.require(proof.get('owner')==owner and proof.get('instance')==instance,'REVIEW_PROOF_OWNER_MISMATCH')
    core.require(turn.get('state')=='COMPLETED' and type(turn.get('modelRounds')) is int and 2<=turn['modelRounds']<=4 and type(turn.get('toolCalls')) is int and 1<=turn['toolCalls']<=3
                 and turn.get('cards')==[] and turn.get('reviewQuestionsAvailable') is True,'REVIEW_CHAT_PROTOCOL_INVALID')
    core.require(turn.get('turnId')==proof.get('turnId') and turn.get('sessionId')==proof.get('sessionId')
                 and turn.get('question')==proof.get('question'),'REVIEW_TURN_MISMATCH')
    core.require(drafts.get('status')=='CURRENT' and drafts.get('version')=='CHAT_REVIEW_QUESTIONS_V1'
                 and drafts.get('semanticSupport')=='NOT_ASSESSED' and drafts.get('confirmationRequired') is True
                 and drafts.get('reviewRequired') is True,'REVIEW_DRAFT_INVALID')
    core.require(drafts.get('fragmentId')==proof.get('video') and drafts.get('startMs')==proof.get('startMs')
                 and drafts.get('endMs')==proof.get('endMs'),'REVIEW_RANGE_CHANGED')
    if phase=='NEGATIVE':
        core.require(proof.get('status')=='EMPTY_VISIBLE' and drafts.get('items')==[],'REVIEW_EMPTY_RESULT_INVALID')
        return None
    items=drafts.get('items');core.require(isinstance(items,list) and len(items)==1 and items[0].get('index')==0,'REVIEW_SINGLE_DRAFT_REQUIRED')
    d=items[0].get('draft',{});s=d.get('source',{})
    core.require(d.get('kind')=='QUESTION_ANSWER' and isinstance(d.get('question'),str) and bool(d['question'].strip())
                 and isinstance(d.get('answer'),str) and bool(d['answer'].strip()) and d.get('options')==[]
                 and d.get('correctIndex') is None and d.get('code') is None,'REVIEW_QA_INVALID')
    core.require(s.get('sourceKind')=='TRANSCRIPT' and type(d.get('sourceIndex')) is int and d['sourceIndex']>=0
                 and isinstance(d.get('quote'),str) and bool(d['quote']) and d['quote'] in s.get('text',''),
                 'REVIEW_QUOTE_INVALID')
    if phase=='CREATE':core.require(proof.get('status')=='DRAFT_VISIBLE' and items[0].get('approvedCardId') is None,'REVIEW_PREMATURE_CARD_WRITE')
    else:
        core.require(proof.get('status')=='REVIEW_SAVED' and type(proof.get('cardId')) is int
                     and proof['cardId']>0 and items[0].get('approvedCardId')==proof['cardId'],'REVIEW_APPROVAL_MISMATCH')
        m=proof.get('memory',{});e=proof.get('event',{})
        core.require(m.get('reviewCount')==1 and m.get('interpretation')=='MODEL_ESTIMATE_NOT_MASTERY'
                     and e.get('rating')=='GOOD' and e.get('cardId')==proof['cardId'],'REVIEW_SCORE_INVALID')
    return d


def admission(args,out,s):
    core.require(args.phase in ('CREATE','STUDY','REPLAY','NEGATIVE'),'REVIEW_PHASE_INVALID')
    attempt=out/'attempt-private.json'
    if args.phase=='CREATE':
        core.require(args.confirm_billable,'REVIEW_EXPLICIT_PAID_ADMISSION_REQUIRED')
        core.require(not attempt.exists(),'REVIEW_ALREADY_ARMED_NEVER_REPEAT_CREATE')
        core.require(type(getattr(args,'source_start_ms',None)) is int and type(getattr(args,'source_end_ms',None)) is int and 0<=args.source_start_ms<args.source_end_ms,'REVIEW_EXPLICIT_SOURCE_SELECTION_REQUIRED')
        return {'run':str(uuid.uuid4()),'oldJar':str(runtime.current(s,core)), 'oldSha':s['jarSha256'],
                'newSha':args.expected_sha,'armed':False}
    core.require(attempt.is_file(),'REVIEW_ORIGINAL_RECEIPT_REQUIRED')
    record=json.loads(attempt.read_text(encoding='utf8'))
    core.require(record.get('armed') is True and record.get('newSha')==args.expected_sha,'REVIEW_ORIGINAL_RECEIPT_MISMATCH')
    if args.phase=='NEGATIVE':return record
    core.require((out/'after-CREATE-counts.json').is_file(),'REVIEW_CREATE_MUST_BE_VERIFIED_FIRST')
    if args.phase=='REPLAY':core.require((out/'after-STUDY-counts.json').is_file(),'REVIEW_STUDY_MUST_BE_VERIFIED_FIRST')
    return record


def pull(out,run):
    names=[f'chat-review-live-{run}.json',f'chat-review-live-turn-{run}.json',f'chat-review-live-drafts-{run}.json']
    values=[]
    for name in names:
        b=live.adb('exec-out','run-as','com.fragpicker.android','cat','files/'+name);core.require(len(b)<=131072,'REVIEW_DEVICE_RECEIPT_TOO_LARGE')
        (out/name).write_bytes(b);values.append(json.loads(b))
    return values


def replay_writes(r,s,base,token,proof,draft):
    """Explicit same approval/event replay. Equality and row counts must prove no duplicate effect."""
    turn=proof['turnId'];card=proof['cardId'];owner=s['userId']
    request=core.mysql(r,s,f"USE fragpicker_core; SELECT request_id FROM chat_review_approvals WHERE user_id={owner} AND turn_id={turn} AND draft_index=0 AND card_id={card};").decode().strip()
    core.require(re.fullmatch('[a-f0-9-]{36}',request) is not None and str(uuid.UUID(request))==request,'REVIEW_APPROVAL_UUID_MISSING')
    edited={k:v for k,v in draft['items'][0]['draft'].items() if k!='source'};edited['question']=proof['editedQuestion']
    response=core.api(base,'POST',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages/{turn}/review-questions/approvals',
        {'requestId':request,'draftIndex':0,'inputFingerprint':draft['inputFingerprint'],'confirmed':True,'editedDraft':edited},token)
    core.require(response.get('reused') is True and response['detail']['card']['id']==card,'REVIEW_APPROVAL_REPLAY_NOT_REUSED')
    event=proof['event'];response=core.api(base,'POST',f'/api/v1/reviews/cards/{card}/events',
        {'eventId':event['eventId'],'cardRevision':event['cardRevision'],'rating':event['rating']},token)
    core.require(response.get('reused') is True and response['current']['reviewCount']==1,'REVIEW_EVENT_REPLAY_NOT_REUSED')


def verify_saved_views(r,s,proof,turn,drafts):
    # Android cleanup legitimately revokes its login generation. Never reuse a pre-device token.
    base,token=core.account(r,s)
    saved=core.api(base,'GET',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages?limit=20',token=token)['items']
    core.require(next(x for x in saved if x['turnId']==proof['turnId'])==turn,'REVIEW_HISTORY_DIFFERS_FROM_DEVICE')
    current=core.api(base,'GET',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages/{proof["turnId"]}/review-questions',token=token)
    core.require(current==drafts,'REVIEW_DRAFT_DIFFERS_FROM_DEVICE')
    return base,token


def source_range(base,token,video,start,end):
    core.require(type(start) is int and type(end) is int and 0<=start<end,'REVIEW_EXPLICIT_SOURCE_SELECTION_REQUIRED')
    window=core.api(base,'GET',f'/api/v1/fragments/{video}/transcript/window?atMs={start}',token=token)['items']
    visible=[x for x in window if type(x.get('startMs')) is int and type(x.get('endMs')) is int
             and x['startMs']<end and x['endMs']>start and isinstance(x.get('text'),str) and x['text'].strip()]
    core.require(bool(visible),'REVIEW_SOURCE_RANGE_MISSING')
    # Never silently choose the longest speech/music sentence as educational material.
    return {'startMs':start,'endMs':end,'text':'\n'.join(x['text'] for x in visible[:6])}


def restore_normal(out,paths):
    def matches():
        for pkg,path in zip(('com.fragpicker.android','com.fragpicker.android.test'),paths):
            remote=live.adb('shell','pm','path',pkg).decode().strip()
            if not remote.startswith('package:/data/app/') or '\n' in remote:return False
            if live.adb('shell','sha256sum',remote[8:]).decode().split()[0]!=hashlib.sha256(path.read_bytes()).hexdigest():return False
        return True
    # A failed preflight may not have installed loopback APKs at all; prove exact state, not intent.
    if not matches():live.install(out,*paths)
    core.require(matches(),'REVIEW_NORMAL_APK_RESTORE_UNVERIFIED')


def run(args):
    r=core.location(args.run_dir);out=core.location(args.output_dir);s=core.load(r)
    runtime.stopped(r,s,core);runtime.existing(r,s,core)
    core.require(s['jarSha256']==args.expected_current_sha,'REVIEW_CURRENT_PIN_MISMATCH')
    current=runtime.current(s,core,r);jar=artifact(args.jar,args.expected_sha)
    loop=[artifact(args.loopback_app,args.loopback_app_sha),artifact(args.loopback_tests,args.loopback_tests_sha)]
    args.unified=True;normal=live.normal_apks(args);receipt=admission(args,out,s)
    old=artifact(receipt['oldJar'],receipt['oldSha']);passed=False
    try:
        if args.phase=='CREATE':
            with zipfile.ZipFile(current) as z:core.require('BOOT-INF/classes/com/fragpicker/review/chat/ReviewQuestions.class' not in z.namelist(),'REVIEW_LEGACY_BASELINE_REQUIRED')
            with chat.running(r,out,'baseline') as (s,base,token):
                core.save(out/'baseline-counts.json',chat.counters(core.mysql(r,s,live.SQL)))
                sessions=core.api(base,'GET','/api/v1/chat/sessions?limit=20',token=token)['items'];core.require(bool(sessions),'REVIEW_EXISTING_HISTORY_REQUIRED')
                session=sessions[0]['sessionId'];turn=core.api(base,'GET',f'/api/v1/chat/sessions/{session}/messages?limit=20',token=token)['items'][0]['turnId']
                try:core.api(base,'GET',f'/api/v1/chat/sessions/{session}/messages/{turn}/review-questions',token=token)
                except core.GateError as e:core.require(str(e)=='API_HTTP_404','REVIEW_BASELINE_WRONG_FAILURE')
                else:raise core.GateError('REVIEW_BASELINE_ALREADY_HAS_ENDPOINT')
                source=source_range(base,token,s['fragmentId'],args.source_start_ms,args.source_end_ms)
                receipt.update(startMs=source['startMs'],endMs=source['endMs'],video=s['fragmentId'])
                core.save(out/'source-private.json',source);print('REVIEW_BASELINE_OK endpoint=HTTP404 cloudCalls=0',flush=True)
        if core.load(r)['jarSha256']!=args.expected_sha:live.repin(r,jar,core.load(r)['jarSha256'],args.expected_sha)
        with chat.running(r,out,args.phase.lower(),paid=args.phase=='CREATE') as (s,base,token):
            before=chat.counters(core.mysql(r,s,SQL));core.save(out/('before-'+args.phase+'-counts.json'),before)
            if args.phase=='CREATE':
                baseline=json.loads((out/'baseline-counts.json').read_text())
                for k in baseline:
                    if k!='MIGRATIONS':core.require(baseline[k]==before[k],'REVIEW_UPGRADE_CHANGED_'+k)
                core.require(before['MIGRATIONS']==['59','59'],'REVIEW_V59_REQUIRED')
                core.require(all(before[k]==['0'] for k in COUNTERS),'REVIEW_EMPTY_LEARNING_FIXTURE_REQUIRED')
            elif args.phase=='STUDY':partial(json.loads((out/'after-CREATE-counts.json').read_text()),before)
            elif args.phase=='REPLAY':delta(json.loads((out/'after-STUDY-counts.json').read_text()),before,{})
            else:
                origin=json.loads((out/'before-CREATE-counts.json').read_text());rounds=int(before['USAGE'][0])-int(origin['USAGE'][0])
                core.require(2<=rounds<=4,'REVIEW_NEGATIVE_ORIGINAL_USAGE_INVALID');delta(origin,before,dict(CREATE_DELTA,USAGE=rounds))
            live.install(out,*loop)
            account=json.loads((r/'account-private.json').read_text())
            options={'class':'com.fragpicker.android.ChatReviewDeviceIntegrationTest','realBackend':'true','chatReviewLive':'true',
                'reviewRun':receipt['run'],'reviewPhase':args.phase,'reviewStart':str(receipt['startMs']),'reviewEnd':str(receipt['endMs']),
                'coreApiPort':str(s['httpPort']),'coreFragment':str(s['fragmentId']),'coreUsername':account['username'],
                'corePassword':account['password'],'coreInstance':s['serverInstanceId'],'coreOwnerFloor':str(s['ownerFloor'])}
            if args.phase=='CREATE':receipt['armed']=True;core.save(out/'attempt-private.json',receipt)
            # No host observation timeout kills/restarts an unknown still-running device test.
            with (out/('device-'+args.phase+'-private.log')).open('wb') as log:
                result=subprocess.run(live.instrument_command(options),stdout=log,stderr=subprocess.STDOUT)
            text=(out/('device-'+args.phase+'-private.log')).read_text(encoding='utf8',errors='replace')
            core.require(result.returncode==0 and 'OK (1 test)' in text and 'REAL_CHAT_REVIEW_OK phase='+args.phase in text
                         and not any(x in text for x in ('FAILURES!!!','INSTRUMENTATION_FAILED','INSTRUMENTATION_STATUS_CODE: -3')),'REVIEW_DEVICE_FAILED')
            proof,turn,drafts=pull(out,receipt['run']);validate(proof,turn,drafts,args.phase,s['userId'],s['serverInstanceId'])
            base,token=verify_saved_views(r,s,proof,turn,drafts)
            after=chat.counters(core.mysql(r,s,SQL))
            if args.phase=='CREATE':delta(before,after,dict(CREATE_DELTA,USAGE=turn['modelRounds']))
            elif args.phase=='STUDY':
                delta(json.loads((out/'after-CREATE-counts.json').read_text()),after,STUDY_DELTA)
                replay_writes(r,s,base,token,proof,drafts);delta(after,chat.counters(core.mysql(r,s,SQL)),{})
            else:delta(before,after,{})
            core.save(out/('after-'+args.phase+'-counts.json'),after)
            image='chat-review-live-'+args.phase+'.png';(out/image).write_bytes(live.adb('exec-out','run-as','com.fragpicker.android','cat','files/'+image))
        live.repin(r,old,args.expected_sha,receipt['oldSha'])
        with chat.running(r,out,'rollback-'+args.phase.lower()) as (s,base,token):
            turns=core.api(base,'GET',f'/api/v1/chat/sessions/{proof["sessionId"]}/messages?limit=20',token=token)['items'];found=next(x for x in turns if x['turnId']==proof['turnId'])
            core.require(all(found[k]==turn[k] for k in ('question','answer','state','cards')),'REVIEW_OLD_JAR_HISTORY_CHANGED')
            delta(after,chat.counters(core.mysql(r,s,SQL)),{})
        live.repin(r,jar,receipt['oldSha'],args.expected_sha);passed=True
        core.save(out/('summary-'+args.phase+'.json'),{'passed':True,'phase':args.phase,'turnId':proof['turnId'],'cardId':proof.get('cardId'),
            'modelRounds':turn['modelRounds'] if args.phase=='CREATE' else 0,'tools':turn['toolCalls'] if args.phase=='CREATE' else 0,'oldChatHistoryCompatible':True,
            'semanticSupport':'NOT_ASSESSED','cloudQualityScope':'one_unsuitable_audio_range_empty_result' if args.phase=='NEGATIVE' else 'one_QA_on_one_existing_teaching_range'})
        print('REAL_CHAT_REVIEW_CHAIN_OK phase='+args.phase+' model='+('LIVE' if args.phase=='CREATE' else 'DISABLED')+' android=REAL mysql=REAL rollback=VERIFIED',flush=True)
    finally:
        try:
            runtime.stopped(r,core.load(r),core)
            if not passed and core.load(r)['jarSha256']!=receipt['oldSha']:live.repin(r,old,core.load(r)['jarSha256'],receipt['oldSha'])
        finally:
            restore_normal(out,normal);runtime.stopped(r,core.load(r),core)
            core.save(out/('final-'+args.phase+'.json'),{'passed':passed,'stopped':True,'normalApksRestored':True,'pin':core.load(r)['jarSha256']})


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--phase',required=True,choices=['CREATE','STUDY','REPLAY','NEGATIVE']);p.add_argument('--confirm-billable',action='store_true')
    p.add_argument('--source-start-ms',type=int);p.add_argument('--source-end-ms',type=int)
    for field in ['run-dir','output-dir','jar','expected-current-sha','expected-sha','loopback-app','loopback-tests','loopback-app-sha','loopback-tests-sha','normal-app','normal-tests','normal-app-sha','normal-tests-sha']:p.add_argument('--'+field,required=True)
    try:run(p.parse_args())
    except Exception as e:
        print('CHAT_REVIEW_LIVE_FAILED='+(str(e) if isinstance(e,core.GateError) else type(e).__name__),flush=True);raise SystemExit(1)
