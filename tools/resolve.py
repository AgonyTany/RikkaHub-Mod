import json
import os
import subprocess
from prepare import BASE, require
import re


def api(path):
    return json.loads(subprocess.check_output(['gh','api',path]))


def resolve():
    release = os.environ['GITHUB_REF'] == 'refs/heads/main' and os.environ['GITHUB_REPOSITORY'] == BASE['repository']
    upstream = 'repos/' + BASE['upstream']
    v, sha = BASE['version'], BASE['commit']
    if release:
        item = api(upstream + '/releases/latest')
        v = item['tag_name']
        require(not item['draft'] and not item['prerelease'] and re.fullmatch(r'\d+\.\d+\.\d+',v), 'invalid release')
        sha = api(upstream + '/commits/' + v)['sha']
        if v == BASE['version']:
            require(sha == BASE['commit'], 'upstream tag moved')
    require(re.fullmatch('[0-9a-f]{40}',sha), 'invalid commit')
    version = f"{v}.{BASE['revision']}"
    if release:
        current = api('repos/' + BASE['repository'] + '/releases/latest')['tag_name']
        require(re.fullmatch(r'v\d+\.\d+\.\d+\.\d+', current), 'unexpected current tag')
        if tuple(map(int,current[1:].split('.'))) >= tuple(map(int,version.split('.'))):
            print('Already released:',current)
            return
    print('Release' if release else 'Verification only',version,sha)
    with open(os.environ['GITHUB_OUTPUT'],'a') as f:
        print(f'v={v}\nsha={sha}\nversion={version}\npublish={str(release).lower()}',file=f)

if __name__ == '__main__':
    resolve()
