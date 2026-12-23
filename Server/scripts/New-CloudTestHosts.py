"""Make a fresh per-test JVM hosts snapshot; never changes OS DNS or application policy."""
from __future__ import annotations
import argparse
from datetime import datetime, timezone, timedelta
import ipaddress
import json
from pathlib import Path
import re
import ssl
import urllib.parse
import urllib.request

RESOLVER = 'https://dns.alidns.com/resolve'


def configuration(path: Path) -> dict[str, str]:
    values = {}
    for line in path.read_text(encoding='utf-8-sig').splitlines():
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        match = re.fullmatch(r'\s*([A-Z][A-Z0-9_]*)\s*=(.*)', line)
        if not match or match[1] in values:
            raise ValueError('Invalid or duplicate configuration assignment; values not logged')
        value = match[2].strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in '\"\'':
            value = value[1:-1]
        values[match[1]] = value
    return values


def hostname(value: str) -> bool:
    return isinstance(value, str) and len(value) <= 253 and len(value.split('.')) >= 2 and all(re.fullmatch(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?', label) for label in value.split('.')) and bool(re.fullmatch(r'[a-z]{2,}', value.split('.')[-1]))


def cloud_hosts(values: dict[str, str], chat: bool = False) -> list[str]:
    bucket = values.get('OSS_BUCKET', '')
    endpoint = values.get('OSS_ENDPOINT', '').removeprefix('https://')
    if not re.fullmatch(r'[a-z0-9][a-z0-9-]{1,61}[a-z0-9]', bucket):
        raise ValueError('Invalid OSS bucket configuration')
    if not re.fullmatch(r'oss-[a-z0-9-]+\.aliyuncs\.com', endpoint) or '-internal.' in endpoint:
        raise ValueError('Expected public OSS endpoint')
    hosts = [endpoint, bucket + '.' + endpoint, 'tingwu.cn-beijing.aliyuncs.com',
             'prod-tingwu-paas-common-beijing.oss-cn-beijing.aliyuncs.com']
    if chat:
        url = urllib.parse.urlsplit(values.get('AI_CHAT_BASE_URL') or 'https://api.deepseek.com')
        if url.scheme != 'https' or not url.hostname or url.username or url.password or url.query or url.fragment or url.port not in (None, 443):
            raise ValueError('Expected HTTPS chat origin without credentials')
        host = url.hostname
        if not hostname(host) or host.endswith(('.local', '.localhost', '.internal')):
            raise ValueError('Expected public chat hostname')
        hosts.append(host)
    return sorted(set(hosts))


def unique_object(pairs):
    output = {}
    for key, value in pairs:
        if key in output:
            raise ValueError('Duplicate DNS JSON field')
        output[key] = value
    return output


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError('DNS redirect rejected')


def fetch(host: str) -> dict:
    opener = urllib.request.build_opener(NoRedirect(), urllib.request.HTTPSHandler(context=ssl.create_default_context()))
    req = urllib.request.Request(RESOLVER + '?' + urllib.parse.urlencode({'name': host, 'type': 'A'}), headers={'Accept': 'application/dns-json'})
    with opener.open(req, timeout=8) as response:
        raw = response.read(65537)
        if response.status != 200 or len(raw) > 65536:
            raise ValueError('Invalid DNS response size/status')
        return json.loads(raw, object_pairs_hook=unique_object)


def public_ipv4(value: str) -> bool:
    try:
        ip = ipaddress.IPv4Address(value)
    except (ValueError, TypeError):
        return False
    # Match the application's conservative address policy, including reserved exceptions.
    return ip.is_global and not ip.is_multicast and not ip.is_reserved and not any(
        ip in ipaddress.IPv4Network(cidr) for cidr in ['192.0.0.0/24', '192.88.99.0/24', '198.18.0.0/15'])


def snapshot(hosts: list[str], reader=fetch, now: datetime | None = None) -> tuple[str, dict]:
    now = now or datetime.now(timezone.utc)
    if not hosts or len(hosts) > 8 or len(set(hosts)) != len(hosts):
        raise ValueError('Invalid hostname list')
    lines = ['127.0.0.1 localhost']
    records = []
    ttl = 300
    for host in hosts:
        if not hostname(host):
            raise ValueError('Invalid hostname')
        data = reader(host)
        question = data.get('Question', [])
        if isinstance(question, dict):
            question = [question]  # AliDNS JSON API uses an object; Google-style JSON uses one-element arrays.
        if type(data.get('Status')) is not int or data['Status'] != 0 or data.get('TC', False) is not False or not isinstance(question, list) or len(question) != 1:
            raise ValueError('Invalid DNS status/question')
        if not isinstance(question[0], dict) or question[0].get('name', '').rstrip('.').lower() != host or type(question[0].get('type')) is not int or question[0]['type'] != 1:
            raise ValueError('DNS question mismatch')
        answers = data.get('Answer', [])
        if not isinstance(answers, list) or len(answers) > 64:
            raise ValueError('Invalid DNS answer count')
        reachable = {host}
        for _ in range(16):
            previous = len(reachable)
            for a in answers:
                if isinstance(a, dict) and a.get('type') == 5 and a.get('name', '').rstrip('.').lower() in reachable:
                    target = a.get('data', '').rstrip('.').lower()
                    lifetime = a.get('TTL')
                    if not hostname(target) or type(lifetime) is not int or not 1 <= lifetime <= 86400:
                        raise ValueError('Invalid DNS alias')
                    ttl = min(ttl, lifetime)
                    reachable.add(target)
            if len(reachable) == previous:
                break
        addresses = [a for a in answers if isinstance(a, dict) and type(a.get('type')) is int and a['type'] == 1]
        if any(a.get('name', '').rstrip('.').lower() not in reachable for a in addresses):
            raise ValueError('Unrelated DNS address')
        if not 1 <= len(addresses) <= 32:
            raise ValueError('No bounded IPv4 DNS answers')
        ips = []
        for item in addresses:
            ip = item.get('data')
            lifetime = item.get('TTL')
            if not public_ipv4(ip) or type(lifetime) is not int or not 1 <= lifetime <= 86400:
                raise ValueError('Non-public or invalid DNS answer')
            ttl = min(ttl, lifetime)
            if ip not in ips:
                ips.append(ip)
                lines.append(ip + ' ' + host)
        records.append({'hostname': host, 'addresses': ips})
    evidence = {'version': 'CLOUD_TEST_HOSTS_V1', 'resolver': RESOLVER, 'createdAt': now.isoformat(),
                'expiresAt': (now + timedelta(seconds=ttl)).isoformat(), 'records': records,
                'purpose': 'TEST_JVM_ONLY;NO_SYSTEM_DNS_CHANGE;PUBLIC_POLICY_AND_TLS_UNCHANGED'}
    return '\n'.join(lines) + '\n', evidence


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--env-file', type=Path, default=Path(__file__).resolve().parents[1] / '.env')
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--evidence', required=True, type=Path)
    parser.add_argument('--chat', action='store_true')
    parser.add_argument('--extra-host', action='append', default=[], help='Additional exact public CDN hostname for this test only')
    args = parser.parse_args()
    try:
        if args.output.resolve() == args.evidence.resolve() or args.output.exists() or args.evidence.exists():
            raise ValueError('Output files must be new and distinct')
        hosts = cloud_hosts(configuration(args.env_file), args.chat)
        for host in args.extra_host:
            if not hostname(host) or host.endswith(('.local', '.localhost', '.internal')):
                raise ValueError('Invalid extra public hostname')
            if host not in hosts:
                hosts.append(host)
        text, proof = snapshot(hosts)
        for p in [args.output, args.evidence]:
            p.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open('x', encoding='ascii', newline='\n') as f:
            f.write(text)
        with args.evidence.open('x', encoding='utf-8') as f:
            json.dump(proof, f, ensure_ascii=False, indent=2)
            f.write('\n')
        print(f'Created test-only public hosts snapshot: {len(proof["records"])} hosts; expiry recorded; no system settings changed')
        return 0
    except Exception as failure:
        # Never echo source configuration, remote bodies or signed resource addresses.
        print('Cloud hosts preparation failed: ' + type(failure).__name__ + '; values not logged')
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
