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

    def call(self, ref, replies):
        with tempfile.TemporaryDirectory() as tmp:
            output=Path(tmp)/'output'
            with patch.dict(os.environ, GITHUB_OUTPUT=str(output), GITHUB_REF=ref, GITHUB_REPOSITORY=self.repo), patch('resolve.api', side_effect=replies):
                resolve()
            return output.read_text() if output.exists() else ''

    def test_no_publish_from_development(self):
        self.assertIn('publish=false', self.call('refs/heads/dev/plugins', []))

    def test_no_duplicate_publish(self):
        latest = dict(tag_name=f"v{BASE['version']}.{BASE['revision']}")
        self.assertFalse(self.call('refs/heads/main', [self.release,dict(sha=BASE['commit']),latest]))

    def test_changed_tag_rejected(self):
        with self.assertRaises(ValueError):
            self.call('refs/heads/main', [self.release,dict(sha='a'*40)])

    def test_new_release(self):
        future = dict(self.release, tag_name='99.1.1')
        self.assertIn('publish=true', self.call('refs/heads/main',[future,dict(sha='b'*40),dict(tag_name='v3.4.1.4')]))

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
