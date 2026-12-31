"""Compose an isolated checkout. Never edit the user's existing installation."""
import json
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASE = json.loads((ROOT / 'baseline.json').read_text())


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sdk_fixtures():
    """Build the public SDK inputs before patching; never include them in main assets."""
    from plugin_sdk import pack
    sources = {
        'basic-tool.zip': ROOT / 'sdk/templates/basic-tool',
        'text-count.zip': ROOT / 'sdk/examples/text-count',
        'text-format.zip': ROOT / 'sdk/examples/text-format',
    }
    with tempfile.TemporaryDirectory(prefix='rikka-sdk-') as tmp:
        result = {}
        for name, source in sources.items():
            archive = Path(tmp) / name
            pack(source, archive)
            result[name] = archive.read_bytes()
        return result


def compose(target, version, expected):
    target = Path(target).resolve()
    def git(*args):
        return subprocess.check_output(['git', '-C', str(target), *args], text=True).strip()
    require(re.fullmatch(r'\d+\.\d+\.\d+', version), 'invalid upstream version')
    require(git('rev-parse', '--show-toplevel') == str(target), 'not checkout root')
    require(git('rev-parse', 'HEAD') == expected, 'unexpected commit')
    require(not git('status', '--porcelain', '--ignored'), 'checkout is not clean')
    require(not (target / 'mod').exists(), 'module path collision')
    gradle = target / 'app/build.gradle.kts'
    text = gradle.read_text()
    def field(key):
        values = re.findall(r'^\s*' + key + r'\s*=\s*([^\n]+)$', text, flags=re.M)
        require(len(values) == 1, 'ambiguous ' + key)
        return json.loads(values[0])
    code = field('versionCode')
    require(field('applicationId') == BASE['package'], 'unexpected application ID')
    require(field('versionName') == version, 'tag mismatch')
    require(isinstance(code, int) and 0 < code <= 21000000 - 1, 'invalid versionCode')
    require((version == BASE['version'] and code == BASE['code']) or
            (tuple(map(int,version.split('.'))) > tuple(map(int,BASE['version'].split('.'))) and code > BASE['code']), 'non-monotonic upstream')
    rev = BASE['revision']
    require(0 < rev < 100, 'bad revision')
    patches = sorted((ROOT / 'patches').glob('*.patch'))
    require({'10-build.patch','20-chatgpt.patch','30-telemetry.patch','40-updates.patch','50-isolation.patch','60-chat-extensions.patch','70-manager.patch','80-quick-panel.patch','90-inline.patch','95-dispatch.patch','100-backup.patch','110-recovery.patch','120-display-fit.patch'}.issubset({p.name for p in patches}), 'missing patch set')
    # One git-apply operation: conflicts reject the whole set, no partial application.
    git('apply', '--check', '--whitespace=error', *map(str, patches))
    fixtures = sdk_fixtures()
    git('apply', '--whitespace=error', *map(str, patches))
    new = gradle.read_text()
    for key, value in [('versionName',json.dumps(f'{version}.{rev}')),('versionCode',str(code*100+rev))]:
        new, n = re.subn(r'(?m)^([ \t]*'+key+r'\s*=\s*)[^\n]+$',lambda m:m[1]+value,new)
        require(n == 1, 'missing version field')
    gradle.write_text(new)
    shutil.copytree(ROOT / 'modules', target / 'mod', ignore=shutil.ignore_patterns('build','.gradle'))
    sdk_assets = target / 'mod/host/src/androidTest/assets/sdk'
    sdk_assets.mkdir(parents=True, exist_ok=False)
    for name, data in fixtures.items():
        with (sdk_assets / name).open('xb') as output:
            output.write(data)
    (target/'MODIFICATIONS.md').write_text((ROOT/'docs/changes.md').read_text()+f'\nUpstream: {version} ({expected})\n')
    git('diff','--check')
    print(f'{version}.{rev} versionCode={code*100+rev} patches={len(patches)}')

if __name__ == '__main__':
    compose(*sys.argv[1:])
