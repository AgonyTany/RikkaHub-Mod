"""Mutation guards for the future explicit draft/publish workflow; all API calls stubbed here."""
import sys
import hashlib
import io
import json
import tempfile
import zipfile
from pathlib import Path
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
import release_gate
from prepare import BASE

CANDIDATE='a'*40
RUN_ID=123
TAG=f"v{BASE['version']}.{BASE['revision']}"
OWNER=BASE['repository'].split('/')[0]
RUN=dict(id=RUN_ID,head_sha=CANDIDATE,head_branch='main',event='workflow_dispatch',
         path='.github/workflows/release.yml',run_attempt=1,status='completed',conclusion='success',
         repository=dict(full_name=BASE['repository'],id=42),actor=dict(login=OWNER),triggering_actor=dict(login=OWNER))
JOBS=dict(total_count=5,jobs=[dict(name=name,head_sha=CANDIDATE,status='completed',
         conclusion='skipped' if name=='publish' else 'success',run_id=RUN_ID,
         steps=[{'name':'Upload independent immutable draft proof','conclusion':'success'}] if name=='draft' else [])
         for name in ('check','build','device','draft','publish')])
HEAD={'ref':'refs/heads/main','object':{'sha':CANDIDATE,'type':'commit'}}
CURRENT={'tag_name':'v3.5.1.5','draft':False,'prerelease':False}


class GateTest(unittest.TestCase):
    def api(self, run=RUN, jobs=JOBS, head=HEAD, current=CURRENT, refs=(), releases=()):
        def fetch(path):
            if path.endswith('git/ref/heads/main'):return head
            if path.endswith('releases/latest'):return current
            if '/matching-refs/tags/' in path:return list(refs)
            if path.endswith('/attempts/1/jobs?per_page=100'):return jobs
            if path.endswith('/actions/runs/123'):return run
            raise AssertionError(path)
        return patch.multiple(release_gate,api=fetch,api_pages=lambda path:[list(releases)])

    def test_reviewed_draft_requires_exact_successful_run_and_all_jobs(self):
        with self.api():
            release_gate.reviewed_run(CANDIDATE,TAG,RUN_ID)
        for run in [dict(RUN,head_sha='b'*40),dict(RUN,conclusion='failure'),dict(RUN,run_attempt=2),
                    dict(RUN,head_branch='dev/plugins'),dict(RUN,event='push'),dict(RUN,actor=dict(login='other')),
                    dict(RUN,path='.github/workflows/other.yml')]:
            with self.subTest(run=run),self.api(run=run),self.assertRaises(ValueError):
                release_gate.reviewed_run(CANDIDATE,TAG,RUN_ID)
        for missing,failure in [('draft',None),(None,'device'),(None,'publish')]:
            records=[dict(row,conclusion=('failure' if row['name']==failure else row['conclusion']))
                     for row in JOBS['jobs'] if row['name']!=missing]
            with self.subTest(missing=missing,failure=failure),self.api(jobs=dict(total_count=len(records),jobs=records)),self.assertRaises(ValueError):
                release_gate.reviewed_run(CANDIDATE,TAG,RUN_ID)

    def test_stale_main_or_published_version_blocks_draft_and_promotion(self):
        for args in [dict(head=dict(HEAD,object={'sha':'b'*40,'type':'commit'})),dict(current=dict(CURRENT,tag_name=TAG))]:
            with self.api(**args):
                with self.assertRaises(ValueError): release_gate.draft_target(CANDIDATE,TAG)
                with self.assertRaises(ValueError): release_gate.reviewed_run(CANDIDATE,TAG,RUN_ID)

    def proof_zip(self, **changes):
        proof=dict(proofSchema=1,repository=BASE['repository'],candidateCommit=CANDIDATE,
                   runId=RUN_ID,releaseId=77,tag=TAG,version=TAG[1:])
        proof.update(changes)
        data=io.BytesIO()
        with zipfile.ZipFile(data,'w') as z:z.writestr('release-readback-proof.json',json.dumps(proof))
        return data.getvalue()

    def proof_api(self, data, **changes):
        a={'id':555,'name':f'draft-release-proof-{RUN_ID}','expired':False,
           'expires_at':'2099-01-01T00:00:00Z','size_in_bytes':len(data),
           'digest':'sha256:'+hashlib.sha256(data).hexdigest(),
           'workflow_run':{'id':RUN_ID,'repository_id':42,'head_repository_id':42,'head_branch':'main','head_sha':CANDIDATE}}
        a.update(changes)
        def fetch(path):
            if path.endswith('/actions/runs/123/artifacts?per_page=100'):return {'total_count':1,'artifacts':[a]}
            if path.endswith('/actions/artifacts/555'):return a
            if path.endswith('git/ref/heads/main'):return HEAD
            if path.endswith('releases/latest'):return CURRENT
            if path.endswith('/attempts/1/jobs?per_page=100'):return JOBS
            if path.endswith('/actions/runs/123'):return RUN
            raise AssertionError(path)
        return patch.multiple(release_gate,api=fetch,download_archive=lambda artifact_id,path:path.write_bytes(data))

    def test_proof_exact_run_artifact_and_digest_required_and_read_back(self):
        data=self.proof_zip();digest=hashlib.sha256(data).hexdigest()
        with tempfile.TemporaryDirectory() as temp:
            out=Path(temp)/'proof.json'
            with self.proof_api(data):
                release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,digest,out)
            self.assertEqual(json.loads(out.read_text())['releaseId'],77)
        for changes in [dict(expired=True),dict(id=556),dict(digest='sha256:'+'0'*64),
                        dict(workflow_run=dict(id=456)),dict(expires_at='2000-01-01T00:00:00Z')]:
            with self.subTest(changes=changes),tempfile.TemporaryDirectory() as temp:
                out=Path(temp)/'proof.json'
                with self.proof_api(data,**changes),self.assertRaises(ValueError):
                    release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,digest,out)
                self.assertFalse(out.exists())

    def test_proof_archive_identity_and_tampering_rejected(self):
        for data in [self.proof_zip(releaseId=78),self.proof_zip(runId=999),
                     self.proof_zip(candidateCommit='b'*40),b'not a zip']:
            digest=hashlib.sha256(data).hexdigest()
            with tempfile.TemporaryDirectory() as temp:
                out=Path(temp)/'proof.json'
                with self.proof_api(data), self.assertRaises(ValueError):
                    release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,digest,out)
                self.assertFalse(out.exists())
        data=self.proof_zip()
        with tempfile.TemporaryDirectory() as temp:
            out=Path(temp)/'proof.json'
            with self.proof_api(data),self.assertRaises(ValueError):
                release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,'0'*64,out)
            self.assertFalse(out.exists())

    def test_proof_archive_download_mutation_and_duplicate_or_missing_listing(self):
        data=self.proof_zip();digest=hashlib.sha256(data).hexdigest()
        with tempfile.TemporaryDirectory() as temp:
            out=Path(temp)/'proof.json'
            with self.proof_api(data),patch.object(release_gate,'download_archive',side_effect=lambda _,p:p.write_bytes(b'x'*len(data))),self.assertRaises(ValueError):
                release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,digest,out)
            self.assertFalse(out.exists())
        for count in (0,2):
            with self.subTest(count=count),tempfile.TemporaryDirectory() as temp:
                out=Path(temp)/'proof.json'
                with self.proof_api(data):
                    fetch=release_gate.api
                    def wrong_listing(path):
                        result=fetch(path)
                        if path.endswith('/artifacts?per_page=100'):
                            return dict(total_count=count,artifacts=result['artifacts']*count)
                        return result
                    with patch.object(release_gate,'api',side_effect=wrong_listing),self.assertRaises(ValueError):
                        release_gate.fetch_proof(CANDIDATE,TAG,RUN_ID,77,555,digest,out)
                self.assertFalse(out.exists())

    def test_missing_independent_upload_step_rejected(self):
        records=[dict(row,steps=[]) for row in JOBS['jobs']]
        with self.api(jobs=dict(total_count=len(records),jobs=records)),self.assertRaises(ValueError):
            release_gate.reviewed_run(CANDIDATE,TAG,RUN_ID)

    def test_no_tag_or_duplicate_draft_creation(self):
        with self.api(refs=[dict(ref='refs/tags/'+TAG,object={'sha':CANDIDATE})]),self.assertRaises(ValueError):
            release_gate.draft_target(CANDIDATE,TAG)
        with self.api(releases=[dict(tag_name=TAG,draft=True)]),self.assertRaises(ValueError):
            release_gate.draft_target(CANDIDATE,TAG)
        with self.api(refs=[dict(ref='refs/tags/'+TAG+'0')],releases=[dict(tag_name='v3.5.1.5',draft=False)]):
            release_gate.draft_target(CANDIDATE,TAG)


if __name__=='__main__':
    unittest.main()
