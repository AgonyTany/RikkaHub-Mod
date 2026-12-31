"""Resolve verification targets; signing and promotion require separate, exact manual requests."""
import json
import os
import re
import subprocess

from prepare import BASE, require


def api(path):
    return json.loads(subprocess.check_output(['gh','api',path]))


def resolve():
    ref = os.environ['GITHUB_REF']
    repository = os.environ['GITHUB_REPOSITORY']
    main = ref == 'refs/heads/main' and repository == BASE['repository']
    operation = os.environ.get('REQUESTED_OPERATION', 'verify') or 'verify'
    require(operation in {'verify', 'trial', 'draft', 'publish'}, 'unknown operation')
    privileged = operation != 'verify'
    pinned_version = f"{BASE['version']}.{BASE['revision']}"
    if privileged:
        owner = BASE['repository'].split('/')[0].lower()
        candidate = os.environ.get('GITHUB_SHA', '')
        require(repository == BASE['repository'] and
                os.environ.get('GITHUB_EVENT_NAME') == 'workflow_dispatch' and
                os.environ.get('GITHUB_ACTOR', '').lower() == owner and
                os.environ.get('GITHUB_TRIGGERING_ACTOR', '').lower() == owner and
                os.environ.get('GITHUB_RUN_ATTEMPT') == '1',
                'fresh manual owner dispatch required')
        require(re.fullmatch('[0-9a-f]{40}', candidate) and candidate == os.environ.get('EXPECTED_SHA') and
                os.environ.get('EXPECTED_VERSION') == pinned_version,
                'expected exact candidate SHA and pinned version')
        recipient = os.environ.get('TRIAL_RECIPIENT', '')
        release_id = os.environ.get('RELEASE_ID', '')
        run_id = os.environ.get('DRAFT_RUN_ID', '')
        proof_id = os.environ.get('PROOF_ARTIFACT_ID', '')
        proof_digest = os.environ.get('PROOF_DIGEST', '')
        if operation == 'publish':
            require(re.fullmatch('[1-9][0-9]{0,18}', run_id) and
                    re.fullmatch('[1-9][0-9]{0,18}', proof_id) and
                    re.fullmatch('[0-9a-f]{64}', proof_digest),
                    'publish needs the separately authorized draft run, immutable artifact ID and SHA-256')
        else:
            require(not any((run_id, proof_id, proof_digest)), 'historical draft proof inputs are publish-only')
        if operation == 'trial':
            require(ref == 'refs/heads/dev/plugins' and not release_id,
                    'trial requires development branch only')
            # The sealer also parses the recipient and validates it with age.
            require(re.fullmatch('age1[023456789acdefghjklmnpqrstuvwxyz]{58}', recipient),
                    'one native age recipient required')
        else:
            require(main and not recipient, 'formal action requires main only')
            require((operation == 'draft' and not release_id) or
                    (operation == 'publish' and re.fullmatch('[1-9][0-9]{0,18}', release_id)),
                    'publish must identify an existing reviewed draft; draft must not')
    upstream = 'repos/' + BASE['upstream']
    v, sha = BASE['version'], BASE['commit']
    if main:
        item = api(upstream + '/releases/latest')
        v = item['tag_name']
        require(not item['draft'] and not item['prerelease'] and re.fullmatch(r'\d+\.\d+\.\d+',v), 'invalid release')
        # Automatic main checks may exercise a newer upstream, but never sign or publicize it.
        require(not privileged or v == BASE['version'], 'new upstream requires a separately reviewed baseline')
        sha = api(upstream + '/commits/' + v)['sha']
        if v == BASE['version']:
            require(sha == BASE['commit'], 'upstream tag moved')
    require(re.fullmatch('[0-9a-f]{40}',sha), 'invalid commit')
    version = f"{v}.{BASE['revision']}"
    if main:
        current = api('repos/' + BASE['repository'] + '/releases/latest')['tag_name']
        require(re.fullmatch(r'v\d+\.\d+\.\d+\.\d+', current), 'unexpected current tag')
        if tuple(map(int,current[1:].split('.'))) >= tuple(map(int,version.split('.'))):
            require(not privileged, 'version is already published')
            print('Already released:',current)
            return
    code = BASE['code']*100+BASE['revision'] if v==BASE['version'] else ''
    print(operation,version,sha)
    with open(os.environ['GITHUB_OUTPUT'],'a') as f:
        print(f'v={v}\nsha={sha}\nversion={version}\ncode={code}\noperation={operation}\npublish={str(operation=="publish").lower()}',file=f)


if __name__ == '__main__':
    resolve()
