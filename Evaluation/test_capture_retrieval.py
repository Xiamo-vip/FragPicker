"""Local HTTP fixtures only. These tests do not measure provider/search quality."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import tempfile
import threading
import unittest
import capture_retrieval as c
from test_retrieval_eval import dataset, query, SCOPE


class CaptureTest(unittest.TestCase):
    def setUp(self):
        (c.ROOT / '.fragpicker-runtime').mkdir(exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=c.ROOT / '.fragpicker-runtime')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.d = dataset()
        self.paths = []
        self.status = 200
        self.raw = None
        self.wrong_scope = False
        self.changed = False
        self.reads = 0
        self.response = {'items': [{'fragmentId': 2, 'match': {'startMs': 0, 'endMs': 20,
                         'sourceKind': 'OCR'}}, {'fragmentId': 1, 'match': {'startMs': 208280,
                         'endMs': 211000, 'sourceKind': 'TRANSCRIPT'}}], 'unavailable': {}}
        owner = self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass
            def do_POST(self):
                self.do_GET()
            def do_GET(self):
                owner.paths.append((self.command, self.path))
                length = int(self.headers.get('Content-Length', 0))
                if length:
                    body = json.loads(self.rfile.read(length))
                    if '/search/' in self.path:
                        owner.assertEqual({'query': owner.d['queries'][0]['query'], 'limit': 5}, body)
                status = 200
                if self.path.endswith('/login'):
                    value = {'tokenType': 'Bearer', 'accessToken': 'fixture-secret'}
                elif self.path.endswith('/logout'):
                    value = {}
                elif self.path.endswith('/me'):
                    value = {'id': 2 if owner.wrong_scope else 1}
                elif self.path.endswith('/identity'):
                    value = {'version': 'SERVER_IDENTITY_V1', 'instanceId': SCOPE['instanceId']}
                elif self.path.endswith('/content'):
                    owner.reads += 1
                    value = {'id': int(self.path.split('/')[4]),
                             'title': 'changed' if owner.changed and owner.reads > 8 else 'fixture'}
                else:
                    status, value = owner.status, owner.response
                self.send_response(status)
                if status == 302:
                    self.send_header('Location', '/redirect-secret-target')
                self.end_headers()
                self.wfile.write(owner.raw if owner.raw is not None and '/search/' in self.path
                                 else json.dumps(value).encode())
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.base = 'http://127.0.0.1:' + str(self.server.server_port)
        self.dp, self.cp = self.root / 'dataset.json', self.root / 'credentials.json'
        self.cp.write_text(json.dumps({'username': 'fixture', 'password': 'secret'}))

    def capture(self, mode='HYBRID'):
        self.dp.write_text(json.dumps(self.d), encoding='utf-8')
        return c.capture(self.dp, self.cp, self.base, self.root / 'run', mode, 'TEST', True)

    def result(self):
        return json.loads((self.root / 'run/run.json').read_text(encoding='utf-8'))

    def test_real_http_preserves_order_timing_and_no_abstention(self):
        self.assertEqual(0, self.capture())
        row = self.result()['results'][0]
        self.assertEqual(['2', '1'], [h['videoId'] for h in row['items']])
        self.assertGreater(row['latencyMs'], 0)
        self.assertIsNone(row['abstained'])
        self.assertEqual(1, len([p for _, p in self.paths if '/search/' in p]))
        for file in (self.root / 'run').glob('*.json'):
            self.assertNotIn('fixture-secret', file.read_text())
            self.assertNotIn('password', file.read_text())
        self.assertTrue(self.paths[-1][1].endswith('/logout'))

    def test_http_failure_is_counted_and_not_retried(self):
        self.status = 503
        self.assertEqual(2, self.capture())
        self.assertEqual('ERROR', self.result()['results'][0]['status'])
        self.assertEqual(1, len([p for _, p in self.paths if '/search/' in p]))

    def test_redirect_is_never_followed(self):
        self.status = 302
        self.assertEqual(2, self.capture())
        self.assertFalse(any('redirect-secret' in p for _, p in self.paths))

    def test_wrong_scope_prevents_search(self):
        self.wrong_scope = True
        with self.assertRaisesRegex(c.ev.Invalid, 'SCOPE'):
            self.capture()
        self.assertFalse(any('/search/' in p for _, p in self.paths))
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_content_drift_prevents_publication(self):
        self.changed = True
        with self.assertRaisesRegex(c.ev.Invalid, 'CONTENT_CHANGED'):
            self.capture()
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_out_of_corpus_prevents_publication(self):
        self.response['items'][0]['fragmentId'] = 999
        with self.assertRaisesRegex(c.ev.Invalid, 'OUTSIDE'):
            self.capture()
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_duplicate_response_key_is_incomplete(self):
        self.raw = b'{"items":[],"items":[]}'
        with self.assertRaises(c.ev.Invalid):
            self.capture()
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_nonfinite_response_is_incomplete(self):
        self.raw = b'{"items":[],"score":1e999}'
        with self.assertRaises(c.ev.Invalid):
            self.capture()
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_invalid_times_are_not_clamped(self):
        self.response['items'][0]['match']['endMs'] = 300001
        with self.assertRaisesRegex(c.ev.Invalid, 'OUT_OF_BOUNDS'):
            self.capture()

    def test_empty_results_do_not_claim_refusal(self):
        self.response['items'] = []
        self.assertEqual(0, self.capture())
        self.assertIsNone(self.result()['results'][0]['abstained'])

    def test_timeout_is_not_automatically_retried(self):
        from unittest.mock import patch
        client = c.Client(self.base)
        with patch.object(client.opener, 'open', side_effect=TimeoutError) as request:
            with self.assertRaises(c.RequestFailure):
                client.request('GET', '/api/v1/users/me')
            self.assertEqual(1, request.call_count)

    def test_partial_unified_is_error_with_observed_order_retained(self):
        self.response['unavailable'] = {'IMAGE': 'DISABLED'}
        self.assertEqual(2, self.capture('UNIFIED'))
        self.assertEqual([], self.result()['results'][0]['items'])
        ledger = json.loads((self.root / 'run/result-000000.json').read_text())
        self.assertEqual(2, len(ledger['observedItems']))

    def test_existing_run_never_repeats_queries(self):
        self.assertEqual(0, self.capture())
        before = len(self.paths)
        with self.assertRaises(FileExistsError):
            self.capture()
        self.assertEqual(before, len(self.paths))

    def test_auth_loss_leaves_incomplete_ledger(self):
        self.status = 401
        with self.assertRaisesRegex(c.ev.Invalid, 'AUTH_LOST'):
            self.capture()
        self.assertTrue((self.root / 'run/result-000000.json').exists())
        self.assertFalse((self.root / 'run/run.json').exists())

    def test_oversized_query_is_not_truncated(self):
        self.d['queries'][0]['query'] = 'a' * 257
        with self.assertRaisesRegex(c.ev.Invalid, 'QUERY_NOT_SUPPORTED'):
            self.capture()
        self.assertEqual([], self.paths)

    def test_no_unrecognized_filter_silently_dropped(self):
        self.d['queries'][0]['filters'] = {'author': 'fixture'}
        with self.assertRaisesRegex(c.ev.Invalid, 'FILTERS_NOT_SUPPORTED'):
            self.capture()
        self.assertEqual([], self.paths)

    def test_origins_and_routes_are_closed(self):
        for origin in ['http://example.com', 'https://x/a', 'https://u:p@x', 'https://x?q=1']:
            with self.assertRaises(c.ev.Invalid):
                c.origin(origin)
        self.assertEqual('https://example.com', c.origin('https://example.com/'))
        with self.assertRaises(c.ev.Invalid):
            c.Client(self.base).request('POST', '/api/v1/auth/register', {})

    def test_publish_does_not_overwrite(self):
        path = self.root / 'immutable.json'
        c.publish(path, {'a': 1})
        with self.assertRaises(FileExistsError):
            c.publish(path, {'a': 2})
        self.assertEqual({'a': 1}, json.loads(path.read_text()))


if __name__ == '__main__':
    unittest.main()
