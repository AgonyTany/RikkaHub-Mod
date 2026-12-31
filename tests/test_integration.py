import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'tools'))
from prepare import BASE, ROOT
from manifest import manifest
from resolve import resolve


class IntegrationTest(unittest.TestCase):
    def setUp(self):
        self.release = dict(tag_name=BASE['version'], draft=False, prerelease=False, body='官方更新')
        self.repo = BASE['repository']

    def call(self, ref, replies, **overrides):
        with tempfile.TemporaryDirectory() as tmp:
            output=Path(tmp)/'output'
            env=dict(GITHUB_OUTPUT=str(output), GITHUB_REF=ref, GITHUB_REPOSITORY=self.repo,
                     GITHUB_EVENT_NAME='push', GITHUB_SHA='a'*40,
                     GITHUB_ACTOR='AgonyTany', GITHUB_TRIGGERING_ACTOR='AgonyTany', GITHUB_RUN_ATTEMPT='1',
                     REQUESTED_OPERATION='verify', EXPECTED_SHA='', EXPECTED_VERSION='', TRIAL_RECIPIENT='', RELEASE_ID='',
                     DRAFT_RUN_ID='', PROOF_ARTIFACT_ID='', PROOF_DIGEST='')
            env.update(overrides)
            with patch.dict(os.environ, env), patch('resolve.api', side_effect=replies):
                resolve()
            return output.read_text() if output.exists() else ''

    def manual(self, ref, operation, replies=(), **overrides):
        env=dict(GITHUB_EVENT_NAME='workflow_dispatch', REQUESTED_OPERATION=operation,
                 EXPECTED_SHA='a'*40, EXPECTED_VERSION=f"{BASE['version']}.{BASE['revision']}")
        env.update(overrides)
        return self.call(ref,replies,**env)

    def newer_release(self):
        return [self.release,dict(sha=BASE['commit']),dict(tag_name='v3.5.1.5')]

    def test_no_publish_from_development(self):
        output=self.call('refs/heads/dev/plugins', [])
        self.assertIn('operation=verify',output)
        self.assertIn('publish=false', output)

    def test_no_duplicate_publish(self):
        latest = dict(tag_name=f"v{BASE['version']}.{BASE['revision']}")
        self.assertFalse(self.call('refs/heads/main', [self.release,dict(sha=BASE['commit']),latest]))
        with self.assertRaises(ValueError):
            self.manual('refs/heads/main','draft',[self.release,dict(sha=BASE['commit']),latest])

    def test_changed_tag_rejected(self):
        with self.assertRaises(ValueError):
            self.call('refs/heads/main', [self.release,dict(sha='a'*40)])

    def test_new_upstream_only_verifies(self):
        future = dict(self.release, tag_name='99.1.1')
        for event in ('push','schedule','workflow_dispatch'):
            with self.subTest(event=event):
                output=self.call('refs/heads/main',[future,dict(sha='b'*40),dict(tag_name='v3.4.1.4')],GITHUB_EVENT_NAME=event)
                self.assertIn('operation=verify',output)
                self.assertIn('publish=false',output)

    def test_manual_draft_and_publish_are_different_actions(self):
        for operation,release_id,expected in [('draft','','publish=false'),('publish','123','publish=true')]:
            with self.subTest(operation=operation):
                proof = dict(DRAFT_RUN_ID='456', PROOF_ARTIFACT_ID='789', PROOF_DIGEST='a'*64) if operation=='publish' else {}
                output=self.manual('refs/heads/main', operation, self.newer_release(), RELEASE_ID=release_id, **proof)
                self.assertIn(f'operation={operation}',output)
                self.assertIn(expected,output)
                self.assertIn(f"code={BASE['code']*100+BASE['revision']}",output)

    def test_manual_trial_only_from_development_and_recipient_is_required(self):
        recipient='age1'+'q'*58
        output=self.manual('refs/heads/dev/plugins','trial',TRIAL_RECIPIENT=recipient)
        self.assertIn('operation=trial',output)
        self.assertIn('publish=false',output)
        for ref, value in [('refs/heads/main',recipient),('refs/heads/dev/plugins',''),('refs/heads/dev/plugins','--recipient=evil')]:
            with self.subTest(ref=ref,recipient=value),self.assertRaises(ValueError):
                self.manual(ref,'trial',TRIAL_RECIPIENT=value)

    def test_privileged_dispatch_rejects_implicit_and_wrong_scope(self):
        for changes in [
            dict(GITHUB_EVENT_NAME='push'),dict(GITHUB_EVENT_NAME='schedule'),
            dict(GITHUB_ACTOR='other'),dict(GITHUB_TRIGGERING_ACTOR='other'),
            dict(GITHUB_RUN_ATTEMPT='2'),dict(GITHUB_REPOSITORY='fork/mod'),
            dict(EXPECTED_SHA='b'*40),dict(EXPECTED_SHA=''),dict(EXPECTED_VERSION='3.5.1.5'),
            dict(RELEASE_ID='123'),dict(TRIAL_RECIPIENT='age1'+'q'*58),
        ]:
            with self.subTest(changes=changes),self.assertRaises(ValueError):
                self.manual('refs/heads/main','draft',self.newer_release(),**changes)
        with self.assertRaises(ValueError):
            self.manual('refs/heads/dev/plugins','draft',self.newer_release())
        with self.assertRaises(ValueError):
            self.manual('refs/heads/main','publish',self.newer_release())
        with self.assertRaises(ValueError):
            self.manual('refs/heads/main','publish',self.newer_release(),RELEASE_ID='-123')

    def test_publish_requires_explicit_prior_run_and_proof_identity(self):
        base=dict(RELEASE_ID='123',DRAFT_RUN_ID='456',PROOF_ARTIFACT_ID='789',PROOF_DIGEST='a'*64)
        for changes in [dict(DRAFT_RUN_ID=''),dict(DRAFT_RUN_ID='-1'),dict(PROOF_ARTIFACT_ID=''),
                        dict(PROOF_ARTIFACT_ID='0'),dict(PROOF_DIGEST=''),dict(PROOF_DIGEST='x'*64)]:
            with self.subTest(changes=changes),self.assertRaises(ValueError):
                self.manual('refs/heads/main','publish',self.newer_release(),**(base|changes))
        for op,ref,extra in [('trial','refs/heads/dev/plugins',dict(TRIAL_RECIPIENT='age1'+'q'*58)),
                             ('draft','refs/heads/main',{})]:
            with self.subTest(operation=op),self.assertRaises(ValueError):
                self.manual(ref,op,self.newer_release(),**extra,DRAFT_RUN_ID='456')

    def test_manual_release_never_picks_unreviewed_newer_upstream(self):
        with self.assertRaises(ValueError):
            self.manual('refs/heads/main','draft',[dict(self.release,tag_name='99.1.1')])

    def test_separate_feeds(self):
        meta=manifest(BASE['version'],self.repo,self.release,1024)
        self.assertIn('官方更新',meta['changelog'])
        name=meta['downloads'][0]['name']
        self.assertEqual(meta['downloads'][0]['url'],f"https://github.com/{self.repo}/releases/download/v{meta['version']}/{name}")
        self.assertEqual(json.loads((ROOT/'legacy.json').read_text())['version'],'3.4.1.3')
        host=(ROOT/'modules/host/src/main/java/me/rerere/mod/UpdateChannel.kt').read_text()
        self.assertIn(self.repo+'/releases',host)

    def test_bad_metadata(self):
        for field in ('draft','prerelease'):
            with self.assertRaises(ValueError):
                manifest(BASE['version'],self.repo,dict(self.release,**{field:True}),20)
