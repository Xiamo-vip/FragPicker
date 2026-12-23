import copy
from datetime import datetime, timezone
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

path = Path(__file__).resolve().parents[1] / 'New-CloudTestHosts.py'
spec = importlib.util.spec_from_file_location('cloud_hosts', path)
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)


class CloudHostsTest(unittest.TestCase):
    def answer(self, name='cdn.example.com', ip='8.8.8.8'):
        return {'Status': 0, 'TC': False, 'Question': [{'name': name + '.', 'type': 1}],
                'Answer': [{'name': name + '.', 'type': 1, 'TTL': 60, 'data': ip}]}

    def test_snapshot_has_bounded_ttl_and_no_credentials(self):
        now = datetime(2026, 12, 24, tzinfo=timezone.utc)
        hosts, proof = m.snapshot(['cdn.example.com'], self.answer, now)
        self.assertEqual('127.0.0.1 localhost\n8.8.8.8 cdn.example.com\n', hosts)
        self.assertEqual('2026-12-24T00:01:00+00:00', proof['expiresAt'])
        self.assertNotIn('SECRET', json.dumps(proof))

    def test_alidns_object_question_uses_same_exact_validation(self):
        value = self.answer()
        value['Question'] = value['Question'][0]
        self.assertIn('8.8.8.8', m.snapshot(['cdn.example.com'], lambda name: value)[0])
        value['Question']['name'] = 'other.example.com.'
        with self.assertRaises(ValueError):
            m.snapshot(['cdn.example.com'], lambda name: value)

    def test_private_fake_documentation_and_multicast_answers_rejected(self):
        for ip in ['127.0.0.1', '10.0.0.1', '169.254.169.254', '198.18.1.235', '192.0.0.9', '224.0.0.1', '192.0.2.1', '240.0.0.1', '::1', 'not-ip']:
            with self.subTest(ip=ip), self.assertRaises(ValueError):
                m.snapshot(['cdn.example.com'], lambda name: self.answer(name, ip))

    def test_mixed_public_and_private_answers_fail_closed(self):
        answer = self.answer()
        answer['Answer'].append({'name': 'cdn.example.com.', 'type': 1, 'TTL': 60, 'data': '10.0.0.1'})
        with self.assertRaises(ValueError):
            m.snapshot(['cdn.example.com'], lambda name: answer)

    def test_response_question_must_match_request(self):
        with self.assertRaises(ValueError):
            m.snapshot(['cdn.example.com'], lambda name: self.answer('other.example.com'))

    def test_dns_error_truncation_and_empty_answer_rejected(self):
        for change in [{'Status': 3}, {'Status': True}, {'TC': True}, {'Answer': []}, {'Question': []}]:
            value = self.answer()
            value.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                m.snapshot(['cdn.example.com'], lambda name: value)

    def test_invalid_ttl_is_not_accepted(self):
        for ttl in [0, -1, True, 0.5, 86401, None]:
            value = self.answer()
            value['Answer'][0]['TTL'] = ttl
            with self.subTest(ttl=ttl), self.assertRaises(ValueError):
                m.snapshot(['cdn.example.com'], lambda name: value)

    def test_all_addresses_are_retained_without_duplicate_mapping(self):
        value = self.answer()
        value['Answer'] += [copy.deepcopy(value['Answer'][0]), {'name': 'cdn.example.com.', 'type': 1, 'TTL': 30, 'data': '1.1.1.1'}]
        text, proof = m.snapshot(['cdn.example.com'], lambda name: value)
        self.assertEqual(1, text.count('8.8.8.8'))
        self.assertEqual(['8.8.8.8', '1.1.1.1'], proof['records'][0]['addresses'])

    def test_valid_alias_chain_and_unrelated_answer(self):
        value = self.answer()
        value['Answer'][0]['name'] = 'edge.example.com.'
        with self.assertRaises(ValueError):
            m.snapshot(['cdn.example.com'], lambda name: value)
        value['Answer'].insert(0, {'name': 'cdn.example.com.', 'type': 5, 'TTL': 60, 'data': 'edge.example.com.'})
        self.assertIn('8.8.8.8', m.snapshot(['cdn.example.com'], lambda name: value)[0])

    def test_alias_ttl_also_bounds_snapshot_lifetime(self):
        value = self.answer()
        value['Answer'][0]['name'] = 'edge.example.com.'
        value['Answer'].insert(0, {'name': 'cdn.example.com.', 'type': 5, 'TTL': 10, 'data': 'edge.example.com.'})
        now = datetime(2026, 12, 24, tzinfo=timezone.utc)
        self.assertEqual('2026-12-24T00:00:10+00:00', m.snapshot(['cdn.example.com'], lambda name: value, now)[1]['expiresAt'])

    def test_invalid_hostnames_and_duplicates(self):
        for hosts in [[], ['a..com'], ['a.example.com'] * 2, ['http://a.example.com'], ['a.example.com.']]:
            with self.subTest(hosts=hosts), self.assertRaises(ValueError):
                m.snapshot(hosts, self.answer)

    def test_only_public_cloud_endpoints_are_included(self):
        config = {'OSS_BUCKET': 'fixture-bucket', 'OSS_ENDPOINT': 'oss-cn-shenzhen.aliyuncs.com'}
        hosts = m.cloud_hosts(config)
        self.assertEqual(4, len(hosts))
        self.assertTrue(all(host.endswith('.aliyuncs.com') for host in hosts))
        self.assertIn('api.deepseek.com', m.cloud_hosts(config, True))
        for endpoint in ['oss-cn-shenzhen-internal.aliyuncs.com', '127.0.0.1', 'https://u:p@oss-cn-shenzhen.aliyuncs.com', 'oss-cn-shenzhen.aliyuncs.com/path']:
            with self.subTest(endpoint=endpoint), self.assertRaises(ValueError):
                m.cloud_hosts(dict(config, OSS_ENDPOINT=endpoint))

    def test_chat_origin_cannot_contain_credentials_or_private_host_syntax(self):
        config = {'OSS_BUCKET': 'fixture-bucket', 'OSS_ENDPOINT': 'oss-cn-shenzhen.aliyuncs.com'}
        for url in ['http://api.example.com', 'https://u:p@api.example.com', 'https://api.example.com?token=x', 'https://localhost', 'https://a..com', 'https://api.local', 'https://api.example.com:8443']:
            with self.subTest(url=url), self.assertRaises(ValueError):
                m.cloud_hosts(dict(config, AI_CHAT_BASE_URL=url), True)

    def test_env_reader_does_not_execute_assignments(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / 'config.env'
            p.write_text('OSS_BUCKET="fixture-bucket"\nDB_PASSWORD=$(do-not-execute)\n', encoding='utf-8')
            self.assertEqual('$(do-not-execute)', m.configuration(p)['DB_PASSWORD'])
            p.write_text('OSS_BUCKET=x\nOSS_BUCKET=y\n', encoding='utf-8')
            with self.assertRaises(ValueError):
                m.configuration(p)

    def test_duplicate_json_field_rejected(self):
        with self.assertRaises(ValueError):
            json.loads('{"Status":0,"Status":3}', object_pairs_hook=m.unique_object)

    def test_redirect_never_followed(self):
        with self.assertRaises(ValueError):
            m.NoRedirect().redirect_request(None, None, 302, '', {}, 'http://127.0.0.1/')


if __name__ == '__main__':
    unittest.main()
