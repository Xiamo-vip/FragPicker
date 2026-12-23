"""Offline, fail-closed retrieval metrics. No network, models, credentials or automatic labels."""
from __future__ import annotations
import argparse
from collections import Counter
import hashlib
import json
import math
import os
import tempfile
from pathlib import Path
import re
import unicodedata
import uuid

SCHEMA = 'fragpicker-retrieval-eval/v1'
COUNTS = {'EXACT': 30, 'SYNONYM': 35, 'FUZZY': 35, 'TEMPORAL': 20,
          'CROSS_VIDEO': 25, 'VISUAL': 25, 'NO_ANSWER': 30}
SPLITS = {'TUNE', 'TEST'}
TIMED_KINDS = {'TRANSCRIPT', 'KEY_POINT', 'OCR', 'IMAGE_SIMILARITY', 'USER_NOTE'}
KINDS = TIMED_KINDS | {'TITLE', 'AUTHOR', 'NOTE', 'SUMMARY', 'AI_SUMMARY', 'KEYWORDS', 'POINTS', 'UNKNOWN'}


class Invalid(ValueError):
    """Only diagnostic codes (not input text or credentials) reach the CLI."""


def need(condition, code):
    if not condition:
        raise Invalid(code)


def object_pairs(pairs):
    result = {}
    for key, value in pairs:
        need(key not in result, 'DUPLICATE_JSON_KEY')
        result[key] = value
    return result


def read_json(path):
    with Path(path).open('rb') as source:
        raw = source.read(32 * 1024 * 1024 + 1)
    need(len(raw) <= 32 * 1024 * 1024, 'INPUT_TOO_LARGE')
    def invalid_constant(_):
        raise Invalid('NONFINITE_JSON_NUMBER')
    def finite_float(text):
        value = float(text)
        need(math.isfinite(value), 'NONFINITE_JSON_NUMBER')
        return value
    return json.loads(raw.decode('utf-8'), object_pairs_hook=object_pairs,
                      parse_constant=invalid_constant, parse_float=finite_float), hashlib.sha256(raw).hexdigest()


def integer(value, minimum=0):
    return type(value) is int and minimum <= value <= 9_223_372_036_854_775_807


def identity(value):
    return isinstance(value, str) and re.fullmatch(r'[1-9][0-9]{0,18}', value) is not None and int(value) <= 9_223_372_036_854_775_807


def label(value):
    return isinstance(value, str) and 0 < len(value.strip()) <= 200


def uuid_identity(value):
    try:
        return isinstance(value, str) and str(uuid.UUID(value)) == value and uuid.UUID(value).int != 0
    except (ValueError, TypeError, AttributeError):
        return False


def normalized(text):
    return ' '.join(unicodedata.normalize('NFKC', text).casefold().split())


def validate_dataset(data):
    need(data['schema'] == SCHEMA and data['purpose'] in {'SMOKE', 'FORMAL'}, 'BAD_DATASET_HEADER')
    scope = data['scope']
    need(isinstance(scope, dict) and set(scope) == {'instanceId', 'userId'} and uuid_identity(scope['instanceId']) and identity(scope['userId']), 'BAD_CORPUS_SCOPE')
    videos = {}
    for v in data['corpus']:
        need(identity(v['videoId']) and integer(v['durationMs'], 1), 'BAD_CORPUS_VIDEO')
        need(v['videoId'] not in videos, 'DUPLICATE_CORPUS_VIDEO')
        videos[v['videoId']] = v['durationMs']
    need(0 < len(videos) <= 100_000, 'EMPTY_OR_LARGE_CORPUS')
    queries, families, texts = {}, {}, set()
    for q in data['queries']:
        need(label(q['id']) and q['id'] not in queries, 'DUPLICATE_OR_BAD_QUERY_ID')
        need(q['split'] in SPLITS and q['category'] in COUNTS and label(q['familyId']), 'BAD_QUERY_PARTITION')
        need(isinstance(q['query'], str) and 0 < len(q['query'].strip()) <= 2000, 'BAD_QUERY_TEXT')
        text = normalized(q['query'])
        need(text not in texts, 'DUPLICATE_NORMALIZED_QUERY')
        texts.add(text)
        old = families.setdefault(q['familyId'], q['split'])
        need(old == q['split'], 'QUESTION_FAMILY_SPLIT_LEAK')
        need(type(q['answerable']) is bool and q['answerable'] == (q['category'] != 'NO_ANSWER'), 'BAD_ANSWERABILITY')
        evidence = q['evidence']
        need(isinstance(evidence, list) and bool(evidence) == q['answerable'], 'MISSING_OR_SPURIOUS_GOLD')
        seen = set()
        for e in evidence:
            need(e['videoId'] in videos and integer(e['startMs']) and integer(e['endMs']), 'BAD_GOLD_REFERENCE')
            need(e['startMs'] <= e['endMs'] <= videos[e['videoId']], 'GOLD_OUT_OF_BOUNDS')
            kinds = e['sourceKinds']
            need(isinstance(kinds, list) and bool(kinds) and all(isinstance(k, str) and k in TIMED_KINDS for k in kinds) and len(set(kinds)) == len(kinds), 'BAD_GOLD_SOURCE_KINDS')
            if q['category'] == 'VISUAL':
                need(set(kinds) <= {'OCR', 'IMAGE_SIMILARITY'}, 'VISUAL_NEEDS_VISUAL_EVIDENCE')
            key = (e['videoId'], e['startMs'], e['endMs'], tuple(sorted(kinds)))
            need(key not in seen, 'DUPLICATE_GOLD_EVIDENCE')
            seen.add(key)
        if q['category'] == 'CROSS_VIDEO':
            need(len({e['videoId'] for e in evidence}) >= 2, 'CROSS_VIDEO_NEEDS_MULTIPLE_SOURCES')
        annotation = q['annotation']
        expected = 'HUMAN_REVIEWED' if data['purpose'] == 'FORMAL' else 'SMOKE_REFERENCE'
        need(annotation['status'] == expected and label(annotation['reviewer']), 'ANNOTATION_PROVENANCE_REQUIRED')
        queries[q['id']] = q
    need(0 < len(queries) <= 100_000, 'EMPTY_OR_LARGE_QUERY_SET')
    if data['purpose'] == 'FORMAL':
        need(len(videos) == 100 and len(queries) == 200, 'FORMAL_SIZE_MUST_BE_100_200')
        need(Counter(q['category'] for q in queries.values()) == Counter(COUNTS), 'FORMAL_CATEGORY_COUNTS')
        need({q['split'] for q in queries.values()} == SPLITS, 'FORMAL_NEEDS_HELD_OUT_SPLIT')
        need(all({q['split'] for q in queries.values() if q['category'] == c} == SPLITS for c in COUNTS), 'FORMAL_STRATIFIED_SPLIT_REQUIRED')
    return videos, queries


def validate_run(run, dataset_hash, videos, queries):
    need(run['schema'] == SCHEMA and run['datasetSha256'] == dataset_hash, 'DATASET_VERSION_MISMATCH')
    need(run['split'] in SPLITS and label(run['method']), 'BAD_RUN_HEADER')
    context = run['context']
    need(isinstance(context, dict), 'RUN_CONTEXT_REQUIRED')
    checks = {'cpu': label, 'memoryMiB': lambda v: integer(v, 1),
              'indexedVideos': lambda v: integer(v, len(videos)), 'indexedSegments': integer, 'concurrency': lambda v: integer(v, 1),
              'warmup': lambda v: v in {'COLD', 'WARM', 'MIXED'}, 'engineVersion': label, 'indexVersion': label}
    need(set(context) <= set(checks), 'UNKNOWN_CONTEXT_FIELDS')
    for key, value in context.items():
        need(value is None or checks[key](value), 'BAD_RUN_CONTEXT')
    expected = {k for k, q in queries.items() if q['split'] == run['split']}
    need(expected, 'EMPTY_SELECTED_SPLIT')
    rows = {}
    for row in run['results']:
        need(row['queryId'] in expected and row['queryId'] not in rows, 'UNKNOWN_OR_DUPLICATE_RESULT')
        need(row['status'] in {'OK', 'ERROR'}, 'BAD_RESULT_STATUS')
        latency = row['latencyMs']
        need(latency is None or (type(latency) in (int, float) and math.isfinite(latency) and latency >= 0), 'BAD_LATENCY')
        need(row['abstained'] is None or type(row['abstained']) is bool, 'BAD_ABSTENTION')
        need(isinstance(row['items'], list) and len(row['items']) <= 1000, 'BAD_HIT_LIST')
        need(row['status'] != 'ERROR' or (not row['items'] and row['abstained'] is None), 'ERROR_CANNOT_PRETEND_ANSWER')
        for h in row['items']:
            need(h['videoId'] in videos, 'HIT_OUTSIDE_DECLARED_CORPUS')
            need(isinstance(h['sourceKind'], str) and h['sourceKind'] in KINDS, 'BAD_HIT_SOURCE_KIND')
            a, b = h['startMs'], h['endMs']
            need(h['sourceKind'] in TIMED_KINDS or (a is None and b is None), 'UNTIMED_SOURCE_HAS_TIMESTAMP')
            need(a is None or integer(a), 'BAD_HIT_START')
            need(b is None or (a is not None and integer(b) and b >= a), 'BAD_HIT_END')
            need(a is None or a <= videos[h['videoId']], 'HIT_OUT_OF_BOUNDS')
            need(b is None or b <= videos[h['videoId']], 'HIT_OUT_OF_BOUNDS')
        rows[row['queryId']] = row
    need(set(rows) == expected, 'MISSING_QUERY_RESULTS')
    return rows


def ratio(numerator, denominator):
    return {'numerator': numerator, 'denominator': denominator,
            'value': numerator / denominator if denominator else None}


def percentile95(values):
    # Nearest-rank P95, including failed requests. Never silently trim warmup/outliers.
    return sorted(values)[math.ceil(.95 * len(values)) - 1] if values else None


def unique(items, key):
    seen, result = set(), []
    for item in items:
        k = key(item)
        if k not in seen:
            seen.add(k)
            result.append(item)
    return result


def score_query(q, row):
    hits = row['items'] if row['status'] == 'OK' else []
    video_top = unique(hits, lambda h: h['videoId'])[:5]
    segment_top = unique(hits, lambda h: (h['videoId'], h['startMs'], h['endMs'], h['sourceKind']))[:5]
    relevant = {e['videoId'] for e in q['evidence']}
    found = relevant & {h['videoId'] for h in video_top}
    temporal = any(h['videoId'] == e['videoId'] and h['sourceKind'] in e['sourceKinds'] and h['startMs'] is not None and
                   (e['startMs'] <= h['startMs'] <= e['endMs'] or abs(h['startMs'] - e['startMs']) <= 5000)
                   for h in segment_top for e in q['evidence'])
    # Broad interval overlap with a start at zero is NOT a correctly located seek at 208s.
    rr = next((1 / i for i, h in enumerate(video_top, 1) if h['videoId'] in relevant), 0)
    return {'queryId': q['id'], 'category': q['category'], 'answerable': q['answerable'],
            'error': row['status'] == 'ERROR', 'goldVideoCount': len(relevant), 'foundVideoCount': len(found),
            'topVideoIds': [h['videoId'] for h in video_top], 'videoRecallAt5': len(found) / len(relevant) if relevant else None,
            'allSourcesAt5': bool(relevant) and found == relevant, 'mrrAt5': rr if relevant else None,
            'temporalHitAt5': temporal if relevant else None,
            'abstentionAssessed': row['status'] == 'ERROR' or row['abstained'] is not None,
            'correctAbstention': not q['answerable'] and row['status'] == 'OK' and row['abstained'] is True}


def aggregate(rows):
    answerable = [r for r in rows if r['answerable']]
    absent = [r for r in rows if not r['answerable']]
    assessed = [r for r in absent if r['abstentionAssessed']]
    abstention = ratio(sum(r['correctAbstention'] for r in assessed), len(absent))
    abstention['complete'] = len(assessed) == len(absent)
    if not abstention['complete']:
        abstention['value'] = None
    return {'queries': len(rows), 'errors': sum(r['error'] for r in rows),
            'videoRecallAt5': ratio(sum(r['videoRecallAt5'] for r in answerable), len(answerable)),
            'allSourcesSuccessAt5': ratio(sum(r['allSourcesAt5'] for r in answerable), len(answerable)),
            'mrrAt5': ratio(sum(r['mrrAt5'] for r in answerable), len(answerable)),
            'temporalHitAt5': ratio(sum(r['temporalHitAt5'] for r in answerable), len(answerable)),
            'noAnswerCoverage': ratio(len(assessed), len(absent)),
            'noAnswerCorrect': abstention}


def evaluate(dataset, run, dataset_hash):
    videos, queries = validate_dataset(dataset)
    need(run['scope'] == dataset['scope'], 'CORPUS_SCOPE_MISMATCH')
    rows = validate_run(run, dataset_hash, videos, queries)
    scored = [score_query(queries[k], rows[k]) for k in sorted(rows)]
    context = run['context']
    qualified = (label(context.get('cpu')) and integer(context.get('memoryMiB'), 1) and
                 integer(context.get('indexedVideos'), len(videos)) and integer(context.get('indexedSegments')) and integer(context.get('concurrency'), 1) and
                 context.get('warmup') in {'COLD', 'WARM', 'MIXED'} and label(context.get('engineVersion')) and
                 label(context.get('indexVersion')))
    measured = [v['latencyMs'] for v in rows.values() if v['latencyMs'] is not None]
    successful = [v['latencyMs'] for v in rows.values() if v['status'] == 'OK']
    return {'schema': SCHEMA, 'datasetSha256': dataset_hash, 'purpose': dataset['purpose'],
            'scopeSha256': hashlib.sha256(json.dumps(dataset['scope'], sort_keys=True).encode()).hexdigest(),
            'goldReferencedVideos': len({e['videoId'] for q in queries.values() for e in q['evidence']}),
            'queryCountsBySplit': {s: sum(q['split'] == s for q in queries.values()) for s in sorted(SPLITS)},
            'formalShapeValidated': dataset['purpose'] == 'FORMAL',
            'annotationProvenanceIndependentlyVerified': False,
            'method': run['method'], 'split': run['split'], 'corpusVideos': len(videos),
            'metrics': aggregate(scored),
            'byCategory': {c: aggregate([v for v in scored if v['category'] == c]) for c in COUNTS},
            'latency': {'definition': 'nearest-rank; all requests including errors',
                        'p95Ms': percentile95(measured) if len(measured) == len(rows) else None,
                        'successfulP95Ms': percentile95(successful) if None not in successful else None,
                        'measuredRequests': len(measured), 'coverage': ratio(len(measured), len(rows)),
                        'requests': len(rows), 'contextComplete': bool(qualified), 'context': context},
            'perQuery': scored,
            'sharedGoldVideosAcrossSplits': len({e['videoId'] for q in queries.values() if q['split'] == 'TUNE' for e in q['evidence']} &
                                                {e['videoId'] for q in queries.values() if q['split'] == 'TEST' for e in q['evidence']}),
            'notMeasured': ['citationSupport', 'duplicateKnowledgeF1', 'realUserStudy', 'humanAnnotationAuthenticity']}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dataset', required=True)
    parser.add_argument('--run', required=True)
    parser.add_argument('--output', required=True)
    args = parser.parse_args(argv)
    try:
        dataset, checksum = read_json(args.dataset)
        run, run_checksum = read_json(args.run)
        report = evaluate(dataset, run, checksum)
        report['runSha256'] = run_checksum
        report['scorerSha256'] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
        # Publish complete bytes atomically without overwriting old reports or input aliases.
        payload = (json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False) + '\n').encode('utf-8')
        output = Path(args.output)
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=output.parent, prefix='.retrieval-report-', delete=False) as target:
                temporary = Path(target.name)
                target.write(payload)
                target.flush()
                os.fsync(target.fileno())
            os.link(temporary, output)
        finally:
            if temporary is not None:
                temporary.unlink()
        print('EVALUATION_WRITTEN purpose=' + report['purpose'] + ' queries=' + str(report['metrics']['queries']) + '; exit=0')
        return 0
    except Invalid as e:
        print('EVALUATION_REJECTED ' + str(e))
    except (KeyError, TypeError, ValueError, OSError, OverflowError, RecursionError):
        print('EVALUATION_REJECTED INVALID_OR_UNREADABLE_INPUT_OR_OUTPUT')
    return 1


if __name__ == '__main__':
    raise SystemExit(main())
