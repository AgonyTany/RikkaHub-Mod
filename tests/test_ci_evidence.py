"""Ordinary CI evidence must disclose coverage gaps, never arbitrary test/log contents."""
import hashlib
import json
import os
from pathlib import Path
import random
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zlib

ROOT=Path(__file__).resolve().parents[1]
TOOLS=ROOT/'tools'
MANIFEST={k:json.loads((TOOLS/f'{k}-test-cases.json').read_text()) for k in ('jvm','device')}
DEVICE_ROOTS={'plugin-runtime':'mod/plugin-runtime/build/outputs/androidTest-results/connected',
              'host':'mod/host/build/outputs/androidTest-results/connected',
              'app':'app/build/outputs/androidTest-results/connected',
              'speech':'speech/build/outputs/androidTest-results/connected'}
JVM_ROOTS={m:f'mod/{m}/build/test-results/testDebugUnitTest' for m in ('plugin-api','plugin-core','plugin-runtime','host')}
JVM_ROOTS.update({'restore-journal':'app/build/test-results/testGithubDebugUnitTest',
                  'ai':'ai/build/test-results/testReleaseUnitTest',**{m:f'{m}/build/test-results/testDebugUnitTest' for m in ('common','speech','search','oauth','mediagen','ui','terminal','document','workspace')}})
NAMES=('display-narrow-zh-light.png','display-narrow-en-dark.png','display-wide-en-dark.png')
LABELS=('isolated-vm-text-count','64-tools-cold-plan-and-enumerate','64-tools-warm-collision-filter','256-market-catalog-parse','128-installed-256-market-updates')
SECRET='fixture-private-prompt-and-secret-never-publish'

def png(seed):
    w,h=112,64
    rng=random.Random(seed)
    payload=b''.join(b'\0'+rng.randbytes(w*3) for _ in range(h))
    def chunk(kind,data):
        return struct.pack('>I',len(data))+kind+data+struct.pack('>I',zlib.crc32(kind+data)&0xffffffff)
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(payload))+chunk(b'IEND',b'')

class CiEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        self.src=self.root/'src'; self.src.mkdir()
        self.runner=self.root/'runner';self.runner.mkdir()
        self.output=self.runner/'evidence'
        self.summary=self.root/'summary.md'
        self.env={**os.environ,'GITHUB_SHA':'a'*40,'GITHUB_RUN_ID':'12345','GITHUB_RUN_ATTEMPT':'2',
                  'GITHUB_STEP_SUMMARY':str(self.summary),'UPSTREAM_SHA':'b'*40,'VERSION':'3.5.1.6','CODE':'20506',
                  'CI_INTEGRATION_RESULT':'success','CI_EXECUTION_RESULT':'failure','CI_PACKAGE_RESULT':'skipped','CI_DISPLAY_UPLOAD_RESULT':'skipped',
                  'UNRELATED_FIXTURE_SECRET':SECRET}
    def reports(self,kind,changes=None):
        changes=changes or {}
        roots=DEVICE_ROOTS if kind=='device' else JVM_ROOTS
        ids=MANIFEST[kind]
        for mod,names in ids.items():
            directory=self.src/roots[mod];directory.mkdir(parents=True,exist_ok=True)
            suite=ET.Element('testsuite',name='ordinary fixture')
            for identity in names:
                alternatives=changes.get(identity,['passed'])
                cls,method=identity.rsplit('.',1)
                for state in alternatives:
                    if state=='missing': continue
                    case=ET.SubElement(suite,'testcase',classname=cls,name=method)
                    if state in ('failure','error','skipped'):
                        ET.SubElement(case,state,message=SECRET).text=SECRET
            ET.SubElement(suite,'system-out').text=SECRET
            ET.ElementTree(suite).write(directory/'TEST-fixture.xml',encoding='utf-8')
    def receipts(self,invalid=False):
        folder=self.src/'app/build/outputs/connected_android_test_additional_output/fixture'
        folder.mkdir(parents=True)
        lines=[f'I/RikkaPerf( 101): {x} warmup=2 samples=7 median_ms=1.25 p95_ms=2.5' for x in LABELS]
        for i,name in enumerate(NAMES):
            raw=png(i);(folder/name).write_bytes(raw)
            sha=hashlib.sha256(raw).hexdigest() if not (invalid and i==1) else '3'*64
            lines.append(f'I/DisplayProof( 101): {name} 112x64 {len(raw)} bytes sha256={sha}')
        (self.runner/'rikka-perf.log').write_text('\n'.join(lines)+f'\nI/RikkaPerf( 101): arbitrary {SECRET}\n')
    def python_ok(self):
        (self.runner/'rikka-ci-python.log').write_text(f'test_fixture (ordinary) ... ok\n{SECRET}\nRan 75 tests in 1.234s\n\nOK\n')
    def run_evidence(self,kind):
        r=subprocess.run([sys.executable,str(TOOLS/'ci_evidence.py'),'--kind',kind,'--source',str(self.src),
                          '--runner-temp',str(self.runner),'--output',str(self.output)],env=self.env,cwd=self.root,capture_output=True,text=True)
        self.assertEqual(r.returncode,0,'normal audit should preserve evidence even for failed tests: '+r.stderr[-400:])
        path=self.output/f'{kind}.json'
        self.assertTrue(path.is_file(),'exact named artifact missing')
        raw=path.read_text()
        self.assertNotIn(SECRET,raw)
        self.assertNotIn(SECRET,self.summary.read_text())
        return json.loads(raw)
    def test_failed_device_retains_actual_missing_identity_and_only_valid_synthetic_images(self):
        self.assert_failed_device_retains_actual_missing_identity_and_only_valid_synthetic_images()

    def assert_failed_device_retains_actual_missing_identity_and_only_valid_synthetic_images(self):
        # Seven exact missing identities in actual CI run 53015096258, not
        # all future methods belonging to these three test classes.
        missing=[
            'me.rerere.rikkahub.data.ai.mcp.McpDiscoveryLifecycleTest.discoverySuccessClosesAndCancellationStopsWithoutExtraCall',
            'me.rerere.rikkahub.data.ai.mcp.McpDiscoveryLifecycleTest.normalDiscoveryFallbackClosesBothResponses',
            'me.rerere.rikkahub.ui.pages.chat.DrawerUpdateVisibilityTest.modalClosedCancelsAndReopensOnlyOneCollectionAcrossScrollAndLifecycle',
            'me.rerere.rikkahub.ui.pages.chat.DrawerUpdateVisibilityTest.permanentDrawerStaysVisibleAndOnlyDisablingOrLeavingStopsCollection',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.cancellationBeforeHeadersCancelsSingleCall',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.firstChunkDeliveredBeforeLaterBlockedBodyAndStopCancelsCall',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.ordinaryOrderAndEofAndHttpErrorClose',
        ]
        self.assertEqual(len(missing),7)
        self.reports('device',{n:['missing'] for n in missing})
        self.receipts();self.python_ok()
        data=self.run_evidence('device')
        self.assertEqual(data['run'],{'candidate_sha':'a'*40,'upstream_sha':'b'*40,'run_id':'12345','attempt':'2','version':'3.5.1.6','code':'20506'})
        self.assertEqual(data['steps']['execution'],'failure')
        self.assertEqual(data['tests']['counts']['passed'],sum(map(len,MANIFEST['device'].values()))-7)
        self.assertEqual(data['tests']['counts']['missing'],7)
        self.assertEqual(set(k for k,v in data['tests']['identities'].items() if v=='missing'),set(missing))
        self.assertFalse(data['tests']['all_expected_pass'])
        self.assertEqual(data['python']['tests'],75)
        self.assertEqual(data['python']['outcome'],'passed')
        self.assertEqual(set(data['performance']),set(LABELS))
        self.assertTrue(all(x['status']=='observed' and x['samples']==7 for x in data['performance'].values()))
        self.assertTrue(data['display']['validated'])
        self.assertTrue(data['display']['copied_for_failed_or_missing_upload'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json',*NAMES})
        total=sum(map(len,MANIFEST['device'].values()))
        self.assertIn(f'{total-7} / {total}',self.summary.read_text())
    def test_historical_failure_remains_exact_after_future_same_class_registration(self):
        global TOOLS
        original_tools=TOOLS
        future='me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.futureRegisteredLifecycleCase'
        self.assertNotIn(future,MANIFEST['device']['speech'])
        tools=self.root/'future-tools'
        shutil.copytree(original_tools,tools)
        MANIFEST['device']['speech'].append(future)
        try:
            (tools/'device-test-cases.json').write_text(json.dumps(MANIFEST['device']))
            TOOLS=tools
            self.assert_failed_device_retains_actual_missing_identity_and_only_valid_synthetic_images()
            data=json.loads((self.output/'device.json').read_text())
            self.assertEqual(data['tests']['identities'][future],'passed')
        finally:
            TOOLS=original_tools
            MANIFEST['device']['speech'].remove(future)

    def test_partial_or_invalid_proof_preserves_complete_valid_original_set(self):
        self.reports('device');self.receipts();self.python_ok()
        folder=self.src/'app/build/outputs/connected_android_test_additional_output/fixture'
        proof=self.runner/'display-proof';proof.mkdir()
        (proof/NAMES[0]).write_bytes((folder/NAMES[0]).read_bytes())
        for scenario in ('partial','invalid','already_uploaded'):
            with self.subTest(scenario=scenario):
                self.output=self.runner/f'evidence-{scenario}'
                if scenario=='invalid':
                    (proof/NAMES[1]).write_bytes(b'incomplete previous copy')
                    (proof/NAMES[2]).write_bytes((folder/NAMES[2]).read_bytes())
                if scenario=='already_uploaded':
                    self.env.update(CI_DISPLAY_UPLOAD_RESULT='success')
                data=self.run_evidence('device')
                self.assertTrue(data['display']['validated'])
                self.assertEqual(data['display']['copied_for_failed_or_missing_upload'],scenario!='already_uploaded')
                if scenario=='already_uploaded':
                    self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
                else:
                    self.assertEqual({p.name for p in self.output.iterdir()},{'device.json',*NAMES})
                    for name in NAMES:
                        self.assertEqual((self.output/name).read_bytes(),(folder/name).read_bytes())

    def test_partial_proof_does_not_mix_sources_or_accept_ambiguous_original_set(self):
        self.reports('device');self.receipts()
        folder=self.src/'app/build/outputs/connected_android_test_additional_output/fixture'
        proof=self.runner/'display-proof';proof.mkdir()
        raw=(folder/NAMES[0]).read_bytes()
        (proof/NAMES[0]).write_bytes(raw)
        (folder/NAMES[0]).unlink()
        data=self.run_evidence('device')
        self.assertFalse(data['display']['validated'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
        # A complete but ambiguous original set must also remain metadata-only.
        (folder/NAMES[0]).write_bytes(raw)
        duplicate=folder.parent/'another';duplicate.mkdir()
        (duplicate/NAMES[1]).write_bytes((folder/NAMES[1]).read_bytes())
        self.output=self.runner/'evidence-duplicate'
        data=self.run_evidence('device')
        self.assertFalse(data['display']['validated'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
        # With three valid copied files the trusted complete proof is sufficient,
        # even if AGP's original directory retained ambiguous copies.
        for name in NAMES:
            (proof/name).write_bytes((folder/name).read_bytes())
        self.output=self.runner/'evidence-complete-proof'
        data=self.run_evidence('device')
        self.assertTrue(data['display']['validated'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json',*NAMES})

    def test_normal_device_does_not_duplicate_existing_screenshot_artifact(self):
        self.reports('device');self.receipts();self.python_ok()
        self.env.update(CI_EXECUTION_RESULT='success',CI_DISPLAY_UPLOAD_RESULT='success')
        data=self.run_evidence('device')
        self.assertTrue(data['tests']['all_expected_pass'])
        self.assertTrue(data['display']['validated'])
        self.assertFalse(data['display']['copied_for_failed_or_missing_upload'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
    def test_unmatched_capture_receipt_remains_metadata_only(self):
        self.reports('device');self.receipts(invalid=True)
        data=self.run_evidence('device')
        self.assertFalse(data['display']['validated'])
        self.assertFalse(data['display']['copied_for_failed_or_missing_upload'])
        self.assertEqual(set(data['display']['receipts']),set(NAMES))
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
    def test_missing_capture_is_explicit_and_corrupt_matching_bytes_not_uploaded(self):
        self.reports('device');self.receipts()
        folder=self.src/'app/build/outputs/connected_android_test_additional_output/fixture'
        raw=(folder/NAMES[1]).read_bytes()[:-9]
        (folder/NAMES[1]).write_bytes(raw)
        log=self.runner/'rikka-perf.log'
        lines=log.read_text().splitlines()
        lines=[f'I/DisplayProof( 101): {NAMES[1]} 112x64 {len(raw)} bytes sha256={hashlib.sha256(raw).hexdigest()}' if NAMES[1] in line else line for line in lines]
        log.write_text('\n'.join(lines)+'\n')
        data=self.run_evidence('device')
        self.assertFalse(data['display']['validated'])
        self.assertEqual({p.name for p in self.output.iterdir()},{'device.json'})
        # Another regular run aborts before displaying its third view. Report what is absent.
        self.output=self.runner/'second-evidence'
        log.write_text('\n'.join(line for line in lines if NAMES[2] not in line)+'\n')
        data=self.run_evidence('device')
        self.assertEqual(data['display']['receipts'].get(NAMES[2], {}).get('status'),'not_observed')
        self.assertFalse(data['display']['validated'])

    def test_new_upstream_without_expected_code_can_record_actual_verified_code(self):
        self.reports('jvm');self.env.update(CODE='',CI_PACKAGE_RESULT='success')
        (self.root/'badging.txt').write_text("package: name='me.rerere.rikkahub' versionCode='30001' versionName='3.5.1.6'\nnative-code: 'arm64-v8a'\n")
        data=self.run_evidence('build')
        self.assertEqual(data['run']['code'],'')
        self.assertEqual(data['package']['observed_version_code'],'30001')
        self.assertTrue(data['package']['verified'])

    def test_nonpassing_reports_are_distinguished_without_raw_errors(self):
        names=MANIFEST['jvm']['plugin-api']
        other=MANIFEST['jvm']['plugin-core'][0]
        self.reports('jvm',{names[0]:['passed','passed'],names[1]:['failure'],other:['skipped']})
        d=self.src/JVM_ROOTS['plugin-api']
        (d/'TEST-unreadable.xml').write_text('<broken '+SECRET)
        (d/'TEST-unexpected.xml').write_text(f'<testsuite><testcase classname="{SECRET}" name="not_declared"/></testsuite>')
        (self.runner/'rikka-ci-python.log').write_text(f'Ran 75 tests in 1.4s\n{SECRET}\n')
        data=self.run_evidence('build')
        self.assertEqual(data['tests']['identities'][names[0]],'duplicate')
        self.assertEqual(data['tests']['identities'][names[1]],'failed')
        self.assertEqual(data['tests']['identities'][other],'skipped')
        self.assertEqual(data['tests']['unknown_cases'],1)
        self.assertEqual(data['tests']['unreadable_reports'],1)
        self.assertFalse(data['tests']['all_expected_pass'])
        self.assertNotEqual(data['python']['outcome'],'passed')
        self.assertFalse(data['package']['verified'])
    def test_ordinary_build_records_501_exact_actual_and_expected_package(self):
        self.reports('jvm');self.python_ok()
        expected=(TOOLS/'regression-fixtures/expected.txt').read_text().splitlines()
        (self.runner/'rikka-ci-supplemental.log').write_text(''.join(f'SUPPLEMENTAL CASE PASS {x}\n' for x in expected)+f'SUPPLEMENTAL PASS: {len(expected)} exact synthetic source-slice identities, not Android device tests\nPLAY_UPDATE_GATE calls=0 visibleLoading=true\n{SECRET}')
        self.env.update(CI_EXECUTION_RESULT='success',CI_PACKAGE_RESULT='success')
        (self.root/'badging.txt').write_text("package: name='me.rerere.rikkahub' versionCode='20506' versionName='3.5.1.6'\nnative-code: 'arm64-v8a'\n"+SECRET)
        data=self.run_evidence('build')
        self.assertEqual(data['tests']['counts']['passed'],sum(map(len,MANIFEST['jvm'].values())))
        self.assertTrue(data['tests']['all_expected_pass'])
        self.assertTrue(data['package']['verified'])
        self.assertTrue(data['supplemental']['all_expected_pass'])
        self.assertTrue(data['supplemental']['play_zero_requests'])
        self.assertEqual(data['package']['expected'],{'name':'me.rerere.rikkahub','version':'3.5.1.6','code':'20506','abi':'arm64-v8a'})
        self.assertEqual({p.name for p in self.output.iterdir()},{'build.json'})
    def test_package_wrong_identity_never_claims_verified(self):
        self.env.update(CI_PACKAGE_RESULT='failure')
        (self.root/'badging.txt').write_text(f"package: name='{SECRET}' versionCode='1' versionName='0'\nnative-code: 'x86'\n")
        data=self.run_evidence('build')
        self.assertFalse(data['package']['verified'])
        self.assertFalse(data['package']['matches_expected'])
        self.assertEqual(data['tests']['counts']['missing'],sum(map(len,MANIFEST['jvm'].values())))
    def test_missing_preparation_still_records_not_run_after_failed_step(self):
        self.env.update(CI_INTEGRATION_RESULT='failure',CI_EXECUTION_RESULT='skipped')
        data=self.run_evidence('device')
        self.assertEqual(data['steps']['integration'],'failure')
        self.assertEqual(data['steps']['execution'],'skipped')
        self.assertEqual(data['tests']['counts']['missing'],sum(map(len,MANIFEST['device'].values())))
        self.assertEqual(data['python']['outcome'],'not_observed')
        self.assertFalse(data['display']['validated'])
        self.assertTrue(all(v['status']=='not_observed' for v in data['display']['receipts'].values()))
    def test_missing_new_ui_report_does_not_certify_the_complete_build(self):
        self.reports('jvm')
        ui_ids=MANIFEST['jvm']['ui']
        self.assertTrue(ui_ids)
        (self.src/JVM_ROOTS['ui']/'TEST-fixture.xml').unlink()
        self.python_ok()
        data=self.run_evidence('build')
        self.assertFalse(data['tests']['all_expected_pass'])
        self.assertEqual({k for k,v in data['tests']['identities'].items() if v=='missing'},set(ui_ids))

    def test_missing_terminal_or_document_root_remains_incomplete_evidence(self):
        for module in ('terminal','document','workspace'):
            with self.subTest(module=module):
                self.output=self.runner/f'evidence-{module}-missing'
                self.reports('jvm')
                (self.src/JVM_ROOTS[module]/'TEST-fixture.xml').unlink()
                self.python_ok()
                data=self.run_evidence('build')
                self.assertFalse(data['tests']['all_expected_pass'])
                self.assertEqual(set(MANIFEST['jvm'][module]),{i for i,v in data['tests']['identities'].items() if v=='missing'})

    def test_workflow_exports_only_normal_verify_evidence_after_success_or_failure(self):
        text=(ROOT/'.github/workflows/release.yml').read_text()
        for job in ('build','device'):
            self.assertIn(f'Collect {job} CI evidence',text)
            self.assertIn(f'Upload {job} CI evidence (whitelist)',text)
            self.assertIn(f'ci-evidence/{job}/{job}.json',text)
            self.assertIn(f'ci-evidence-{job}-',text)
        # Ordinary evidence blocks have always-style conditions; formal signed trial/draft/publish is not part of evidence.
        fragments=re.findall(r'      - name: (?:Collect|Upload) (?:build|device) CI evidence[^\n]*\n.*?(?=\n      - |\n  \w+:|\Z)',text,re.S)
        self.assertEqual(len(fragments),4)
        for fragment in fragments:
            self.assertIn("always()",fragment)
            self.assertIn("!cancelled()",fragment)
            self.assertIn("needs.check.outputs.operation == 'verify'",fragment)
            self.assertNotRegex(fragment,r'unsigned\.apk|source\.tar\.gz|\*\.log|\*\*/')
