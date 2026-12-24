from pathlib import Path
import json
import sys
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import tempfile
from contextlib import contextmanager

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import LearningProgressLive as live


class ProgressLiveTest(unittest.TestCase):
    def value(self):
        return {'collectedVideos':1,'reviewEvents':0,'dueNow':0,'masteryAssessed':False}

    def test_plain_and_fenced_answers_preserve_real_integer_counts(self):
        raw=json.dumps(self.value())
        self.assertEqual(self.value(),live.parse_answer(raw))
        self.assertEqual(self.value(),live.parse_answer('```json\n'+raw+'\n```'))

    def test_count_boolean_float_negative_and_mastery_claim_are_rejected(self):
        for key,value in [('dueNow',True),('dueNow',1.0),('reviewEvents',-1),('masteryAssessed',True),('masteryAssessed','false')]:
            data=self.value();data[key]=value
            with self.subTest(key=key,value=value),self.assertRaises(live.core.GateError):live.parse_answer(json.dumps(data))

    def test_duplicate_extra_missing_and_array_answers_are_rejected(self):
        for raw in ['[]','{}','{"collectedVideos":1,"collectedVideos":1,"reviewEvents":0,"dueNow":0,"masteryAssessed":false}',
                    json.dumps(dict(self.value(),owner=9))]:
            with self.subTest(raw=raw),self.assertRaises(live.core.GateError):live.parse_answer(raw)

    def test_success_requires_one_week_read_and_one_final_fence(self):
        raw='learning_progress_tool_read period=WEEK status=CURRENT\nlearning_progress_tool_finalize status=VERIFIED snapshots=1'
        self.assertEqual({'readCalls':1,'finalChecks':1,'period':'WEEK'},live.validate_trace(raw))
        for text in ['',raw.replace('WEEK','MONTH'),raw+'\n'+raw,raw.split('\n')[0],raw.replace('snapshots=1','snapshots=2')]:
            with self.subTest(text=text),self.assertRaises(live.core.GateError):live.validate_trace(text)

    def test_replay_requires_no_tool_retrieval_or_finalization(self):
        self.assertEqual(0,live.validate_trace('ordinary application log',replay=True)['readCalls'])
        with self.assertRaises(live.core.GateError):live.validate_trace('learning_progress_tool_read period=WEEK status=CURRENT',replay=True)
        with self.assertRaises(live.core.GateError):live.validate_trace('learning_progress_tool_finalize status=VERIFIED snapshots=1',replay=True)

    def fixture(self):
        answer=json.dumps(self.value())
        return ({'status':'VERIFIED_VISIBLE_PROGRESS','expected':self.value(),'answer':answer},
                {'state':'COMPLETED','modelRounds':2,'toolCalls':1,'cards':[],'answer':answer})

    def test_result_matches_expected_facts_and_only_the_saved_answer(self):
        proof,turn=self.fixture();self.assertEqual(self.value(),live.validate_result(proof,turn))
        proof['expected']['collectedVideos']=9
        with self.assertRaises(live.core.GateError):live.validate_result(proof,turn)

    def test_result_rejects_fabricated_cards_failed_state_and_extra_rounds(self):
        for key,value in [('state','FAILED'),('modelRounds',3),('toolCalls',0),('cards',[{'fragmentId':9}])]:
            proof,turn=self.fixture();turn[key]=value
            with self.subTest(key=key),self.assertRaises(live.core.GateError):live.validate_result(proof,turn)

    def test_business_counter_changes_are_not_permitted_paid_work(self):
        before={'CHAT_TURNS':['2'],'USAGE':['5'],'PROGRESS_REVIEW_CARDS':['0']}
        live.chat.validate_delta(before,dict(before,CHAT_TURNS=['3'],USAGE=['7']),1,2)
        with self.assertRaises(live.core.GateError):live.chat.validate_delta(before,dict(before,CHAT_TURNS=['3'],USAGE=['7'],PROGRESS_REVIEW_CARDS=['1']),1,2)

    def test_create_requires_explicit_admission_and_never_rearms_existing_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);args=SimpleNamespace(run_dir='core',output_dir='out',expected_current_sha='a'*64,jar='new',expected_sha='b'*64,
                loopback_app='app',loopback_app_sha='c'*64,loopback_tests='tests',loopback_tests_sha='d'*64,phase='CREATE',confirm_billable=False)
            with patch.object(live.core,'location',return_value=root),patch.object(live.core,'load',return_value={'jarSha256':'a'*64}),\
                 patch.object(live.runtime,'stopped'),patch.object(live.runtime,'existing'),patch.object(live.runtime,'current',return_value=root/'old.jar'),\
                 patch.object(live,'artifact',return_value=root/'new.jar'),patch.object(live.live,'normal_apks',return_value=[]),\
                 patch.object(live.chat,'running') as running,patch.object(live.live,'repin') as repin:
                with self.assertRaisesRegex(live.core.GateError,'EXPLICIT_PAID_ADMISSION'):live.run(args)
                args.confirm_billable=True;(root/'attempt-private.json').write_text('{"armed":true}')
                with self.assertRaisesRegex(live.core.GateError,'ALREADY_ARMED_USE_REPLAY'):live.run(args)
                running.assert_not_called();repin.assert_not_called()

    def test_recovery_rejects_failed_create_before_starting_any_service(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(live.chat,'running') as running:
            root=Path(folder);(root/'device-CREATE-private.log').write_text('FAILURES!!!')
            with self.assertRaisesRegex(live.core.GateError,'REQUIRES_PASSED_CREATE_TEST'):live.recover_armed_create(root,root,{'run':'run'})
            running.assert_not_called()

    def test_recovery_cannot_hide_an_extra_paid_round_or_rewrite_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);(root/'device-CREATE-private.log').write_text('OK (1 test)')
            (root/'before-counts.json').write_text(json.dumps({'CHAT_TURNS':['2'],'USAGE':['5']}))
            (root/'java-stdout-private.log').write_text('learning_progress_tool_read period=WEEK status=CURRENT\nlearning_progress_tool_finalize status=VERIFIED snapshots=1')
            proof,turn=self.fixture();proof.update(owner=42,instance='fixture')
            payload={'progress-chat-result.json':json.dumps(turn).encode(),'progress-chat-run.json':json.dumps(proof).encode(),'progress-chat-CREATE.png':b'fake-image'}
            @contextmanager
            def running(*args,**kwargs):
                self.assertFalse(kwargs.get('paid',False))
                yield {'userId':42,'serverInstanceId':'fixture'},'base','token'
            with patch.object(live.chat,'running',side_effect=running),patch.object(live.live,'adb',side_effect=lambda *a:payload[Path(a[-1]).name]),\
                 patch.object(live.core,'mysql',return_value=b'CHAT_TURNS\t3\nUSAGE\t8\n'),patch.object(live.core,'api') as api:
                with self.assertRaisesRegex(live.core.GateError,'PAID_ROUND_COUNT_MISMATCH'):live.recover_armed_create(root,root,{'run':'run'})
                self.assertFalse((root/'after-counts.json').exists());api.assert_not_called()


if __name__=='__main__':unittest.main()
