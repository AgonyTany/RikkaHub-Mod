"""Read-only formal-release preconditions. Never creates a tag, draft, or release."""
import argparse
import hashlib
import stat
import tempfile
import zipfile
from datetime import datetime, timezone
import json
import re
import subprocess
from pathlib import Path

from prepare import BASE, require


def api(path):
    return json.loads(subprocess.check_output(['gh','api','--hostname','github.com','--method','GET',path]))


def api_pages(path):
    return json.loads(subprocess.check_output(['gh','api','--hostname','github.com','--method','GET','--paginate','--slurp',path]))


def prefix():
    return 'repos/'+BASE['repository']+'/'


def current_target(candidate,tag):
    require(re.fullmatch('[0-9a-f]{40}',candidate) and
            tag==f"v{BASE['version']}.{BASE['revision']}",'wrong candidate or version')
    head=api(prefix()+'git/ref/heads/main')
    require(head.get('ref')=='refs/heads/main' and head.get('object',{}).get('sha')==candidate and
            head.get('object',{}).get('type')=='commit','stale main')
    latest=api(prefix()+'releases/latest')
    current=latest.get('tag_name','')
    require(latest.get('draft') is False and latest.get('prerelease') is False and
            re.fullmatch(r'v\d+\.\d+\.\d+\.\d+',current) and
            tuple(map(int,current[1:].split('.')))<tuple(map(int,tag[1:].split('.'))),
            'version is not newer than current publication')


def draft_target(candidate,tag):
    current_target(candidate,tag)
    refs=api(prefix()+'git/matching-refs/tags/'+tag)
    require(isinstance(refs,list) and all(x.get('ref')!='refs/tags/'+tag for x in refs),'target tag already exists')
    releases=api_pages(prefix()+'releases?per_page=100')
    require(isinstance(releases,list) and all(isinstance(p,list) for p in releases) and
            all(r.get('tag_name')!=tag for p in releases for r in p),'release or draft already exists')


def reviewed_run(candidate,tag,run_id):
    current_target(candidate,tag)
    require(type(run_id) is int and 0<run_id<10**19,'invalid draft run ID')
    run=api(prefix()+f'actions/runs/{run_id}')
    owner=BASE['repository'].split('/')[0].lower()
    require(run.get('id')==run_id and run.get('head_sha')==candidate and run.get('head_branch')=='main' and
            run.get('event')=='workflow_dispatch' and run.get('path')=='.github/workflows/release.yml' and
            run.get('run_attempt')==1 and run.get('status')=='completed' and run.get('conclusion')=='success' and
            run.get('repository',{}).get('full_name')==BASE['repository'] and
            run.get('actor',{}).get('login','').lower()==owner and
            run.get('triggering_actor',{}).get('login','').lower()==owner,
            'not the successful exact-candidate owner draft run')
    data=api(prefix()+f'actions/runs/{run_id}/attempts/1/jobs?per_page=100')
    expected={'check':'success','build':'success','device':'success','draft':'success','publish':'skipped'}
    jobs=data.get('jobs',[])
    require(data.get('total_count')==len(expected)==len(jobs) and
            {j.get('name') for j in jobs}==set(expected) and
            all(j.get('run_id')==run_id and j.get('head_sha')==candidate and
                j.get('status')=='completed' and j.get('conclusion')==expected[j['name']] for j in jobs),
            'draft run did not pass all verification and draft jobs')
    draft=next(j for j in jobs if j['name']=='draft')
    proof_steps=[s for s in draft.get('steps',[]) if s.get('name')=='Upload independent immutable draft proof']
    require(len(proof_steps)==1 and proof_steps[0].get('conclusion')=='success',
            'completed draft run did not upload independent proof')
    require(type(run['repository'].get('id')) is int and run['repository']['id']>0,'missing trusted run repository ID')
    return run


PROOF_NAME='release-readback-proof.json'
MAX_PROOF=128*1024


def download_archive(artifact_id,path):
    with path.open('xb') as output:
        result=subprocess.run(['gh','api','--hostname','github.com','--method','GET',
                               prefix()+f'actions/artifacts/{artifact_id}/zip'],stdout=output,stderr=subprocess.PIPE,
                              timeout=120,check=False)
    require(result.returncode==0,'proof artifact archive download failed')


def fetch_proof(candidate,tag,run_id,release_id,artifact_id,digest,output):
    # These identifiers come from explicit separate operator inputs, not mutable release metadata.
    require(type(release_id) is int and 0<release_id<2**63 and type(artifact_id) is int and 0<artifact_id<2**63 and
            re.fullmatch('[0-9a-f]{64}',digest), 'invalid approved draft proof identity')
    output=Path(output)
    require(output.parent.is_dir() and not output.exists() and not output.is_symlink(),'proof output must not exist')
    run=reviewed_run(candidate,tag,run_id)
    artifact_name=f'draft-release-proof-{run_id}'
    repo_id=run['repository']['id']
    def checked(a):
        require(isinstance(a,dict) and a.get('id')==artifact_id and a.get('name')==artifact_name and a.get('expired') is False and
                type(a.get('size_in_bytes')) is int and 0<a['size_in_bytes']<=MAX_PROOF and
                a.get('digest')=='sha256:'+digest, 'approved immutable artifact missing, expired or different')
        origin=a.get('workflow_run') or {}
        require(origin.get('id')==run_id and origin.get('head_sha')==candidate and origin.get('head_branch')=='main' and
                origin.get('repository_id')==repo_id==origin.get('head_repository_id'), 'artifact belongs to wrong run or candidate')
        try: expiration=datetime.fromisoformat(a.get('expires_at','').replace('Z','+00:00'))
        except (ValueError,AttributeError,TypeError): raise ValueError('invalid proof artifact expiration') from None
        require(expiration.tzinfo is not None and expiration>datetime.now(timezone.utc),'proof artifact expired')
        return {k:a[k] for k in ('id','name','size_in_bytes','digest','expired','expires_at','workflow_run')}
    def snapshot():
        listing=api(prefix()+f'actions/runs/{run_id}/artifacts?per_page=100')
        records=listing.get('artifacts',[])
        require(isinstance(records,list) and listing.get('total_count')==len(records)<=100,'incomplete proof artifact list')
        selected=[a for a in records if a.get('name')==artifact_name]
        require(len(selected)==1,'exact independent draft proof artifact required')
        first=checked(selected[0])
        require(checked(api(prefix()+f'actions/artifacts/{artifact_id}'))==first,'proof artifact metadata changed')
        return first
    before=snapshot()
    with tempfile.TemporaryDirectory(prefix='draft-proof-') as tmp:
        archive_path=Path(tmp)/'proof.zip'
        download_archive(artifact_id,archive_path)
        require(archive_path.stat().st_size==before['size_in_bytes'] and hashlib.sha256(archive_path.read_bytes()).hexdigest()==digest,
                'proof archive bytes differ from approved SHA-256')
        try:
            with zipfile.ZipFile(archive_path) as archive:
                require(archive.namelist()==[PROOF_NAME],'proof archive must contain exactly one JSON receipt')
                item=archive.getinfo(PROOF_NAME)
                require(not item.is_dir() and not stat.S_ISLNK(item.external_attr>>16) and 0<item.file_size<=MAX_PROOF,
                        'invalid proof archive entry')
                raw=archive.read(item)
        except (OSError,zipfile.BadZipFile,RuntimeError): raise ValueError('invalid proof archive') from None
        def pairs(items):
            obj={}
            for key,val in items:
                require(key not in obj,'duplicate proof field')
                obj[key]=val
            return obj
        proof=json.loads(raw.decode('utf-8'),object_pairs_hook=pairs)
        require(isinstance(proof,dict) and proof.get('proofSchema')==1 and
                proof.get('repository')==BASE['repository'] and proof.get('candidateCommit')==candidate and
                proof.get('runId')==run_id and proof.get('releaseId')==release_id and proof.get('tag')==tag and
                proof.get('version')==tag[1:], 'proof identity differs from approved run/draft')
        require(snapshot()==before,'proof artifact changed during readback')
        with output.open('xb') as f:f.write(raw)
    print('Verified independent artifact',artifact_id,'for draft',release_id,'run',run_id)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('operation',choices=['draft-target','fetch-proof','current-target'])
    parser.add_argument('--candidate',required=True)
    parser.add_argument('--tag',required=True)
    parser.add_argument('--run-id',type=int)
    parser.add_argument('--release-id',type=int)
    parser.add_argument('--proof-id',type=int)
    parser.add_argument('--proof-digest')
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    inputs=(args.run_id,args.release_id,args.proof_id,args.proof_digest,args.output)
    require((args.operation=='fetch-proof' and all(x is not None for x in inputs)) or
            (args.operation!='fetch-proof' and all(x is None for x in inputs)),'fetch-proof requires explicitly approved identifiers and output')
    if args.operation=='draft-target':
        draft_target(args.candidate,args.tag)
    elif args.operation=='fetch-proof':
        fetch_proof(args.candidate,args.tag,args.run_id,args.release_id,args.proof_id,args.proof_digest,args.output)
    else:
        current_target(args.candidate,args.tag)
    print('Release preconditions verified:',args.operation)


if __name__=='__main__':
    main()
