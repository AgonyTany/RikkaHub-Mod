import json
import re
import sys
from datetime import datetime, timezone
from pathlib import Path
from prepare import BASE, require


def manifest(v, repo, upstream, size):
    require(repo == BASE['repository'] and re.fullmatch(r'\d+\.\d+\.\d+', v), 'wrong target')
    require(upstream['tag_name'] == v and not upstream['prerelease'] and not upstream['draft'], 'wrong release')
    require(size > 0, 'empty APK')
    notes = (upstream.get('body') or '').strip() or '官方未提供本版更新说明。'
    notes = re.sub(r'https?://[^\s)]+\.apk\b', '（请使用下方修改版下载按钮）', notes, flags=re.I)
    text = f'### 官方更新 · {v}\n\n{notes}\n\n### 修改版说明\n\n' + (Path(__file__).parent.parent / 'docs/release.md').read_text().strip()
    version = f"{v}.{BASE['revision']}"
    name = f'RikkaHub-Mod-{version}-arm64-v8a.apk'
    url = f'https://github.com/{repo}/releases/download/v{version}/{name}'
    # The compatible wire field is sealed before draft creation.  It records
    # asset preparation, not GitHub's later public release published_at.
    prepared_at = datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    return dict(version=version,publishedAt=prepared_at,
                changelog=text, downloads=[dict(name=name,size=f'{size/1048576:.1f} MB',url=url)])

if __name__ == '__main__':
    v, repo = sys.argv[1:]
    apk = Path(f"RikkaHub-Mod-{v}.{BASE['revision']}-arm64-v8a.apk")
    data = manifest(v,repo,json.loads(Path('upstream.json').read_text()),apk.stat().st_size)
    Path('original.json').write_text(json.dumps(data, ensure_ascii=False))
    Path('notes.md').write_text(data['changelog'])
