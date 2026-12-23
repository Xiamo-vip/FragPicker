import copy
from datetime import datetime, timezone
import importlib.util
import json
from pathlib import Path
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import unittest
from unittest.mock import patch
import uuid

spec=importlib.util.spec_from_file_location('core_chain',Path(__file__).resolve().parents[1]/'CoreChain.py')
c=importlib.util.module_from_spec(spec);spec.loader.exec_module(c)


class CoreChainTest(unittest.TestCase):
    def setUp(self):
        (c.ROOT/'.fragpicker-runtime').mkdir(exist_ok=True)
        self.temp=tempfile.TemporaryDirectory(prefix='core-unit-',dir=c.ROOT/'.fragpicker-runtime')
        self.r=Path(self.temp.name)
        self.s={'version':c.VERSION,'runId':str(uuid.uuid4()),'mysqlPort':32101,'httpPort':32102,'mediaPort':32103,
                'ownerFloor':1800000000000000,'username':'core_0123456789ab','sourceUrl':'https://v.douyin.com/unit/',
                'createdAt':datetime.now(timezone.utc).isoformat(),'processes':{},'phase':'CREATED'}
        c.save(self.r/'state-private.json',self.s)

    def tearDown(self):
        self.assertEqual((c.ROOT/'.fragpicker-runtime').resolve(),self.r.resolve().parent)
        self.temp.cleanup()

    def test_private_root_required(self):
        with self.assertRaises(c.GateError):c.location(c.ROOT/'Server')
        with self.assertRaises(c.GateError):c.location(c.ROOT/'.fragpicker-runtime')
        self.assertEqual(self.r.resolve(),c.location(self.r))

    def test_atomic_state_roundtrip_preserves_large_ids(self):
        self.assertEqual(self.s,c.load(self.r));self.assertFalse((self.r/'state-private.json.tmp').exists())

    def test_state_rejects_duplicate_ports_bool_ports_and_low_owner(self):
        for update in [{'mysqlPort':True},{'mediaPort':32101},{'ownerFloor':1},{'username':'../bad'},{'runId':'invalid'},{'version':'unknown'}]:
            s=dict(self.s,**update);c.save(self.r/'state-private.json',s)
            with self.subTest(update=update), self.assertRaises((c.GateError,ValueError)):c.load(self.r)

    def test_process_match_requires_identity_and_exact_birth(self):
        meta={'pid':123,'born':'2026-12-23T14:12:50.198615Z','marker':'-Dfragpicker.core.run=unit'}
        with patch.object(c,'process',return_value={'pid':123,'born':'2026-12-23T14:12:50.198615Z','cmd':'java -Dfragpicker.core.run=unit'}):self.assertTrue(c.alive(meta))
        with patch.object(c,'process',return_value={'pid':123,'born':'2026-12-23T14:12:51.198615Z','cmd':'java -Dfragpicker.core.run=unit'}):self.assertFalse(c.alive(meta))
        with patch.object(c,'process',return_value={'pid':123,'born':'2026-12-23T14:12:50.198615Z','cmd':'other java'}):self.assertFalse(c.alive(meta))
        with patch.object(c,'process',return_value=None):self.assertFalse(c.alive(meta))
        with patch.object(c,'process',return_value={'pid':123,'born':'2026-12-23T14:12:50.1986150Z','cmd':'java -Dfragpicker.core.run=unit'}):self.assertTrue(c.alive(meta))
        with patch.object(c,'process',return_value={'pid':123,'born':'2026-12-23T14:12:50.1986151Z','cmd':'java -Dfragpicker.core.run=unit'}):self.assertFalse(c.alive(meta))

    def test_remote_api_origin_rejected_before_io(self):
        for url in ['https://api.example.com','http://169.254.169.254:1234','http://localhost:1234','http://u:p@127.0.0.1:1234']:
            with self.subTest(url=url), self.assertRaises(c.GateError):c.api(url,'GET','/x')

    def server(self,status=200,body=b'{"ok":true}',location=None):
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(status)
                if location:self.send_header('Location',location)
                self.end_headers()
                try:self.wfile.write(body)
                except (BrokenPipeError,ConnectionResetError):pass
            def log_message(self,*args):pass
        server=ThreadingHTTPServer(('127.0.0.1',0),Handler);thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        self.addCleanup(server.server_close);self.addCleanup(thread.join,3);self.addCleanup(server.shutdown)
        return 'http://127.0.0.1:'+str(server.server_port)

    def test_actual_local_json_transport(self):self.assertEqual({'ok':True},c.api(self.server(),'GET','/health',token='unit-not-a-real-token'))

    def test_http_error_hides_body_and_credentials(self):
        with self.assertRaisesRegex(c.GateError,'^API_HTTP_403$'):c.api(self.server(403,b'private-secret-must-not-echo'),'GET','/x',token='unit-token')

    def test_redirect_cannot_forward_bearer(self):
        with self.assertRaises(ValueError):c.api(self.server(302,b'',location='http://127.0.0.1:1/should-not-contact'),'GET','/x',token='unit-token')

    def test_response_size_is_bounded(self):
        with self.assertRaisesRegex(c.GateError,'API_RESPONSE_TOO_LARGE'):c.api(self.server(body=b'x'*(8*1024*1024+2)),'GET','/x')

    def test_capture_never_submits_a_missing_video(self):
        with patch.object(c,'account',return_value=('http://127.0.0.1:32102','unit')),patch.object(c,'api',return_value={'items':[]}) as requests:
            with self.assertRaisesRegex(c.GateError,'EXPECTED_ONE_SUBMITTED_VIDEO'):c.capture(self.r,1)
            self.assertTrue(all(call.args[1]=='GET' for call in requests.call_args_list))
        self.assertNotIn('fragmentId',c.load(self.r))

    def test_failed_pipeline_retains_original_id_and_never_requeues(self):
        self.s['fragmentId']=99;c.save(self.r/'state-private.json',self.s)
        def response(base,method,path,**kwargs):
            self.assertEqual('GET',method)
            return {'status':'READY','frames':[]} if path.startswith('/api/v1/visual/') else {'status':'FAILED','errorCode':'TINGWU_SUBMISSION_UNCERTAIN','sourceUrl':self.s['sourceUrl']}
        with patch.object(c,'account',return_value=('http://127.0.0.1:32102','unit')),patch.object(c,'api',side_effect=response):
            with self.assertRaisesRegex(c.GateError,'CORE_PIPELINE_FAILED_TINGWU_SUBMISSION_UNCERTAIN'):c.capture(self.r,1)
        self.assertEqual(99,c.load(self.r)['fragmentId'])

    def test_ready_capture_uses_supported_pagination_and_same_owned_hit(self):
        self.s['fragmentId']=99;c.save(self.r/'state-private.json',self.s)
        def response(base,method,path,body=None,token=None):
            if path.endswith('/content'):return {'sentenceCount':1}
            if '/transcript?' in path:
                self.assertTrue(path.endswith('limit=20'))
                return {'items':[{'text':'a sufficiently long real sentence','startMs':13000,'endMs':16000}]}
            if path.startswith('/api/v1/search/segments'):
                self.assertEqual('POST',method)
                return {'items':[{'fragmentId':99,'match':{'startMs':13000,'endMs':16000}}]}
            if path.startswith('/api/v1/visual/'):return {'status':'READY','frames':[{}]}
            return {'status':'READY','errorCode':None,'sourceUrl':self.s['sourceUrl']}
        with patch.object(c,'account',return_value=('http://127.0.0.1:32102','unit')),patch.object(c,'api',side_effect=response):c.capture(self.r,1)
        self.assertEqual('API_VERIFIED',c.load(self.r)['phase'])
        self.assertEqual(99,json.loads((self.r/'api-evidence-private.json').read_text())['hit']['fragmentId'])

    def test_stop_targets_only_verified_owned_process_trees(self):
        s=dict(self.s,processes={'java':{'pid':123},'media':{'pid':124},'mysql':None})
        with patch.object(c,'alive',side_effect=lambda meta:bool(meta)),patch.object(c,'checked') as commands:c.stop_children(self.r,s)
        self.assertEqual([['taskkill','/PID','123','/T','/F'],['taskkill','/PID','124','/T','/F']],[v.args[0] for v in commands.call_args_list])
        with patch.object(c,'alive',return_value=False),patch.object(c,'checked') as commands:c.stop_children(self.r,s);commands.assert_not_called()

    def test_account_binding_rejects_new_database_identity(self):
        self.s.update(serverInstanceId='10000000-0000-4000-8000-000000000001',userId=self.s['ownerFloor']);c.save(self.r/'state-private.json',self.s)
        (self.r/'account-private.json').write_text(json.dumps({'username':self.s['username'],'password':'unit-only'}))
        replies=[{'accessToken':'unit','user':{'id':self.s['ownerFloor'],'businessZone':'Asia/Shanghai'}},{'instanceId':'20000000-0000-4000-8000-000000000002'}]
        with patch.object(c,'api',side_effect=replies):
            with self.assertRaisesRegex(c.GateError,'SERVER_INSTANCE_CHANGED'):c.account(self.r,self.s)
        self.assertEqual('10000000-0000-4000-8000-000000000001',c.load(self.r)['serverInstanceId'])

    def test_initialization_requires_admission_before_configuration_access(self):
        class Args:confirm_billable=False;video_url='https://v.douyin.com/unit/'
        with self.assertRaisesRegex(c.GateError,'EXPLICIT_CLOUD_ADMISSION'):c.initialize(self.r,Args())
        self.assertFalse((self.r/'run.env').exists())

    def test_clip_remains_opt_in_and_never_probes_by_default(self):
        from types import SimpleNamespace
        with patch.object(c,'probe_local_clip') as probe:
            self.assertIsNone(c.configure_local_clip(self.r,self.s,SimpleNamespace(clip_dir=None)))
            probe.assert_not_called()
        self.assertNotIn('localClip',c.load(self.r))

    def clip(self):
        return {'directory':str((self.r/'clip').resolve()),'model':'unit-model',
                'weightsSha256':'a'*64,'tokenizerSha256':'b'*64}

    def test_clip_enable_pins_configuration_only_after_success(self):
        from types import SimpleNamespace
        config=self.clip();args=SimpleNamespace(clip_dir=config['directory'])
        with patch.object(c,'probe_local_clip',return_value=config):
            self.assertEqual(config,c.configure_local_clip(self.r,self.s,args))
        self.assertEqual(config,c.load(self.r)['localClip'])
        with patch.object(c,'probe_local_clip') as probe:
            with self.assertRaisesRegex(c.GateError,'EXPLICIT_DIRECTORY'):
                c.configure_local_clip(self.r,self.s,SimpleNamespace(clip_dir=None))
            probe.assert_not_called()

    def test_clip_cannot_enable_while_any_owned_service_is_live(self):
        from types import SimpleNamespace
        self.s['processes']={'media':{'pid':123}}
        with patch.object(c,'alive',return_value=True),patch.object(c,'probe_local_clip') as probe:
            with self.assertRaisesRegex(c.GateError,'STOPPED_SERVICES'):
                c.configure_local_clip(self.r,self.s,SimpleNamespace(clip_dir=self.clip()['directory']))
            probe.assert_not_called()
        self.assertNotIn('localClip',c.load(self.r))

    def test_clip_failure_or_changed_model_never_commits(self):
        from types import SimpleNamespace
        config=self.clip();args=SimpleNamespace(clip_dir=config['directory'])
        with patch.object(c,'probe_local_clip',side_effect=c.GateError('CLIP_CPU_PREFLIGHT_FAILED')):
            with self.assertRaises(c.GateError):c.configure_local_clip(self.r,self.s,args)
        self.assertNotIn('localClip',c.load(self.r))
        self.s['localClip']=config;c.save(self.r/'state-private.json',self.s)
        with patch.object(c,'probe_local_clip',return_value=dict(config,model='different')):
            with self.assertRaisesRegex(c.GateError,'MODEL_CHANGED'):c.configure_local_clip(self.r,self.s,args)
        self.assertEqual(config,c.load(self.r)['localClip'])

    def test_clip_resume_checks_path_before_inference(self):
        from types import SimpleNamespace
        self.s['localClip']=self.clip()
        with patch.object(c,'probe_local_clip') as probe:
            with self.assertRaisesRegex(c.GateError,'DIRECTORY_CHANGED'):
                c.configure_local_clip(self.r,self.s,SimpleNamespace(clip_dir=str(self.r/'other')))
            probe.assert_not_called()

    def test_clip_pinned_weights_checked_before_subprocess(self):
        folder=self.r/'bad-clip';folder.mkdir();(folder/'model_quantized.onnx').write_bytes(b'wrong-model')
        with patch.object(c.subprocess,'run') as execute:
            with self.assertRaises(ValueError):c.probe_local_clip(folder)
            execute.assert_not_called()


if __name__=='__main__':unittest.main()
