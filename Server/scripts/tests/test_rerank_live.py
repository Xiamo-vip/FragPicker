"""Pure orchestration contract tests; not a real corpus/device/model acceptance."""
import hashlib
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch, Mock
from contextlib import nullcontext, contextmanager
import subprocess

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import RerankLive as live


class RerankLiveTest(unittest.TestCase):
    def result(self):
        return {'items': [{'fragmentId': 1, 'match': {'startMs': 6000}}]}

    def test_search_uses_separate_exact_routes_without_model_user_ids(self):
        with patch.object(live.core, 'api', return_value={}) as api:
            live.search('http://127.0.0.1:12345', 'private', 'LOCAL_RERANK', 'query', True)
            api.assert_called_once_with('http://127.0.0.1:12345', 'POST',
                '/api/v1/search/unified?mode=LOCAL_RERANK&perVideo=3', {'query': 'query', 'limit': 20}, 'private')
        with patch.object(live.core, 'api', return_value={}) as api:
            live.search('http://127.0.0.1:12345', 'private', 'HYBRID', 'query')
            self.assertEqual('/api/v1/search/segments?mode=HYBRID&perVideo=3', api.call_args.args[2])

    def test_legacy_old_mode_must_reject_rerank_and_records_http400(self):
        before=self.result(); evidence={}
        with patch.object(live, 'search', side_effect=[before, live.core.GateError('API_HTTP_400')]):
            self.assertEqual(before, live.old_api('base', 'token', 'query', evidence=evidence))
        self.assertEqual({'mode': 'SEGMENTS', 'oldRuntimeBehavior': 'HTTP_400'}, evidence)

    def test_old_unified_controller_may_ignore_mode_without_claiming_applied(self):
        before=self.result(); evidence={}
        with patch.object(live, 'search', side_effect=[before, before]) as search:
            self.assertEqual(before, live.old_api('base', 'token', 'query', True, evidence))
        self.assertEqual('IGNORED_RRF_NO_APPLIED', evidence['oldRuntimeBehavior'])
        self.assertEqual(['RRF', 'LOCAL_RERANK'], [c.args[2] for c in search.call_args_list])

    def test_old_unified_http400_is_also_valid_but_other_errors_are_not(self):
        with patch.object(live, 'search', side_effect=[self.result(), live.core.GateError('API_HTTP_400')]):
            live.old_api('base', 'token', 'query', True)
        for code in ['API_HTTP_401', 'API_HTTP_503', 'TIMEOUT']:
            with self.subTest(code=code), patch.object(live, 'search', side_effect=[self.result(), live.core.GateError(code)]):
                with self.assertRaisesRegex(live.core.GateError, 'UNEXPECTED_OLD_MODE'):
                    live.old_api('base', 'token', 'query', True)

    def test_old_runtime_rejects_applied_policy_or_changed_results(self):
        before=self.result()
        for requested in [dict(before, ranking={'state':'APPLIED'}), dict(before, ranking={'state':'DISABLED'}),
                          dict(before, policy='TEXT_SLOTS_VISUAL_ANCHORED'), dict(before, policy='RRF'), {'items':[]}]:
            with self.subTest(requested=requested), patch.object(live, 'search', side_effect=[before, requested]):
                with self.assertRaisesRegex(live.core.GateError, 'UNEXPECTEDLY_SUPPORTS'):
                    live.old_api('base', 'token', 'query', True)
        with patch.object(live, 'search', side_effect=[before, before]):
            with self.assertRaisesRegex(live.core.GateError, 'UNEXPECTEDLY_SUPPORTS'):
                live.old_api('base', 'token', 'query')

    def test_empty_baseline_does_not_become_a_new_success(self):
        with patch.object(live, 'search', return_value={'items':[]}):
            with self.assertRaisesRegex(live.core.GateError, 'EMPTY'):
                live.old_api('base', 'token', 'query', True)

    def ranked(self):
        return {'ranking': {'state':'APPLIED','model':live.MODEL,'candidates':2}, 'policy':'TEXT_SLOTS_VISUAL_ANCHORED'}

    def test_ranking_requires_real_applied_identity_and_integer_count(self):
        live.validate_ranking(self.ranked(), True)
        for field, value in [('state','FALLBACK'), ('model','other'), ('candidates',True), ('candidates',0), ('candidates',17), ('candidates',1.0)]:
            r=self.ranked();r['ranking'][field]=value
            with self.subTest(field=field,value=value), self.assertRaisesRegex(live.core.GateError, 'NOT_APPLIED'):
                live.validate_ranking(r, True)

    def test_unified_policy_is_mandatory_without_changing_legacy_policy_contract(self):
        r=self.ranked();r.pop('policy');live.validate_ranking(r, False)
        with self.assertRaisesRegex(live.core.GateError, 'POLICY_MISMATCH'):
            live.validate_ranking(r, True)

    def test_playback_hit_requires_owned_late_transcript_and_matching_hybrid_evidence(self):
        def hit(owner, kind='TRANSCRIPT', at=6000, evidence=True):
            match={'startMs':at,'sourceKind':kind,'text':'real source'}
            return {'fragmentId':owner,'match':match,'evidence':[{'channel':'HYBRID','match':dict(match)}] if evidence else []}
        valid=hit(1)
        rows=[hit(2), hit(1,'IMAGE_SIMILARITY'), hit(1,at=1000), hit(1,evidence=False), valid]
        self.assertIs(valid, live.playback_hit({'items':rows},1,True))
        with self.assertRaisesRegex(live.core.GateError, 'TRANSCRIPT_PLAYBACK_HIT_MISSING'):
            live.playback_hit({'items':rows[:-1]},1,True)
        self.assertIs(rows[1],live.playback_hit({'items':rows[1:2]},1,False))

    def normal(self, directory):
        app=directory/'normal.apk'; tests=directory/'tests.apk';app.write_bytes(b'app');tests.write_bytes(b'tests')
        return SimpleNamespace(unified=True,normal_app=str(app),normal_tests=str(tests),
            normal_app_sha=hashlib.sha256(b'app').hexdigest(),normal_tests_sha=hashlib.sha256(b'tests').hexdigest())

    def test_explicit_normal_delivery_checks_both_hashes_and_rejects_drift(self):
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            args=self.normal(Path(temp)); self.assertEqual([Path(args.normal_app),Path(args.normal_tests)],live.normal_apks(args))
            Path(args.normal_tests).write_bytes(b'changed')
            with self.assertRaisesRegex(live.core.GateError, 'DELIVERY_CHANGED'):live.normal_apks(args)

    def test_unified_requires_complete_explicit_normal_delivery_instead_of_old_apks(self):
        with self.assertRaisesRegex(live.core.GateError, 'UNIFIED_NORMAL_DELIVERY_REQUIRED'):
            live.normal_apks(SimpleNamespace(unified=True))
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            args=self.normal(Path(temp));args.normal_tests_sha=None
            with self.assertRaisesRegex(live.core.GateError, 'ARGUMENTS_INCOMPLETE'):live.normal_apks(args)

    def test_normal_delivery_cannot_select_outside_workspace_or_unpinned_hash(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(live.core.GateError, 'PATH_REJECTED'):live.normal_apks(self.normal(Path(temp)))
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            args=self.normal(Path(temp));args.normal_app_sha='arbitrary'
            with self.assertRaisesRegex(live.core.GateError, 'HASH_REQUIRED'):live.normal_apks(args)

    def test_normal_delivery_links_are_rejected_before_use(self):
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            args=self.normal(Path(temp))
            with patch.object(Path, 'is_symlink', return_value=True):
                with self.assertRaisesRegex(live.core.GateError,'LINK_REJECTED'):live.normal_apks(args)

    def test_shutdown_observation_timeout_still_cleans_owned_children_and_supervisor(self):
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            root=Path(temp); state={'processes':{'java':{'pid':123}}}
            process=Mock();process.poll.side_effect=[None,None];process.wait.side_effect=[subprocess.TimeoutExpired('owned',120),0]
            def start(*args,**kwargs):
                (root/'phase-services-private.log').write_text('CORE_SERVICES_READY')
                return process
            with patch.object(live.core,'load',return_value=state), patch.object(live.runtime,'stopped') as stopped, \
                 patch.object(live.runtime,'lease',side_effect=lambda _:nullcontext()), patch.object(live.core,'account',return_value=('base','token')), \
                 patch.object(live.core,'alive',return_value=True), patch.object(live.core,'stop_children') as stop, \
                 patch.object(live.subprocess,'Popen',side_effect=start):
                with live.running(root,root,'phase',False):pass
            stop.assert_called_once_with(root,state);process.terminate.assert_called_once()
            self.assertEqual(3,stopped.call_count)
            self.assertEqual([120,30],[c.kwargs['timeout'] for c in process.wait.call_args_list])
            self.assertTrue((root/'stop.request').exists())

    def test_body_failure_does_not_skip_exact_owned_child_cleanup(self):
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            root=Path(temp);state={'processes':{'java':{'pid':123}}};process=Mock();process.poll.return_value=0
            def start(*args,**kwargs):
                (root/'phase-services-private.log').write_text('CORE_SERVICES_READY');return process
            with patch.object(live.core,'load',return_value=state), patch.object(live.runtime,'stopped'), \
                 patch.object(live.runtime,'lease',side_effect=lambda _:nullcontext()), patch.object(live.core,'account',return_value=('base','token')), \
                 patch.object(live.core,'alive',return_value=True), patch.object(live.core,'stop_children') as stop, \
                 patch.object(live.subprocess,'Popen',side_effect=start):
                with self.assertRaisesRegex(RuntimeError,'fixture-failure'):
                    with live.running(root,root,'phase',False):raise RuntimeError('fixture-failure')
            stop.assert_called_once();process.terminate.assert_not_called()

    def device_proof(self):
        return dict(self.ranked(),searchMode='UNIFIED',fragmentId=1,targetMs=6000,firstMs=6000,
            advancedMs=6800,surfacePositionMs=7000,durationMs=12000,surfaceRatio=.6,channels=['HYBRID','IMAGES'])

    def test_device_proof_rejects_stale_segment_mode_or_wrong_policy(self):
        proof=self.device_proof();live.validate_device_proof(proof,1,6000,True)
        for field,value in [('searchMode','SEGMENTS'),('policy','RRF'),('fragmentId',2),('targetMs',6001),('firstMs',True)]:
            with self.subTest(field=field),self.assertRaises(live.core.GateError):
                live.validate_device_proof(dict(proof,**{field:value}),1,6000,True)

    def test_device_proof_requires_actual_advance_decoded_frame_and_known_channels(self):
        proof=self.device_proof()
        for field,value in [('advancedMs',6100),('surfacePositionMs',12000),('durationMs',6500),('surfaceRatio',0),('surfaceRatio',float('nan')),
                            ('surfaceRatio',True),('channels',['IMAGES']),('channels',['HYBRID','HYBRID']),('channels',['HYBRID','UNKNOWN'])]:
            with self.subTest(field=field,value=value),self.assertRaises(live.core.GateError):
                live.validate_device_proof(dict(proof,**{field:value}),1,6000,True)

    def test_failed_runtime_rollback_cas_does_not_skip_exact_normal_apk_restoration(self):
        with tempfile.TemporaryDirectory(dir=live.core.ROOT/'.fragpicker-runtime',prefix='live-unit-') as temp:
            root=Path(temp);output=root/'output';output.mkdir()
            jar=root/'new.jar';jar.write_bytes(b'new')
            canonical=root/'Server/target/fragpicker-server-0.1.0-SNAPSHOT.jar';canonical.parent.mkdir(parents=True);canonical.write_bytes(b'root')
            old=root/'old.jar';old.write_bytes(b'old');app=root/'normal.apk';tests=root/'tests.apk'
            state={'jarSha256':hashlib.sha256(b'old').hexdigest(),'fragmentId':1}
            args=SimpleNamespace(run_dir='fixture',output_dir='output',jar=str(jar),unified=False,
                expected_current_sha=state['jarSha256'],expected_sha=hashlib.sha256(b'new').hexdigest())
            @contextmanager
            def running(*values):
                if values[2]=='baseline':yield state,'base','token'
                else:raise RuntimeError('fixture-upgraded-failure')
            with patch.object(live.core,'ROOT',root), patch.object(live.core,'location',side_effect=[root,output]), \
                 patch.object(live.core,'load',return_value=state), patch.object(live.runtime,'current',return_value=old), \
                 patch.object(live.runtime,'path',return_value=jar),patch.object(live,'normal_apks',return_value=[app,tests]), \
                 patch.object(live,'running',side_effect=running),patch.object(live.core,'mysql',return_value=b'fixture-counts'), \
                 patch.object(live.core,'api',return_value={'items':[{'text':'fixture real text','startMs':6000}]}), \
                 patch.object(live,'old_api',return_value=self.result()), \
                 patch.object(live,'repin',side_effect=[None,live.core.GateError('CAS_FAULT')]), \
                 patch.object(live,'install') as install,patch.object(live.runtime,'lease',side_effect=lambda _:nullcontext()), \
                 patch.object(live.runtime,'stopped'):
                with self.assertRaisesRegex(live.core.GateError,'CAS_FAULT'):live.run(args)
            install.assert_called_once_with(output,app,tests)
            final=__import__('json').loads((output/'final-status.json').read_text())
            self.assertFalse(final['passed']);self.assertTrue(final['normalApkRestored'])


if __name__=='__main__':unittest.main()
