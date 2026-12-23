"""Read-only authenticated search capture; exclusive runs, no retries or AI calls."""
from __future__ import annotations
import argparse
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import retrieval_eval as ev

ROOT = Path(__file__).resolve().parents[1]
ROUTES = {
    'BASELINE': '/api/v1/search/segments?mode=BASELINE&perVideo=3',
    'HYBRID': '/api/v1/search/segments?mode=HYBRID&perVideo=3',
    'UNIFIED': '/api/v1/search/unified?perVideo=3',
}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class RequestFailure(Exception):
    def __init__(self, code):
        self.code = code


def origin(value, allow_http=False):
    u = urllib.parse.urlsplit(value)
    ev.need(u.scheme in {'https', 'http'} and u.hostname and not u.username and not u.password
            and u.path in {'', '/'} and not u.query and not u.fragment, 'BAD_API_ORIGIN')
    if u.scheme == 'http':
        try:
            loopback = ipaddress.ip_address(u.hostname).is_loopback
        except ValueError:
            loopback = False
        ev.need(allow_http and loopback, 'HTTPS_REQUIRED')
    ev.need(u.port is None or 1 <= u.port <= 65535, 'BAD_API_PORT')
    return value.rstrip('/')


def publish(path, value):
    payload = (json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + '\n').encode('utf-8')
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
            temporary = Path(f.name)
            f.write(payload)
            f.flush()
            os.fsync(f.fileno())
        os.link(temporary, path)
    finally:
        if temporary is not None:
            temporary.unlink()


class Client:
    def __init__(self, base, timeout=60):
        self.base = base
        self.timeout = timeout
        self.token = None
        # Never send a bearer to a redirect target or a system-configured proxy.
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def request(self, method, route, body=None):
        ev.need(route in set(ROUTES.values()) | {'/api/v1/auth/login', '/api/v1/auth/logout',
                '/api/v1/users/me', '/api/v1/sync/identity'} or
                (route.startswith('/api/v1/fragments/') and route.endswith('/content') and
                 ev.identity(route.split('/')[4])), 'ROUTE_NOT_ALLOWED')
        headers = {'Accept': 'application/json'}
        if self.token:
            headers['Authorization'] = 'Bearer ' + self.token
        raw = None if body is None else json.dumps(body, allow_nan=False).encode('utf-8')
        if raw is not None:
            headers['Content-Type'] = 'application/json'
        try:
            with self.opener.open(urllib.request.Request(self.base + route, data=raw, headers=headers,
                                                       method=method), timeout=self.timeout) as response:
                data = response.read(8 * 1024 * 1024 + 1)
                ev.need(len(data) <= 8 * 1024 * 1024, 'API_RESPONSE_TOO_LARGE')
                if response.status == 204:
                    return None
                def bad(_):
                    raise ev.Invalid('INVALID_API_NUMBER')
                # parse_float also rejects overflow to infinity via round-trip encoding.
                result = json.loads(data.decode('utf-8'), object_pairs_hook=ev.object_pairs,
                                    parse_constant=bad)
                json.dumps(result, allow_nan=False)
                return result
        except urllib.error.HTTPError as e:
            e.close()
            raise RequestFailure('HTTP_' + str(e.code)) from None
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            raise RequestFailure('TRANSPORT_ERROR') from None
        except (UnicodeError, ValueError, RecursionError):
            raise ev.Invalid('INVALID_API_JSON') from None


def scope(client, expected):
    user = client.request('GET', '/api/v1/users/me')
    instance = client.request('GET', '/api/v1/sync/identity')
    ev.need(instance['version'] == 'SERVER_IDENTITY_V1' and
            {'userId': str(user['id']), 'instanceId': instance['instanceId']} == expected,
            'AUTHENTICATED_SCOPE_MISMATCH')


def projection(client, videos):
    # Content projections do not freeze the full transcript, visual or Lucene index.
    values = {}
    for video in sorted(videos):
        data = client.request('GET', '/api/v1/fragments/' + video + '/content')
        ev.need(str(data['id']) == video, 'CONTENT_ID_MISMATCH')
        values[video] = hashlib.sha256(json.dumps(data, sort_keys=True, allow_nan=False,
                                                 ensure_ascii=False).encode('utf-8')).hexdigest()
    return values


def candidates(response):
    ev.need(isinstance(response, dict) and isinstance(response.get('items'), list)
            and len(response['items']) <= 1000, 'BAD_SEARCH_ITEMS')
    hits = []
    for item in response['items']:
        match = item['match']
        video = item['fragmentId']
        ev.need(type(video) is int and ev.identity(str(video)), 'BAD_SEARCH_VIDEO')
        hits.append({'videoId': str(video), 'startMs': match.get('startMs'),
                     'endMs': match.get('endMs'), 'sourceKind': match['sourceKind']})
    return hits


def capture(dataset_path, credentials_path, base, directory, mode, split, allow_http=False):
    dataset, checksum = ev.read_json(dataset_path)
    videos, queries = ev.validate_dataset(dataset)
    selected = [q for q in queries.values() if q['split'] == split]
    ev.need(selected and mode in ROUTES, 'BAD_CAPTURE_SELECTION')
    for q in selected:
        ev.need(not q.get('filters'), 'FILTERS_NOT_SUPPORTED_BY_THIS_SCHEMA')
        text = q['query']
        ev.need(0 < len(text) <= 256 and not any(ord(c) < 32 or 127 <= ord(c) <= 159 for c in text),
                'QUERY_NOT_SUPPORTED_BY_API')
        text.encode('utf-8')
    credentials, _ = ev.read_json(credentials_path)
    ev.need(isinstance(credentials, dict) and set(credentials) == {'username', 'password'} and
            all(isinstance(v, str) and v for v in credentials.values()), 'BAD_CREDENTIAL_FILE')
    client = Client(origin(base, allow_http))
    directory = Path(directory).resolve()
    private = (ROOT / '.fragpicker-runtime').resolve()
    ev.need(directory.is_relative_to(private) and directory != private, 'PRIVATE_OUTPUT_REQUIRED')
    # An existing directory is deliberately never resumed or overwritten. A crash cannot
    # trigger an implicit repeat, and simultaneous collectors cannot share a run directory.
    directory.mkdir(parents=True, exist_ok=False)
    run = {'schema': ev.SCHEMA, 'datasetSha256': checksum, 'scope': dataset['scope'],
           'method': 'API_' + mode, 'split': split, 'context': {'concurrency': 1}, 'results': []}
    publish(directory / 'manifest.json', {'schema': ev.SCHEMA, 'datasetSha256': checksum,
            'scope': dataset['scope'], 'mode': mode, 'split': split,
            'collectorSha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'scorerSha256': hashlib.sha256(Path(ev.__file__).read_bytes()).hexdigest(),
            'originSha256': hashlib.sha256(client.base.encode()).hexdigest(),
            'snapshotKind': 'CONTENT_PROJECTION_ONLY', 'fullIndexSnapshotVerified': False})
    try:
        auth = client.request('POST', '/api/v1/auth/login', credentials)
        ev.need(auth['tokenType'].lower() == 'bearer' and isinstance(auth['accessToken'], str)
                and auth['accessToken'], 'BAD_LOGIN_RESPONSE')
        client.token = auth['accessToken']
        scope(client, dataset['scope'])
        before = projection(client, videos)
        publish(directory / 'content-before.json', before)
        for index, q in enumerate(selected):
            body = {'query': q['query'], 'limit': 5}
            publish(directory / ('request-%06d.json' % index), {'queryId': q['id'],
                    'requestSha256': hashlib.sha256(json.dumps(body, sort_keys=True).encode()).hexdigest(),
                    'status': 'IN_FLIGHT'})
            start = time.perf_counter_ns()
            row = {'queryId': q['id'], 'status': 'OK', 'latencyMs': None,
                   'abstained': None, 'items': []}
            diagnostic = 'OK'
            observed = []
            try:
                response = client.request('POST', ROUTES[mode], body)
                observed = candidates(response)
                if mode == 'UNIFIED':
                    ev.need(isinstance(response.get('unavailable'), dict), 'BAD_UNIFIED_STATUS')
                    if response['unavailable']:
                        diagnostic = 'CHANNEL_UNAVAILABLE'
                        row['status'] = 'ERROR'
                row['items'] = observed if row['status'] == 'OK' else []
            except RequestFailure as e:
                diagnostic, row['status'] = e.code, 'ERROR'
            finally:
                row['latencyMs'] = (time.perf_counter_ns() - start) / 1_000_000
            # Validate observed degraded hits too; never silently discard corpus drift.
            for check in [observed, row['items']]:
                sample = dict(run, results=[dict(row, status='OK', items=check)])
                ev.validate_run(sample, checksum, videos, {q['id']: q})
            publish(directory / ('result-%06d.json' % index), {'row': row,
                    'diagnostic': diagnostic, 'observedItems': observed})
            run['results'].append(row)
            ev.need(diagnostic not in {'HTTP_401', 'HTTP_403'}, 'AUTH_LOST_CAPTURE_INCOMPLETE')
        scope(client, dataset['scope'])
        after = projection(client, videos)
        publish(directory / 'content-after.json', after)
        ev.need(before == after, 'CONTENT_CHANGED_CAPTURE_INCOMPLETE')
        ev.evaluate(dataset, run, checksum)
        publish(directory / 'run.json', run)
        return 2 if any(r['status'] == 'ERROR' for r in run['results']) else 0
    finally:
        if client.token:
            try:
                client.request('POST', '/api/v1/auth/logout')
                publish(directory / 'logout.json', {'status': 'OK'})
            except (RequestFailure, ev.Invalid, ValueError, OSError):
                publish(directory / 'logout.json', {'status': 'UNCONFIRMED'})
            client.token = None


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ['dataset', 'credentials', 'base-url', 'output-dir']:
        parser.add_argument('--' + name, required=True)
    parser.add_argument('--mode', choices=sorted(ROUTES), required=True)
    parser.add_argument('--split', choices=sorted(ev.SPLITS), required=True)
    parser.add_argument('--allow-loopback-http', action='store_true')
    a = parser.parse_args(argv)
    try:
        result = capture(a.dataset, a.credentials, a.base_url, a.output_dir, a.mode, a.split,
                         a.allow_loopback_http)
        print('CAPTURE_COMPLETE exit=' + str(result))
        return result
    except (ev.Invalid, RequestFailure, KeyError, TypeError, ValueError, OSError, RecursionError):
        print('CAPTURE_INCOMPLETE; inspect private ledger; no automatic retry; exit=1')
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
