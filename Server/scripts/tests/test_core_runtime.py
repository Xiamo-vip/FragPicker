import importlib.util
import hashlib
import json
from pathlib import Path
import socket
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import uuid
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import CoreChain as c
import CoreRuntime as rt


class CoreRuntimeTest(unittest.TestCase):
    def test_existing_chat_requires_all_explicit_admission_flags(self):
        for readonly,billable,rerank in [(False,True,'model'),(True,False,'model'),(True,True,None)]:
            with self.assertRaisesRegex(c.GateError,'EXISTING_CHAT_REQUIRES'):
                c.existing_chat_admission(SimpleNamespace(allow_existing_chat=True,read_only=readonly,confirm_billable=billable,rerank_dir=rerank))
        self.assertTrue(c.existing_chat_admission(SimpleNamespace(allow_existing_chat=True,read_only=True,confirm_billable=True,rerank_dir='model')))
        self.assertFalse(c.existing_chat_admission(SimpleNamespace()))
    def test_unified_chat_trace_requires_real_applied_policy_not_selected_mode(self):
        import UnifiedChatLive as chat
        valid='knowledge_tool_read mode=UNIFIED_RERANK ranking=APPLIED policy=TEXT_SLOTS_VISUAL_ANCHORED sources=3 partial=false'
        self.assertEqual(3,chat.validate_trace(valid)[0]['sources'])
        for invalid in ['',valid.replace('APPLIED','FALLBACK'),valid.replace('sources=3','sources=0'),valid.replace('VISUAL_ANCHORED','OTHER')]:
            with self.assertRaises(c.GateError):chat.validate_trace(invalid)

    def test_unified_chat_counters_require_exact_paid_rounds_and_unchanged_corpus(self):
        import UnifiedChatLive as chat
        before=chat.counters(b'FRAGMENTS\t1\nCHAT_TURNS\t1\nUSAGE\t3\n')
        after=chat.counters(b'FRAGMENTS\t1\nCHAT_TURNS\t2\nUSAGE\t5\n')
        chat.validate_delta(before,after,1,2);chat.validate_delta(after,after,0,0)
        for bad in [dict(after,FRAGMENTS=['2']),dict(after,USAGE=['6'])]:
            with self.assertRaises(c.GateError):chat.validate_delta(before,bad,1,2)
        with self.assertRaises(c.GateError):chat.counters(b'USAGE\t1\nUSAGE\t2\n')

    def test_unified_chat_playback_requires_timed_real_surface_and_alias_type(self):
        import UnifiedChatLive as chat
        proof={'video':42,'status':'VERIFIED_VISIBLE_FRAME','targetMs':1000,'initialMs':1000,'advancedMs':1800,
               'framePositionMs':1900,'visiblePixelRatio':.5,'sourceKind':'IMAGE_SIMILARITY','citationKey':2000000000}
        chat.validate_playback(proof,42)
        chat.validate_playback(dict(proof,sourceKind='OCR',citationKey=0),42)  # Indexed OCR can be HYBRID/native.
        for bad in [dict(proof,citationKey=1000),dict(proof,framePositionMs=9000),dict(proof,visiblePixelRatio=0),dict(proof,advancedMs=True)]:
            with self.assertRaises(c.GateError):chat.validate_playback(bad,42)
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=c.ROOT / '.fragpicker-runtime', prefix='runtime-unit-')
        self.r = Path(self.temp.name)
        (self.r / 'mysql').mkdir(); (self.r / 'mysql' / 'sentinel').write_bytes(b'original-corpus')
        self.old = self.jar('old.jar', 'old'); self.new = self.jar('new.jar', 'new')
        self.sha = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
        self.s = {'version': c.VERSION, 'runId': str(uuid.uuid4()), 'mysqlPort': 32101, 'httpPort': 32102,
                  'mediaPort': 32103, 'username': 'core_0123456789ab', 'ownerFloor': 1800000000000000,
                  'userId': 1800000000000001, 'fragmentId': 1, 'processes': {}, 'dbInitialized': True,
                  'ownerNamespaceReady': True, 'runtimeJar': str(self.old), 'jarSha256': self.sha(self.old)}
        c.save(self.r / 'state-private.json', self.s)
        self.args = SimpleNamespace(runtime_jar=str(self.new), expected_current_sha=self.sha(self.old), expected_sha=self.sha(self.new))
        self.addCleanup(self.temp.cleanup)

    def jar(self, name, text):
        p = self.r / name
        with zipfile.ZipFile(p, 'w') as z:
            z.writestr('META-INF/MANIFEST.MF', 'Start-Class: com.fragpicker.FragPickerApplication\n')
            z.writestr('test-fixture', text)
        return p

    def repin(self):
        with patch.object(rt, 'closed', return_value=True):
            rt.repin(self.r, self.args, c)

    def test_explicit_transition_preserves_old_bytes_and_journals_new_pin(self):
        before = self.old.read_bytes(); self.repin(); s = c.load(self.r)
        self.assertEqual(self.sha(self.new), s['jarSha256']); self.assertEqual(self.new, rt.current(s, c))
        self.assertEqual(before, self.old.read_bytes())
        self.assertEqual(before, (self.r / 'runtimes' / (self.sha(self.old) + '.jar')).read_bytes())
        record = json.loads((self.r / ('runtime-' + s['runtimeTransition'] + '.json')).read_text())
        self.assertEqual('APPLIED', record['status'])
        saved = json.loads((self.r / ('runtime-' + s['runtimeTransition'] + '-before-private.json')).read_text())
        self.assertEqual(self.s, saved)
        self.assertEqual(b'original-corpus', (self.r / 'mysql' / 'sentinel').read_bytes())

    def test_interrupted_transition_cannot_boot_from_uncommitted_journal(self):
        self.repin(); s = c.load(self.r); p = self.r / ('runtime-' + s['runtimeTransition'] + '.json')
        record = json.loads(p.read_text()); record['status'] = 'PREPARED'; c.save(p, record)
        with self.assertRaisesRegex(c.GateError, 'TRANSITION_INCOMPLETE'): rt.current(s, c, self.r)

    def test_reverse_transition_restores_original_runtime_without_replacing_data(self):
        self.repin(); self.args = SimpleNamespace(runtime_jar=str(self.old), expected_current_sha=self.sha(self.new), expected_sha=self.sha(self.old))
        self.repin(); self.assertEqual(self.old, rt.current(c.load(self.r), c))

    def test_compare_and_swap_rejects_stale_or_missing_hash(self):
        for value in [None, 'a' * 64, True, '../bad']:
            self.args.expected_current_sha = value
            with self.assertRaises(c.GateError): self.repin()
            self.assertEqual(self.s, c.load(self.r))

    def test_candidate_hash_or_manifest_corruption_never_changes_pin(self):
        self.args.expected_sha = 'a' * 64
        with self.assertRaises(c.GateError): self.repin()
        with zipfile.ZipFile(self.new, 'w') as z: z.writestr('META-INF/MANIFEST.MF', 'Start-Class: other.App\n')
        self.args.expected_sha = self.sha(self.new)
        with self.assertRaises(c.GateError): self.repin()
        self.assertEqual(self.s, c.load(self.r))

    def test_current_file_drift_is_not_accepted_as_new_baseline(self):
        self.old.write_bytes(b'changed')
        with self.assertRaisesRegex(c.GateError, 'RESUME_JAR_CHANGED'): self.repin()
        self.assertEqual(self.s, c.load(self.r))

    def test_live_owned_process_or_unconfirmed_port_prevents_transition(self):
        self.s['processes'] = {'java': {'pid': 1}}; c.save(self.r / 'state-private.json', self.s)
        with patch.object(c, 'alive', return_value=True), self.assertRaisesRegex(c.GateError, 'PROCESS_LIVE'): self.repin()
        with patch.object(c, 'alive', return_value=False), patch.object(rt, 'closed', return_value=False):
            with self.assertRaisesRegex(c.GateError, 'PORT_NOT_CONFIRMED'): rt.repin(self.r, self.args, c)

    def test_real_open_socket_is_not_stopped_and_timeouts_do_not_count_as_closed(self):
        with socket.socket() as server:
            server.bind(('127.0.0.1', 0)); server.listen()
            self.assertFalse(rt.closed(server.getsockname()[1]))
        with patch.object(socket, 'create_connection', side_effect=TimeoutError): self.assertFalse(rt.closed(32101))
        with patch.object(socket, 'create_connection', side_effect=ConnectionRefusedError): self.assertTrue(rt.closed(32101))

    def test_lock_excludes_second_transition_and_releases_after_exception(self):
        with self.assertRaisesRegex(ValueError, 'test'):
            with rt.lease(self.r):
                with self.assertRaises(OSError):
                    with rt.lease(self.r): pass
                raise ValueError('test')
        with rt.lease(self.r): pass

    def test_outside_or_linked_candidate_rejected(self):
        for value in ['relative.jar', str(c.ROOT / 'Server/pom.xml')]:
            with self.assertRaises(c.GateError): rt.path(value, c)
        with patch.object(Path, 'is_symlink', return_value=True), self.assertRaises(c.GateError): rt.path(str(self.new), c)

    def test_corrupt_backup_and_insufficient_headroom_fail_closed(self):
        folder = self.r / 'runtimes'; folder.mkdir(); (folder / (self.sha(self.old) + '.jar')).write_bytes(b'corrupt')
        with self.assertRaisesRegex(c.GateError, 'BACKUP_MISMATCH'): self.repin()
        with patch.object(rt.shutil, 'disk_usage', return_value=SimpleNamespace(free=1)):
            with self.assertRaisesRegex(c.GateError, 'HEADROOM'): self.repin()
        self.assertEqual(self.s, c.load(self.r))

    def test_existing_verified_corpus_required(self):
        self.s['fragmentId'] = None; c.save(self.r / 'state-private.json', self.s)
        with self.assertRaisesRegex(c.GateError, 'EXISTING_ACCEPTANCE'): self.repin()

    def test_read_only_never_initializes_a_missing_database(self):
        (self.r / 'mysql' / 'sentinel').unlink(); (self.r / 'mysql').rmdir()
        with self.assertRaisesRegex(c.GateError, 'DATABASE_MISSING'): self.repin()

    def test_remote_instrumentation_quotes_query_and_does_not_split_shell_text(self):
        import RerankLive
        import shlex
        query = "代码 'a b'; $variable | literal"
        command = RerankLive.instrument_command({'query': query, 'class': 'test.Class'})
        self.assertEqual(['am','instrument','-w','-r','-e','query',query,'-e','class','test.Class',
                          'com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner'], shlex.split(command[-1]))

    def test_existing_corpus_mode_disables_all_background_work_before_media_start(self):
        self.s['mysqlBin'] = 'C:/fixture/mysql'; c.save(self.r / 'state-private.json', self.s)
        captured = {}
        def spawn(folder, name, command, env, marker, cwd=None):
            if name == 'media':
                captured.update(env)
                raise RuntimeError('stop-at-media')
            return {'pid': 1}
        args = SimpleNamespace(confirm_billable=True, video_url=None, read_only=True, clip_dir=None, rerank_dir=None)
        with patch.object(rt, 'stopped'), patch.object(c, 'configure_local_clip', return_value=None), \
             patch.object(c.dns, 'configuration', return_value={'DB_PASSWORD':'fixture','MEDIA_WORKER_TOKEN':'fixture'}), \
             patch.object(c, 'alive', return_value=False), patch.object(c, 'spawn', side_effect=spawn), \
             patch.object(c.socket, 'socket') as sock:
            sock.return_value.__enter__.return_value.connect_ex.return_value = 0
            with self.assertRaisesRegex(RuntimeError, 'stop-at-media'): c.serve(self.r, args)
        for key in ['AI_CHAT_ENABLED','PARSEVIDEO_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED',
                    'MEDIA_WORKER_ENABLED','TRANSCRIPTION_WORKER_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED',
                    'KNOWLEDGE_INDEX_ENABLED','MEDIA_CLEANUP_ENABLED','VISUAL_WORKER_ENABLED','VISUAL_INDEX_REFRESH_ENABLED',
                    'VISUAL_EMBEDDING_WORKER_ENABLED','DISCOVERY_WORKER_ENABLED','OFFLINE_WORKER_ENABLED',
                    'EXPORT_WORKER_ENABLED','REPORT_WORKER_ENABLED']:
            self.assertEqual('false', captured[key], key)
        self.assertEqual('true', captured['OSS_ENABLED'])

    def test_explicit_chat_exception_does_not_enable_background_paid_work(self):
        self.s['mysqlBin']='C:/fixture/mysql';c.save(self.r/'state-private.json',self.s)
        model=self.r/'model';model.mkdir();captured={}
        def spawn(folder,name,command,env,marker,cwd=None):
            if name=='media':captured.update(env);raise RuntimeError('stop-at-media')
            return {'pid':1}
        args=SimpleNamespace(confirm_billable=True,video_url=None,read_only=True,allow_existing_chat=True,clip_dir=None,rerank_dir=str(model))
        with patch.object(rt,'stopped'),patch.object(c,'configure_local_clip',return_value=None), \
             patch.object(c.dns,'configuration',return_value={'DB_PASSWORD':'fixture','MEDIA_WORKER_TOKEN':'fixture'}), \
             patch.object(c,'alive',return_value=False),patch.object(c,'spawn',side_effect=spawn), \
             patch.object(c.subprocess,'run',return_value=SimpleNamespace(returncode=0,stdout=b'LOCAL_RERANK_READY')), \
             patch.object(c.socket,'socket') as sock:
            sock.return_value.__enter__.return_value.connect_ex.return_value=0
            with self.assertRaisesRegex(RuntimeError,'stop-at-media'):c.serve(self.r,args)
        self.assertEqual('true',captured['AI_CHAT_ENABLED']);self.assertEqual('1',captured['CHAT_MAX_CONCURRENT'])
        self.assertEqual('1024',captured['AI_CHAT_MAX_OUTPUT_TOKENS']);self.assertEqual('true',captured['SEARCH_RERANK_ENABLED'])
        for key in ['PARSEVIDEO_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED','MEDIA_WORKER_ENABLED',
                    'TRANSCRIPTION_WORKER_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED','KNOWLEDGE_INDEX_ENABLED',
                    'VISUAL_WORKER_ENABLED','REPORT_WORKER_ENABLED','EXPORT_WORKER_ENABLED','OFFLINE_WORKER_ENABLED']:
            self.assertEqual('false',captured[key],key)


if __name__ == '__main__': unittest.main()
