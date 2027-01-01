"""Read-only contracts for the local verification instructions and sealed release time."""
from datetime import datetime, timezone
from pathlib import Path
import json
import re
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
from manifest import manifest


def code_blocks(markdown):
    """Commands must be usable in a shell block, not only scattered in prose."""
    return [
        [line.strip() for line in block.splitlines() if line.strip()]
        for block in re.findall(r'^\x60\x60\x60(?:bash|sh)\n(.*?)^\x60\x60\x60$', markdown, re.M | re.S)
    ]


def workflow_scripts(workflow):
    """Read literal run blocks from our workflow without interpreting shell commands."""
    return [
        [line.strip() for line in block.splitlines() if line.strip()]
        for block in re.findall(r'^        run: \|\n((?:(?:          [^\n]*|[ \t]*)\n)+)', workflow, re.M)
    ]


def contains_sequence(block, commands):
    return any(block[i:i + len(commands)] == commands for i in range(len(block) - len(commands) + 1))


class ManualContractTest(unittest.TestCase):
    def setUp(self):
        self.readme = (ROOT / 'README.md').read_text()
        self.workflow = (ROOT / '.github/workflows/release.yml').read_text()
        self.blocks = code_blocks(self.readme)
        self.base = json.loads((ROOT / 'baseline.json').read_text())

    def test_manual_build_and_identity_gate_follow_all_current_ci_commands(self):
        scripts = workflow_scripts(self.workflow)
        build = [s for s in scripts if any('assembleGithubRelease' in c for c in s)]
        identity = [s for s in scripts if any('dump badging unsigned.apk' in c for c in s)]
        self.assertEqual(len(build), 1, 'expected exactly one normal build command block')
        self.assertEqual(len(identity), 1, 'expected exactly one APK identity command block')
        for label, expected in [('build/JVM', build[0]), ('APK identity', identity[0])]:
            with self.subTest(phase=label):
                missing = [c for c in expected if not any(c in b for b in self.blocks)]
                self.assertFalse(missing, f'local {label} instructions omit current CI commands: {missing}')
                self.assertTrue(any(contains_sequence(b, expected) for b in self.blocks),
                                f'local {label} commands must retain exact CI order')

    def test_manual_source_and_device_gate_match_fixed_baseline_and_environment(self):
        version = self.base['version']
        commit = self.base['commit']
        mod_version = f"{version}.{self.base['revision']}"
        code = self.base['code'] * 100 + self.base['revision']
        scripts = workflow_scripts(self.workflow)
        integration = [x for x in scripts if 'python3 tools/prepare.py src "$V" "$UPSTREAM_SHA"' in x]
        self.assertEqual(len(integration), 2)
        for target in ('src-upstream', 'src-device'):
            expected = [
                'set -euo pipefail',
                'python3 -m unittest discover -s tests -v 2>&1 | tee "$RUNNER_TEMP/rikka-ci-python.log"',
                f'python3 tools/prepare.py {target} {version} {commit}',
                f'python3 tools/verify.py {target} {mod_version}',
                f'python3 tools/device-backup-rules.py {target}',
                f'python3 tools/toolchain.py source {target}',
            ]
            ci = ['set -euo pipefail', expected[1],
                  'python3 tools/prepare.py src "$V" "$UPSTREAM_SHA"',
                  'python3 tools/verify.py src "$VERSION"',
                  'python3 tools/device-backup-rules.py src', 'python3 tools/toolchain.py source src']
            self.assertTrue(all(contains_sequence(block, ci) for block in integration))
            expected.insert(1, 'export RUNNER_TEMP="$(mktemp -d)"')
            self.assertTrue(any(contains_sequence(b, expected) for b in self.blocks), target)
        for c in [f'VERSION={mod_version}', f'CODE={code}', 'python3 tools/toolchain.py workflow']:
            self.assertTrue(any(c in b for b in self.blocks), c)
        device = re.findall(r'^        run: (chmod \+x gradlew && bash ../tools/device-test\.sh)$',
                            self.workflow, re.M)
        self.assertEqual(len(device), 1, 'expected one current CI device invocation')
        self.assertTrue(any(device[0] in b and 'export RUNNER_TEMP="$(mktemp -d)"' in b
                            and '(cd web-ui && pnpm install --frozen-lockfile)' in b
                            and 'python3 tools/toolchain.py resolved --device' in b
                            and 'python3 tools/toolchain.py runtime' in b for b in self.blocks),
                        'local device verification omits required invocation or scratch environment')
        self.assertTrue(any('python3 tools/toolchain.py runtime' in b
                            and 'python3 tools/verify.py src-upstream ' + mod_version in b for b in self.blocks))
        self.assertIn(':mod:plugin-runtime', self.readme)
        lock = json.loads((ROOT / 'tools/toolchain-lock.json').read_text())
        for component, pin in [('JDK', 'java'), ('Node', 'node'), ('pnpm', 'pnpm'), ('Python', 'python')]:
            self.assertIn(f"{component} {lock['runtime'][pin]}", self.readme)
        self.assertIn(lock['runner'], self.readme)
        self.assertIn(lock['build_tools'], self.readme)
        for kind, label in [('jvm', 'JVM'), ('device', 'Android')]:
            entries = json.loads((ROOT / 'tools' / f'{kind}-test-cases.json').read_text())
            self.assertIn(f"{sum(map(len, entries.values()))} 项 {label}", self.readme)

    def test_manifest_legacy_time_is_preparation_not_publication(self):
        # Different normal times: upstream publication, immutable asset preparation,
        # and eventual public release. No network or real release is involved.
        upstream_release = dict(tag_name=self.base['version'], draft=False, prerelease=False,
                                body='Synthetic upstream notes', published_at='2026-12-01T01:00:00Z')
        prepared = datetime(2026, 12, 31, 2, 0, 0, tzinfo=timezone.utc)
        later_public = {'published_at': '2027-01-02T03:00:00Z'}
        with patch('manifest.datetime') as clock:
            clock.now.return_value = prepared
            info = manifest(self.base['version'], self.base['repository'], upstream_release, 1048576)
            clock.now.assert_called_once_with(timezone.utc)
        self.assertEqual(set(info), {'version', 'publishedAt', 'changelog', 'downloads'})
        self.assertEqual(info['publishedAt'], '2026-12-31T02:00:00Z')
        self.assertNotEqual(info['publishedAt'], upstream_release['published_at'])
        self.assertNotEqual(info['publishedAt'], later_public['published_at'])
        contract = (ROOT / 'docs/release-assets.md').read_text()
        self.assertIn('**时间语义（兼容既有字段）**', contract)
        self.assertIn('`publishedAt`：草稿资产准备时间', contract)
        self.assertIn('`published_at`：实际公开发布时间', contract)
        self.assertIn('封存后不改写', contract)
        self.assertIn('备用 JSON', contract)


if __name__ == '__main__':
    unittest.main()
