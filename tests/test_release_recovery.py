"""Normal failure recovery classifications from synthetic, local observed records."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
BASE=json.loads((ROOT/'baseline.json').read_text())
VERSION=f"{BASE['version']}.{BASE['revision']}"
TAG='v'+VERSION
CANDIDATE='a'*40
OLDER='v'+'.'.join(VERSION.split('.')[:-1]+[str(int(VERSION.split('.')[-1])-1)])
ASSETS=[f'RikkaHub-Mod-{VERSION}-arm64-v8a.apk','source.tar.gz','update.json','original.json','release-assets.json','SHA256SUMS']
ORIGINAL=hashlib.sha256(b'ordinary public fixture metadata').hexdigest()

def asset_set():
    return [{'name':name,'id':101+i,'size':10+i,'state':'uploaded',
             'digest':'sha256:'+(ORIGINAL if name=='original.json' else hashlib.sha256(name.encode()).hexdigest())}
            for i,name in enumerate(ASSETS)]

def observed_release(draft=True):
    return {'id':50,'tag_name':TAG,'target_commitish':CANDIDATE,
            'draft':draft,'prerelease':False,'name':f'RikkaHub Mod {VERSION}','assets':asset_set()}

def history(retained=False):
    return {'run_id':60,'release_id':50,'candidate_sha':CANDIDATE,'tag':TAG,'run_attempt':1,
            'status':'completed','conclusion':'success',
            'jobs':{'check':'success','build':'success','device':'success','draft':'success','publish':'skipped'},
            'proof_upload':'success','proof_artifact_id':70,'proof_digest':'b'*64,
            'proof_origin_run_id':60,'proof_origin_candidate_sha':CANDIDATE,
            'proof_artifact_name':'draft-release-proof-60',
            'proof_expired':False,'retained_authenticated_proof':retained}

def initial():
    return {'schema':1,'complete':True,'repository':BASE['repository'],'main_sha':CANDIDATE,
            'latest':{'id':49,'tag_name':OLDER,'draft':False,'prerelease':False},
            'target_tag_sha':None,'matching_releases':[],'history':None,'updates':None}

def draft():
    x=initial();x['matching_releases']=[observed_release()];x['history']=history();return x

def public():
    x=initial();x['matching_releases']=[observed_release(False)]
    x['latest']={'id':50,'tag_name':TAG,'draft':False,'prerelease':False}
    x['target_tag_sha']=CANDIDATE;x['history']=history(True)
    x['updates']={'state':'present','ref_sha':'c'*40,'only_original_json':True,'original_sha256':'d'*64}
    return x

class RecoveryTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.path=Path(self.tmp.name)/'observations.json'
    def classify(self,data,expected):
        self.path.write_text(json.dumps(data))
        # No network or mutation executable on PATH; no actual token.
        env={**os.environ,'PATH':'','GITHUB_TOKEN':'synthetic-unused-fixture-token'}
        r=subprocess.run([sys.executable,str(ROOT/'tools/release_recovery.py'),
                          '--snapshot',str(self.path),'--candidate',CANDIDATE,'--version',VERSION],
                         cwd=self.tmp.name,env=env,capture_output=True,text=True)
        self.assertEqual(r.returncode,0,r.stderr[-300:])
        result=json.loads(r.stdout)
        self.assertEqual(result['classification'],expected)
        self.assertFalse(result['writes_allowed'])
        self.assertFalse(result['is_release_verification'])
        self.assertNotIn('synthetic-unused-fixture-token',r.stdout+r.stderr)
        return result
    def test_confirmed_absence_still_needs_fresh_draft_authorization_and_gates(self):
        self.classify(initial(),'draft_target_recheck')
    def test_create_timeout_unknown_snapshot_does_not_infer_absence(self):
        x=initial();x['complete']=False
        self.classify(x,'unknown_snapshot')
    def test_partial_orphan_draft_blocks_duplicate_create(self):
        x=draft();x['matching_releases'][0]['assets']=asset_set()[:2]
        x['history']=None
        self.classify(x,'draft_blocked')
    def test_complete_draft_with_failed_original_run_does_not_become_reviewed(self):
        x=draft();x['history']['conclusion']='failure'
        self.classify(x,'draft_blocked')
    def test_successful_draft_observation_only_permits_existing_gate_recheck(self):
        self.classify(draft(),'draft_review_recheck')
    def test_expired_proof_blocks_draft_even_if_local_copy_claimed(self):
        x=draft();x['history']['proof_expired']=True;x['history']['retained_authenticated_proof']=True
        self.classify(x,'draft_blocked')
    def test_duplicate_or_moved_tag_or_stale_main_are_conflict(self):
        for k in ('duplicate','moved_tag','main'):
            with self.subTest(k=k):
                x=draft()
                if k=='duplicate': x['matching_releases'].append(observed_release())
                elif k=='moved_tag': x['target_tag_sha']='c'*40
                else: x['main_sha']='c'*40
                self.classify(x,'state_conflict')
    def test_already_public_latest_and_stale_mirror_needs_separate_verified_mirror_only(self):
        x=public();x['main_sha']='e'*40 # main can move after publication; never republish.
        result=self.classify(x,'public_mirror_recheck')
        self.assertTrue(result['publication_observed'])
        self.assertEqual(result['mirror_observation'],'different')
    def test_already_public_mirror_matches_observed_digest_do_not_repeat(self):
        x=public();x['updates']['original_sha256']=ORIGINAL;x['history']=None
        result=self.classify(x,'public_mirror_matches_observed')
        self.assertTrue(result['publication_observed'])
        self.assertEqual(result['mirror_observation'],'matches')
    def test_observed_missing_mirror_also_requires_separate_recheck(self):
        x=public();x['updates']={'state':'absent'}
        result=self.classify(x,'public_mirror_recheck')
        self.assertEqual(result['mirror_observation'],'absent')

    def test_public_latest_textual_tag_must_match_even_if_version_order_is_equal(self):
        x=public();x['latest']['tag_name']='v0'+TAG[1:]
        self.classify(x,'state_conflict')

    def test_public_not_latest_never_rolls_back_mirror(self):
        x=public();x['latest']={'id':51,'tag_name':'v9.9.9.9','draft':False,'prerelease':False}
        self.classify(x,'public_not_latest')
    def test_public_stale_mirror_without_retained_authenticated_history_is_blocked(self):
        x=public();x['history']['retained_authenticated_proof']=False
        self.classify(x,'public_mirror_blocked')
        x=public();x['history']=None
        self.classify(x,'public_mirror_blocked')
    def test_public_mirror_tree_unknown_or_extra_files_cannot_be_overwritten(self):
        x=public();x['updates']['only_original_json']=False
        self.classify(x,'public_mirror_unknown')
        x=public();x['updates']=None
        self.classify(x,'public_mirror_unknown')
    def test_public_exact_tag_must_resolve_to_candidate_and_be_nonprerelease(self):
        for k in ('tag','prerelease','target','missing_asset'):
            with self.subTest(k=k):
                x=public()
                if k=='tag':x['target_tag_sha']=None
                elif k=='prerelease':x['matching_releases'][0]['prerelease']=True
                elif k=='target':x['matching_releases'][0]['target_commitish']='e'*40
                else:x['matching_releases'][0]['assets'].pop()
                self.classify(x,'state_conflict')
    def test_wrong_artifact_run_binding_or_unknown_revision_never_rechecks(self):
        x=draft();x['history']['release_id']=51
        self.classify(x,'draft_blocked')
        x=draft();x['history']['proof_origin_run_id']=61
        self.classify(x,'draft_blocked')
        x=public();x['history']['proof_origin_candidate_sha']='e'*40
        self.classify(x,'public_mirror_blocked')
        x=draft();x['history']['proof_artifact_name']='ordinary-report'
        self.classify(x,'draft_blocked')
        x=initial();del x['target_tag_sha']
        self.classify(x,'unknown_snapshot')
