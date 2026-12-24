from pathlib import Path
import json
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import ChatReviewLive as live


class ChatReviewLiveTest(unittest.TestCase):
    def counts(self):
        return {k:['0'] for k in ('CHAT_TURNS','USAGE','REVIEW_DRAFTS',*live.STUDY_DELTA,'NOTES')}

    def test_transcript_request_respects_actual_twenty_item_api_limit(self):
        source={'startMs':5000,'endMs':8000,'text':'教学原文中的有效依据，至少十五个汉字用于边界测试。'}
        with patch.object(live.core,'api',return_value={'items':[source]}) as api:
            self.assertEqual(source,live.source_range('base','token',1,5000,8000))
            self.assertEqual('/api/v1/fragments/1/transcript/window?atMs=5000',api.call_args.args[2])
        with patch.object(live.core,'api',return_value={'items':[]}):
            with self.assertRaisesRegex(live.core.GateError,'SOURCE_RANGE'):live.source_range('base','token',1,5000,8000)

    def test_latest_migration_uses_numeric_version_not_string_max(self):
        self.assertIn('MAX(CAST(version AS UNSIGNED))',live.SQL)
        self.assertNotIn('MAX(version)',live.SQL)

    def test_normal_restore_skips_reinstall_only_after_two_exact_hash_observations(self):
        with tempfile.TemporaryDirectory() as f:
            paths=[Path(f)/'app.apk',Path(f)/'tests.apk']
            for p in paths:p.write_bytes(b'synthetic APK fixture')
            digest=live.hashlib.sha256(paths[0].read_bytes()).hexdigest()
            with patch.object(live.live,'adb',side_effect=lambda *a:b'package:/data/app/fixture/base.apk' if a[1]=='pm' else digest.encode()),patch.object(live.live,'install') as install:
                live.restore_normal(Path(f),paths);install.assert_not_called()

    def test_wrong_installed_hash_requires_install_and_cannot_be_called_restored(self):
        with tempfile.TemporaryDirectory() as f:
            paths=[Path(f)/'app.apk',Path(f)/'tests.apk']
            for p in paths:p.write_bytes(b'synthetic APK fixture')
            with patch.object(live.live,'adb',side_effect=lambda *a:b'package:/data/app/fixture/base.apk' if a[1]=='pm' else b'wrong'),patch.object(live.live,'install') as install:
                with self.assertRaisesRegex(live.core.GateError,'RESTORE_UNVERIFIED'):live.restore_normal(Path(f),paths)
                install.assert_called_once()

    def test_empty_negative_is_not_a_successful_positive_or_a_card(self):
        p,t,d=self.fixture();p['status']='EMPTY_VISIBLE';d['items']=[]
        self.assertIsNone(live.validate(p,t,d,'NEGATIVE',42,'fixture'))
        with self.assertRaises(live.core.GateError):live.validate(p,t,d,'CREATE',42,'fixture')
        p,t,d=self.fixture();p['status']='EMPTY_VISIBLE'
        with self.assertRaises(live.core.GateError):live.validate(p,t,d,'NEGATIVE',42,'fixture')

    def test_create_does_not_auto_select_longest_unreviewed_audio(self):
        with tempfile.TemporaryDirectory() as f,patch.object(live.runtime,'current') as current:
            a=SimpleNamespace(phase='CREATE',confirm_billable=True,expected_sha='new')
            with self.assertRaisesRegex(live.core.GateError,'SOURCE_SELECTION'):live.admission(a,Path(f),{'jarSha256':'old'})
            current.assert_not_called()

    def test_host_reread_renews_identity_after_android_logout_without_weakening_auth(self):
        p,t,d=self.fixture();calls=[]
        def request(base,method,path,**kw):
            calls.append(kw['token']);self.assertEqual('renewed-token',kw['token'])
            return {'items':[t]} if path.endswith('messages?limit=20') else d
        with patch.object(live.core,'account',return_value=('base','renewed-token')) as account,patch.object(live.core,'api',side_effect=request):
            self.assertEqual(('base','renewed-token'),live.verify_saved_views('run',{'userId':42},p,t,d))
            account.assert_called_once();self.assertEqual(['renewed-token','renewed-token'],calls)

    def test_create_only_admits_one_chat_two_rounds_one_draft(self):
        before=self.counts();after={k:list(v) for k,v in before.items()}
        for k,n in live.CREATE_DELTA.items():after[k]=[str(n)]
        live.delta(before,after,live.CREATE_DELTA)
        four=dict(after,USAGE=['4']);live.delta(before,four,dict(live.CREATE_DELTA,USAGE=4))
        with self.assertRaises(live.core.GateError):live.delta(before,dict(four,USAGE=['5']),dict(live.CREATE_DELTA,USAGE=4))
        for key in ('REVIEW_CARDS','REVIEW_EVENTS','NOTES','USAGE'):
            wrong={k:list(v) for k,v in after.items()};wrong[key]=[str(int(wrong[key][0])+1)]
            with self.subTest(key=key),self.assertRaises(live.core.GateError):live.delta(before,wrong,live.CREATE_DELTA)

    def test_study_and_replay_do_not_allow_an_extra_model_call(self):
        before=self.counts();after={k:list(v) for k,v in before.items()}
        for k,n in live.STUDY_DELTA.items():after[k]=[str(n)]
        live.delta(before,after,live.STUDY_DELTA);live.delta(after,after,{})
        with self.assertRaises(live.core.GateError):live.delta(before,dict(after,USAGE=['1']),live.STUDY_DELTA)
        with self.assertRaises(live.core.GateError):live.delta(after,dict(after,REVIEW_EVENTS=['2']),{})

    def test_partial_recovery_permits_only_bounded_existing_approval_effects(self):
        before=self.counts();live.partial(before,dict(before,REVIEW_CARDS=['1'],SEGMENTS=['1']))
        for bad in [dict(before,REVIEW_CARDS=['2']),dict(before,CHAT_TURNS=['1']),dict(before,USAGE=['1']),dict(before,NOTES=['1'])]:
            with self.assertRaises(live.core.GateError):live.partial(before,bad)

    def fixture(self,phase='CREATE'):
        p={'owner':42,'instance':'fixture','video':1,'startMs':0,'endMs':1000,'turnId':9,'sessionId':7,'question':'request','status':'DRAFT_VISIBLE'}
        t={'state':'COMPLETED','modelRounds':2,'toolCalls':1,'cards':[],'reviewQuestionsAvailable':True,'turnId':9,'sessionId':7,'question':'request'}
        d={'version':'CHAT_REVIEW_QUESTIONS_V1','status':'CURRENT','semanticSupport':'NOT_ASSESSED','confirmationRequired':True,'reviewRequired':True,'fragmentId':1,'startMs':0,'endMs':1000,
            'items':[{'index':0,'approvedCardId':None,'draft':{'kind':'QUESTION_ANSWER','question':'q','answer':'a','quote':'evidence','sourceIndex':0,'options':[],'correctIndex':None,'code':None,'source':{'sourceKind':'TRANSCRIPT','text':'evidence text'}}}]}
        if phase!='CREATE':
            p.update(status='REVIEW_SAVED',cardId=8,memory={'reviewCount':1,'interpretation':'MODEL_ESTIMATE_NOT_MASTERY'},event={'cardId':8,'rating':'GOOD'})
            d['items'][0]['approvedCardId']=8
        return p,t,d

    def test_real_proof_requires_exact_owner_chat_range_and_quote(self):
        p,t,d=self.fixture();t.update(modelRounds=4,toolCalls=3);live.validate(p,t,d,'CREATE',42,'fixture')
        for phase in ('CREATE','STUDY','REPLAY'):
            p,t,d=self.fixture(phase);self.assertEqual('q',live.validate(p,t,d,phase,42,'fixture')['question'])
        for target,key,value in [('proof','owner',43),('turn','toolCalls',0),('turn','modelRounds',5),('draft','endMs',1001),('draft','semanticSupport','SUPPORTED')]:
            p,t,d=self.fixture();{'proof':p,'turn':t,'draft':d}[target][key]=value
            with self.subTest(key=key),self.assertRaises(live.core.GateError):live.validate(p,t,d,'CREATE',42,'fixture')

    def test_no_premature_card_or_fabricated_review_count_is_accepted(self):
        p,t,d=self.fixture();d['items'][0]['approvedCardId']=8
        with self.assertRaises(live.core.GateError):live.validate(p,t,d,'CREATE',42,'fixture')
        p,t,d=self.fixture('STUDY');p['memory']['reviewCount']=2
        with self.assertRaises(live.core.GateError):live.validate(p,t,d,'STUDY',42,'fixture')
        p,t,d=self.fixture();d['items'][0]['draft']['quote']='unrelated'
        with self.assertRaises(live.core.GateError):live.validate(p,t,d,'CREATE',42,'fixture')

    def test_create_requires_explicit_admission_and_an_existing_receipt_never_rearms(self):
        with tempfile.TemporaryDirectory() as f,patch.object(live.runtime,'current') as current:
            out=Path(f);a=SimpleNamespace(phase='CREATE',confirm_billable=False,expected_sha='new')
            with self.assertRaisesRegex(live.core.GateError,'EXPLICIT_PAID'):live.admission(a,out,{'jarSha256':'old'})
            a.confirm_billable=True;(out/'attempt-private.json').write_text('{"armed":false}')
            with self.assertRaisesRegex(live.core.GateError,'ALREADY_ARMED'):live.admission(a,out,{'jarSha256':'old'})
            current.assert_not_called()

    def test_study_replay_need_original_verified_counts_not_just_intent(self):
        with tempfile.TemporaryDirectory() as f:
            out=Path(f);a=SimpleNamespace(phase='STUDY',expected_sha='new')
            with self.assertRaises(live.core.GateError):live.admission(a,out,{})
            (out/'attempt-private.json').write_text(json.dumps({'armed':True,'newSha':'new'}))
            with self.assertRaisesRegex(live.core.GateError,'CREATE_MUST_BE_VERIFIED'):live.admission(a,out,{})
            (out/'after-CREATE-counts.json').write_text('{}');self.assertTrue(live.admission(a,out,{})['armed'])
            a.phase='REPLAY'
            with self.assertRaisesRegex(live.core.GateError,'STUDY_MUST_BE_VERIFIED'):live.admission(a,out,{})

    def test_replay_uses_original_approval_uuid_and_review_event(self):
        request='46aacfa5-97ca-4d3c-84c9-60fa6df1da78';p,t,d=self.fixture('STUDY');p.update(editedQuestion='edited',event={'eventId':request,'cardRevision':1,'rating':'GOOD'})
        d['inputFingerprint']='a'*64
        with patch.object(live.core,'mysql',return_value=request.encode()),patch.object(live.core,'api',side_effect=[{'reused':True,'detail':{'card':{'id':8}}},{'reused':True,'current':{'reviewCount':1}}]) as api:
            live.replay_writes(None,{'userId':42},'base','token',p,d)
            approval=api.call_args_list[0].args[3];event=api.call_args_list[1].args[3]
            self.assertEqual(request,approval['requestId']);self.assertNotIn('source',approval['editedDraft']);self.assertEqual('edited',approval['editedDraft']['question'])
            self.assertEqual({'eventId':request,'cardRevision':1,'rating':'GOOD'},event)

    def test_replay_refuses_non_reused_write_receipt(self):
        p,t,d=self.fixture('STUDY');p['editedQuestion']='edited';d['inputFingerprint']='a'*64
        with patch.object(live.core,'mysql',return_value=b'46aacfa5-97ca-4d3c-84c9-60fa6df1da78'),patch.object(live.core,'api',return_value={'reused':False}) as api:
            with self.assertRaises(live.core.GateError):live.replay_writes(None,{'userId':42},'base','token',p,d)
            self.assertEqual(1,api.call_count)


if __name__=='__main__':unittest.main()
