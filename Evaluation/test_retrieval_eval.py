"""Synthetic fixtures validate metric implementation, never benchmark model quality."""
import copy
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import retrieval_eval as e

HASH='0'*64
SCOPE={'instanceId':'00000000-0000-4000-8000-000000000001','userId':'1'}


def query(id='q1', category='EXACT', split='TEST', video='1', start=208280, end=211000):
    answerable=category!='NO_ANSWER'
    evidence=[{'videoId':video,'startMs':start,'endMs':end,'sourceKinds':['OCR','IMAGE_SIMILARITY'] if category=='VISUAL' else ['TRANSCRIPT']}] if answerable else []
    if category=='CROSS_VIDEO':evidence.append({'videoId':'2','startMs':1000,'endMs':2000,'sourceKinds':['TRANSCRIPT']})
    return {'id':id,'query':'synthetic question '+id,'familyId':'family-'+id,'split':split,
            'category':category,'answerable':answerable,'evidence':evidence,
            'annotation':{'status':'SMOKE_REFERENCE','reviewer':'unit-fixture-not-a-human-study'}}


def dataset(*queries):
    return {'schema':e.SCHEMA,'purpose':'SMOKE','scope':dict(SCOPE),'corpus':[{'videoId':str(i),'durationMs':300000} for i in range(1,9)],'queries':list(queries or [query()])}


def hit(id='1',start=208280,end=211000,kind='TRANSCRIPT'):return {'videoId':id,'startMs':start,'endMs':end,'sourceKind':kind}


def row(id='q1',items=None,status='OK',latency=10,abstained=None):
    return {'queryId':id,'status':status,'latencyMs':latency,'abstained':abstained,'items':[] if items is None else items}


def run(*rows,context=None):
    return {'schema':e.SCHEMA,'datasetSha256':HASH,'scope':dict(SCOPE),'method':'UNIT_FIXTURE_NOT_MODEL_EVAL','split':'TEST','context':context or {},'results':list(rows or [row(items=[hit()])])}


class RetrievalEvaluationTest(unittest.TestCase):
    def score(self,d=None,r=None):return e.evaluate(d or dataset(),r or run(),HASH)
    def reject(self,d=None,r=None,code=''):
        with self.assertRaisesRegex(e.Invalid,code):self.score(d,r)

    def test_matching_video_and_seconds(self):
        report=self.score();self.assertEqual(1,report['metrics']['videoRecallAt5']['value']);self.assertEqual(1,report['metrics']['temporalHitAt5']['value'])
        self.assertFalse(report['annotationProvenanceIndependentlyVerified']);self.assertFalse(report['formalShapeValidated'])
        self.assertIn('citationSupport',report['notMeasured'])

    def test_video_and_segment_rank_cutoffs_are_explicit_and_different(self):
        hits=[hit('2',i*1000,i*1000+100) for i in range(6)]+[hit()]
        report=self.score(r=run(row(items=hits)))
        self.assertEqual(1,report['metrics']['videoRecallAt5']['value'])
        self.assertEqual(0,report['metrics']['temporalHitAt5']['value'])
        self.assertEqual(.5,report['metrics']['mrrAt5']['value'])

    def test_duplicate_intervals_cannot_consume_the_top_five(self):
        report=self.score(r=run(row(items=[hit('2',0,100)]*10+[hit()])))
        self.assertEqual(1,report['metrics']['temporalHitAt5']['value'])

    def test_broad_overlap_is_not_a_correct_seek(self):
        self.assertEqual(0,self.score(r=run(row(items=[hit(start=0,end=300000)])))['metrics']['temporalHitAt5']['value'])
        self.assertEqual(1,self.score(r=run(row(items=[hit(start=210000,end=210000)])))['metrics']['temporalHitAt5']['value'])

    def test_five_second_boundary_and_ocr_point(self):
        d=dataset(query(start=1000,end=1000))
        self.assertEqual(1,self.score(d,run(row(items=[hit(start=6000,end=None)])))['metrics']['temporalHitAt5']['value'])
        self.assertEqual(0,self.score(d,run(row(items=[hit(start=6001,end=None)])))['metrics']['temporalHitAt5']['value'])
        self.assertEqual(0,self.score(d,run(row(items=[hit(start=None,end=None)])))['metrics']['temporalHitAt5']['value'])

    def test_wrong_video_never_gets_temporal_credit(self):
        report=self.score(r=run(row(items=[hit('2')])))
        self.assertEqual(0,report['metrics']['temporalHitAt5']['value'])

    def test_visual_time_coincidence_with_speech_is_not_visual_evidence(self):
        d=dataset(query(category='VISUAL'))
        self.assertEqual(0,self.score(d,run())['metrics']['temporalHitAt5']['value'])
        self.assertEqual(1,self.score(d,run(row(items=[hit(kind='OCR')])))['metrics']['temporalHitAt5']['value'])
        d['queries'][0]['evidence'][0]['sourceKinds']=['TRANSCRIPT'];self.reject(d,code='VISUAL_NEEDS')
        self.reject(r=run(row(items=[hit(kind='SUMMARY')])),code='UNTIMED_SOURCE')

    def test_cross_video_macro_recall_is_not_all_sources_success(self):
        report=self.score(dataset(query(category='CROSS_VIDEO')),run())
        self.assertEqual(.5,report['metrics']['videoRecallAt5']['value']);self.assertEqual(0,report['metrics']['allSourcesSuccessAt5']['value'])

    def test_empty_retrieval_is_not_an_abstention(self):
        report=self.score(dataset(query(category='NO_ANSWER')),run(row()))
        self.assertIsNone(report['metrics']['noAnswerCorrect']['value']);self.assertEqual(0,report['metrics']['noAnswerCoverage']['value'])

    def test_partial_no_answer_labels_cannot_hide_missing_cases(self):
        d=dataset(query(category='NO_ANSWER'),query('q2',category='NO_ANSWER'))
        report=self.score(d,run(row(abstained=True),row('q2')))
        m=report['metrics']['noAnswerCorrect'];self.assertEqual(2,m['denominator']);self.assertIsNone(m['value']);self.assertFalse(m['complete'])

    def test_errors_are_misses_and_latency_samples_not_silently_dropped(self):
        d=dataset(query(),query('q2',category='NO_ANSWER'))
        report=self.score(d,run(row(status='ERROR',latency=9000),row('q2',status='ERROR',latency=10000)))
        self.assertEqual(2,report['metrics']['errors']);self.assertEqual(0,report['metrics']['videoRecallAt5']['value']);self.assertEqual(0,report['metrics']['noAnswerCorrect']['value'])
        self.assertEqual(10000,report['latency']['p95Ms']);self.assertIsNone(report['latency']['successfulP95Ms'])

    def test_all_no_answer_cases_are_required_for_accuracy(self):
        d=dataset(query(category='NO_ANSWER'),query('q2',category='NO_ANSWER'))
        report=self.score(d,run(row(abstained=True),row('q2',abstained=False)))
        self.assertEqual(.5,report['metrics']['noAnswerCorrect']['value']);self.assertTrue(report['metrics']['noAnswerCorrect']['complete'])
        self.assertFalse(self.score(r=run(row(abstained=True)))['perQuery'][0]['correctAbstention'])

    def test_corpus_scope_cannot_be_reused_for_another_user_or_database(self):
        r=run();r['scope']['userId']='2';self.reject(r=r,code='CORPUS_SCOPE_MISMATCH')
        r=run();r['scope']['instanceId']='00000000-0000-4000-8000-000000000002';self.reject(r=r,code='CORPUS_SCOPE_MISMATCH')
        d=dataset();d['scope']['instanceId']='not-a-uuid';self.reject(d=d,code='BAD_CORPUS_SCOPE')
        d=dataset();d['scope']['userId']=1;self.reject(d=d,code='BAD_CORPUS_SCOPE')

    def test_missing_duplicate_unknown_results_and_version_rejected(self):
        self.reject(r=run(row('other')),code='UNKNOWN_OR_DUPLICATE')
        self.reject(r=run(row(),row()),code='UNKNOWN_OR_DUPLICATE')
        r=run();r['results']=[];self.reject(r=r,code='MISSING_QUERY')
        r=run();r['datasetSha256']='1'*64;self.reject(r=r,code='DATASET_VERSION')

    def test_bounds_types_and_unknown_corpus_hits(self):
        for bad in [hit('999'),hit(start=True),hit(start=-1),hit(start=300001,end=None),hit(start=2000,end=1000)]:
            with self.subTest(bad=bad):self.reject(r=run(row(items=[bad])))
        for latency in [True,-1,float('nan'),float('inf')]:
            with self.subTest(latency=latency):self.reject(r=run(row(latency=latency)),code='LATENCY')
        self.reject(r=run(row(status='ERROR',abstained=True)),code='ERROR_CANNOT')

    def test_gold_bounds_and_cross_video_requirements(self):
        d=dataset();d['queries'][0]['evidence'][0]['endMs']=300001;self.reject(d=d,code='GOLD_OUT_OF_BOUNDS')
        d=dataset(query(category='CROSS_VIDEO'));d['queries'][0]['evidence'].pop();self.reject(d=d,code='MULTIPLE_SOURCES')
        d=dataset();d['queries'][0]['evidence']*=2;self.reject(d=d,code='DUPLICATE_GOLD')

    def test_family_and_normalized_text_split_leaks_rejected(self):
        q=query('q2',split='TUNE');q['familyId']='family-q1';self.reject(d=dataset(query(),q),code='FAMILY_SPLIT_LEAK')
        a=query();a['query']=' Redis  Ａ '
        b=query('q2');b['query']='redis A';self.reject(d=dataset(a,b),code='NORMALIZED_QUERY')

    def test_split_is_pinned_not_chosen_by_available_results(self):
        d=dataset(query(),query('q2',split='TUNE'));self.reject(d,run(row('q2')),code='UNKNOWN_OR_DUPLICATE')
        self.assertEqual(1,self.score(d,run())['metrics']['queries'])

    def test_mysql_bigint_ids_are_lossless_strings(self):
        d=dataset();d['corpus'][0]['videoId']='9223372036854775807';d['queries'][0]['evidence'][0]['videoId']='9223372036854775807'
        self.assertEqual(1,self.score(d,run(row(items=[hit('9223372036854775807')])))['metrics']['videoRecallAt5']['value'])
        d['corpus'][0]['videoId']='9223372036854775808';self.reject(d,code='BAD_CORPUS')

    def test_nearest_rank_p95(self):
        self.assertEqual(19,e.percentile95(list(range(1,21))));self.assertEqual(7,e.percentile95([7]));self.assertIsNone(e.percentile95([]))

    def test_unmeasured_latency_is_not_zero_or_a_partial_percentile(self):
        report=self.score(r=run(row(latency=None)))
        self.assertIsNone(report['latency']['p95Ms']);self.assertEqual(0,report['latency']['measuredRequests'])
        d=dataset(query(),query('q2'))
        report=self.score(d,run(row(latency=1),row('q2',latency=None)))
        self.assertIsNone(report['latency']['p95Ms']);self.assertEqual(.5,report['latency']['coverage']['value'])

    def test_hardware_presence_is_not_independent_proof(self):
        ctx={'cpu':'UNIT synthetic cpu','memoryMiB':1024,'indexedVideos':8,'indexedSegments':24,'concurrency':1,'warmup':'WARM','engineVersion':'unit','indexVersion':'unit'}
        self.assertTrue(self.score(r=run(context=ctx))['latency']['contextComplete']);self.assertFalse(self.score()['latency']['contextComplete'])
        self.reject(r=run(context={'accessToken':'must-not-be-copied'}),code='UNKNOWN_CONTEXT')
        self.reject(r=run(context={'memoryMiB':True}),code='BAD_RUN_CONTEXT')

    def formal_shape_fixture(self):
        # Fabricated metadata is intentional: the scorer must NEVER claim it proves real humans.
        d=dataset();d['purpose']='FORMAL';d['corpus']=[{'videoId':str(i),'durationMs':300000} for i in range(1,101)];d['queries']=[]
        for category,count in e.COUNTS.items():
            for j in range(count):
                q=query(category+'-'+str(j),category,'TUNE' if j%2==0 else 'TEST');q['annotation']['status']='HUMAN_REVIEWED';d['queries'].append(q)
        return d

    def test_formal_size_counts_and_stratified_partition(self):
        d=self.formal_shape_fixture();e.validate_dataset(d)
        r=run(*[row(q['id']) for q in d['queries'] if q['split']=='TEST'])
        report=self.score(d,r);self.assertTrue(report['formalShapeValidated']);self.assertFalse(report['annotationProvenanceIndependentlyVerified'])
        d['queries'].pop();self.reject(d,r,code='FORMAL_SIZE')
        d=self.formal_shape_fixture();d['queries'][0]['category']='FUZZY';self.reject(d,r,code='CATEGORY_COUNTS')
        d=self.formal_shape_fixture()
        for q in d['queries']:
            if q['category']=='VISUAL':q['split']='TUNE'
        self.reject(d,r,code='STRATIFIED')

    def test_cli_atomic_report_and_no_overwrite_or_input_alias(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);dp=root/'dataset.json';rp=root/'run.json';out=root/'report.json'
            dp.write_text(json.dumps(dataset()),encoding='utf-8');_,checksum=e.read_json(dp)
            r=run();r['datasetSha256']=checksum;rp.write_text(json.dumps(r),encoding='utf-8')
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0,e.main(['--dataset',str(dp),'--run',str(rp),'--output',str(out)]));before=out.read_bytes()
                self.assertEqual(1,e.main(['--dataset',str(dp),'--run',str(rp),'--output',str(out)]));self.assertEqual(before,out.read_bytes())
                old=dp.read_bytes();self.assertEqual(1,e.main(['--dataset',str(dp),'--run',str(rp),'--output',str(dp)]));self.assertEqual(old,dp.read_bytes())
            self.assertEqual([],list(root.glob('.retrieval-report-*')))

    def test_duplicate_json_and_nonfinite_rejected_without_echo(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/'bad.json'
            for payload,code in [(' {"private":"secret","private":2}', 'DUPLICATE_JSON'),('{"x":NaN}','NONFINITE_JSON'),('{"ignored":1e999}','NONFINITE_JSON')]:
                p.write_text(payload,encoding='utf-8')
                with self.assertRaisesRegex(e.Invalid,code):e.read_json(p)
            p.write_text('{"private":"secret"}',encoding='utf-8');out=Path(tmp)/'out.json';buf=io.StringIO()
            with contextlib.redirect_stdout(buf):self.assertEqual(1,e.main(['--dataset',str(p),'--run',str(p),'--output',str(out)]))
            self.assertNotIn('secret',buf.getvalue());self.assertFalse(out.exists())


if __name__=='__main__':unittest.main()
