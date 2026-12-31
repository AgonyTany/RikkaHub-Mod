"""Seal and read back a release asset set. No operation writes to GitHub."""
import argparse
import hashlib
import json
import posixpath
import re
import stat
import subprocess
import tarfile
import tempfile
import zipfile
from datetime import datetime
from pathlib import Path, PurePosixPath
from prepare import BASE, ROOT, require, sdk_fixtures

MAX_ASSET = 512 * 1024 * 1024
MAX_SOURCE_EXPANDED = 2 * 1024 * 1024 * 1024
STAMP = 'MOD-RELEASE-SOURCE.json'
META = 'release-assets.json'
SUMS = 'SHA256SUMS'
HEX = re.compile(r'[0-9a-f]{64}')
COMMIT = re.compile(r'[0-9a-f]{40}')


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, 'duplicate JSON key')
            result[key] = value
        return result
    def invalid(_):
        raise ValueError('non-finite JSON number')
    return json.loads(raw.decode('utf-8'), object_pairs_hook=pairs, parse_constant=invalid)


def canonical(obj):
    return (json.dumps(obj, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + '\n').encode('utf-8')


def sha_stream(stream, limit=MAX_ASSET):
    digest = hashlib.sha256(); size = 0
    for data in iter(lambda: stream.read(65536), b''):
        size += len(data)
        require(size <= limit, 'asset exceeds size limit')
        digest.update(data)
    return {'sha256':digest.hexdigest(), 'size':size}


def file_hash(path, limit=MAX_ASSET):
    require(path.is_file() and not path.is_symlink(), 'expected ordinary file: '+path.name)
    with path.open('rb') as stream:
        info = sha_stream(stream, limit)
    require(info['size'] > 0, 'empty asset: '+path.name)
    return info


def names(identity):
    version = identity['version']
    return [f'RikkaHub-Mod-{version}-arm64-v8a.apk','source.tar.gz','update.json','original.json']


def identity(version, code, upstream_sha, candidate, run_id=None):
    require(version == f"{BASE['version']}.{BASE['revision']}" and code == BASE['code']*100+BASE['revision'], 'wrong pinned release identity')
    require(upstream_sha == BASE['commit'] and COMMIT.fullmatch(upstream_sha), 'wrong upstream commit')
    require(COMMIT.fullmatch(candidate), 'invalid candidate SHA')
    require(HEX.fullmatch(BASE['signer']), 'invalid configured signing fingerprint')
    result={'schema':1,'repository':BASE['repository'],'version':version,'versionCode':code,
            'upstream':BASE['upstream'],'upstreamCommit':upstream_sha,'candidateCommit':candidate,
            'package':BASE['package'],'abi':'arm64-v8a','signerSha256':BASE['signer']}
    if run_id is not None:
        require(type(run_id) is int and 0<run_id<2**63,'invalid Actions run ID');result['runId']=run_id
    return result


def checkout(identity):
    actual = subprocess.check_output(['git','-C',str(ROOT),'rev-parse','HEAD'],text=True).strip()
    require(actual == identity['candidateCommit'], 'checkout is not the requested candidate')
    status = subprocess.check_output(['git','-C',str(ROOT),'status','--porcelain','--untracked-files=no'],text=True)
    require(not status, 'candidate tracked checkout is dirty')


def inventory(directory, expected):
    require(directory.is_dir() and not directory.is_symlink(), 'invalid asset directory')
    actual = {p.name for p in directory.iterdir()}
    require(actual == set(expected), 'unexpected/missing local asset')
    for name in expected:
        require((directory/name).is_file() and not (directory/name).is_symlink(), 'asset is not regular file')


def build_fields(text, expected):
    for key, value in [('applicationId',expected['package']),('versionName',expected['version']),('versionCode',expected['versionCode'])]:
        found = re.findall(r'^\s*'+key+r'\s*=\s*([^\n]+)$',text,re.M)
        require(len(found)==1 and json.loads(found[0])==value, 'source Gradle identity mismatch: '+key)


def wanted_modules(root=ROOT):
    result = {}
    for p in (root/'modules').rglob('*'):
        relative=p.relative_to(root/'modules')
        if set(relative.parts)&{'build','.gradle'} or not p.is_file():
            continue
        result['mod/'+relative.as_posix()]=file_hash(p)
    for name, data in sdk_fixtures().items():
        result['mod/host/src/androidTest/assets/sdk/'+name]={'sha256':hashlib.sha256(data).hexdigest(),'size':len(data)}
    return result


def upstream_note(expected):
    version=expected['version'].rsplit('.',1)[0]
    return f"\nUpstream: {version} ({expected['upstreamCommit']})\n"


def source_tree_digest(entries):
    return hashlib.sha256(canonical(entries)).hexdigest()


def source_tree(directory):
    # Skip git internals without traversing them; the tar command excludes the
    # same .git names. Only bytes and relative symbolic links enter the stamp.
    entries={}
    def walk(base):
        for p in sorted(base.iterdir()):
            name=p.relative_to(directory).as_posix()
            if p.name=='.git' or name==STAMP:
                continue
            if p.is_symlink():
                entries[name]={'link':str(p.readlink())}
            elif p.is_dir():
                walk(p)
            else:
                require(p.is_file(),'unexpected source tree special file')
                with p.open('rb') as stream:
                    entries[name]=sha_stream(stream)
    walk(directory)
    return source_tree_digest(entries)


def reference_source(directory, expected):
    # This directory must be independently checked out at the pinned upstream,
    # then assembled using the trusted candidate's prepare.py. Never extract it
    # from the release asset being verified.
    require(directory.is_dir() and not directory.is_symlink(), 'source reference path missing')
    require(not (directory/STAMP).exists() and not (directory/STAMP).is_symlink(), 'reference source must be independently assembled, not a stamped release archive')
    current=subprocess.check_output(['git','-C',str(directory),'rev-parse','HEAD'],text=True).strip()
    require(current==expected['upstreamCommit'], 'wrong assembled upstream')
    build_fields((directory/'app/build.gradle.kts').read_text(),expected)
    require((directory/'MODIFICATIONS.md').read_text().endswith(upstream_note(expected)), 'source upstream note mismatch')
    wanted=wanted_modules()
    actual={p.relative_to(directory).as_posix():file_hash(p) for p in (directory/'mod').rglob('*') if p.is_file()}
    require(actual==wanted, 'assembled modules differ from candidate')
    return source_tree(directory)


def stamp_source(directory, expected):
    digest=reference_source(directory,expected)
    with (directory/STAMP).open('xb') as file:
        file.write(canonical({**expected,'treeSha256':digest}))


def normalized(name):
    require(name and '\x00' not in name and '\\' not in name and not name.startswith('/'), 'unsafe archive path')
    name=name.removeprefix('./').rstrip('/')
    parts=PurePosixPath(name).parts
    require('..' not in parts and '.git' not in parts and name==('/'.join(parts) or ''), 'unsafe/noncanonical archive path')
    return name


def source_archive(path, expected, wanted, reference_tree):
    require(isinstance(reference_tree,str) and HEX.fullmatch(reference_tree),
            'independent reference source digest required')
    important={'app/build.gradle.kts','MODIFICATIONS.md',STAMP}; found={}; tree={}; seen=set(); symlinks=set(); total=0; count=0
    with tarfile.open(path,'r|gz') as tar:
        for member in tar:
            count+=1
            require(count<=100000, 'source archive has too many entries')
            if member.name in ('.','./') and member.isdir():
                name='.'
            else:
                name=normalized(member.name)
            require(name and name not in seen, 'duplicate source archive entry');seen.add(name)
            if member.isdir():
                continue
            if member.issym():
                target=member.linkname
                require(target and not target.startswith('/') and '\\' not in target and '\x00' not in target, 'unsafe source symlink')
                resolved=posixpath.normpath(posixpath.join(posixpath.dirname(name),target))
                require(resolved!='..' and not resolved.startswith('../') and '.git' not in PurePosixPath(resolved).parts, 'source symlink escapes archive')
                symlinks.add(name);tree[name]={'link':target}
                require(not name.startswith('mod/') and name not in important, 'unexpected symlink in validated source')
                continue
            require(member.isfile() and member.size>=0, 'unexpected special source entry')
            total+=member.size
            require(total<=MAX_SOURCE_EXPANDED, 'source expanded size exceeds limit')
            stream=tar.extractfile(member);require(stream is not None,'unreadable source entry')
            with stream:
                if name in important:
                    require(member.size<=1024*1024,'source control file too large')
                    found[name]=stream.read();require(len(found[name])==member.size,'truncated source entry')
                    if name!=STAMP: tree[name]={'sha256':hashlib.sha256(found[name]).hexdigest(),'size':member.size}
                else:
                    tree[name]=sha_stream(stream,limit=MAX_ASSET)
                    require(tree[name]['size']==member.size,'truncated source archive entry')
                    if name.startswith('mod/'): found[name]=tree[name]
    require(not any(str(parent) in symlinks for name in seen for parent in PurePosixPath(name).parents), 'source traverses symlink')
    require(set(found)==set(wanted)|important, 'source archive missing/extra candidate modules')
    require(all(found[name]==entry for name,entry in wanted.items()), 'source archive module hash mismatch')
    actual_tree=source_tree_digest(tree)
    require(found[STAMP]==canonical({**expected,'treeSha256':actual_tree}), 'source candidate/version/tree stamp mismatch')
    require(actual_tree==reference_tree,'source archive differs from independently assembled reference tree')
    build_fields(found['app/build.gradle.kts'].decode('utf-8'),expected)
    require(found['MODIFICATIONS.md'].decode('utf-8').endswith(upstream_note(expected)), 'source upstream note mismatch')


def command(args):
    result=subprocess.run([str(arg) for arg in args],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=180,check=False)
    require(result.returncode==0, 'verification tool failed: '+Path(args[0]).name)
    return result.stdout.decode('utf-8')


def apk_identity(apk, expected, aapt, apksigner, run=command):
    data=run([aapt,'dump','badging',apk])
    packages=[line for line in data.splitlines() if line.startswith('package:')]
    require(len(packages)==1,'ambiguous APK package identity')
    pkg=re.match(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'(?:\s|$)",packages[0])
    require(pkg is not None and pkg.groups()==(expected['package'],str(expected['versionCode']),expected['version']), 'APK package/version mismatch')
    require([line.strip() for line in data.splitlines() if line.startswith('native-code:')]==["native-code: '"+expected['abi']+"'"], 'APK ABI mismatch')
    cert=run([apksigner,'verify','--verbose','--print-certs',apk])
    signers=re.findall(r'^Signer #(\d+) certificate SHA-256 digest:\s*([0-9a-fA-F]+)\s*$',cert,re.M)
    require(re.search(r'^Verified using v(?:2|3(?:\.1)?) scheme \([^\r\n]+\): true\s*$',cert,re.M) is not None, 'APK lacks verified v2/v3 signing scheme')
    require(re.findall(r'^Number of signers:\s*(\d+)\s*$',cert,re.M)==['1'], 'APK must contain one verified signer')
    require([(i,fp.lower()) for i,fp in signers]==[('1',expected['signerSha256'])], 'APK signing fingerprint mismatch')


# APK Signature Scheme v2/v3 blocks are outside the ZIP entry directory; only
# the well-defined META-INF JAR signature entries may change during signing.
SIGNATURE = re.compile(r'META-INF/(?:MANIFEST\.MF|[A-Z0-9_-]+\.(?:SF|RSA|DSA|EC))$',re.I)


def apk_payload(path, signed=False):
    result={}; names_seen=set(); total=0
    with zipfile.ZipFile(path) as archive:
        if not signed and archive.start_dir>=16:
            with path.open('rb') as stream:
                stream.seek(archive.start_dir-16)
                require(stream.read(16)!=b'APK Sig Block 42','unsigned input contains an existing APK signing block')
        for info in archive.infolist():
            name=normalized(info.filename)
            require(name and name not in names_seen and not stat.S_ISLNK(info.external_attr>>16), 'unsafe or duplicate APK entry')
            names_seen.add(name)
            if info.is_dir():
                continue
            total+=info.file_size
            require(total<=MAX_SOURCE_EXPANDED,'APK expanded size exceeds limit')
            if SIGNATURE.fullmatch(name):
                require(signed or name.upper()=='META-INF/MANIFEST.MF','unexpected signature metadata in unsigned input')
                continue
            with archive.open(info) as stream:
                hashed=sha_stream(stream,limit=MAX_ASSET)
            require(hashed['size']==info.file_size,'APK entry size mismatch')
            result[name]=hashed
    require('AndroidManifest.xml' in result and any(n.startswith('lib/arm64-v8a/') for n in result), 'APK required payload is missing')
    return result


def metadata(directory, expected):
    apk=directory/names(expected)[0]
    raw=(directory/'original.json').read_bytes(); info=strict_json(raw)
    require(isinstance(info,dict) and set(info)=={'version','publishedAt','changelog','downloads'},'unexpected original.json schema')
    require(info['version']==expected['version'],'update metadata version mismatch')
    dt=info['publishedAt'];require(isinstance(dt,str),'invalid metadata timestamp')
    parsed=datetime.strptime(dt,'%Y-%m-%dT%H:%M:%SZ');require(parsed.strftime('%Y-%m-%dT%H:%M:%SZ')==dt,'invalid metadata timestamp')
    change=info['changelog'];v=expected['version'].rsplit('.',1)[0]
    require(isinstance(change,str) and change.startswith(f'### 官方更新 · {v}\n\n') and change.endswith('\n\n### 修改版说明\n\n'+(ROOT/'docs/release.md').read_text().strip()),'unexpected update changelog')
    url=f"https://github.com/{expected['repository']}/releases/download/v{expected['version']}/{apk.name}"
    require(info['downloads']==[{'name':apk.name,'size':f'{apk.stat().st_size/1048576:.1f} MB','url':url}],'update download does not match APK')
    require((directory/'update.json').read_bytes()==(ROOT/'legacy.json').read_bytes(),'legacy update metadata changed')
    return info


def documents(directory, expected):
    assets={name:file_hash(directory/name) for name in names(expected)}
    manifest={**expected,'assets':assets}
    manifest_bytes=canonical(manifest)
    checks={name:data['sha256'] for name,data in assets.items()}
    checks[META]=hashlib.sha256(manifest_bytes).hexdigest()
    checksums=''.join(f'{checks[name]}  {name}\n' for name in sorted(checks)).encode('ascii')
    return manifest_bytes,checksums


def validate_local(directory, expected, aapt, apksigner, run=command, unsigned=None, create=False, wanted=None, reference_tree=None):
    require(isinstance(reference_tree,str) and HEX.fullmatch(reference_tree),
            'independent reference source digest required')
    base=names(expected);inventory(directory,base if create else base+[META,SUMS])
    for name in base: file_hash(directory/name)
    apk=directory/base[0]
    apk_identity(apk,expected,aapt,apksigner,run)
    if create:
        require(unsigned is not None,'unsigned candidate APK required')
        require(apk_payload(unsigned)==apk_payload(apk,signed=True),'signed APK payload differs from build candidate')
    else:
        apk_payload(apk,signed=True)
    source_archive(directory/'source.tar.gz',expected,wanted_modules() if wanted is None else wanted,reference_tree)
    info=metadata(directory,expected)
    doc,sums=documents(directory,expected)
    if create:
        with (directory/META).open('xb') as stream: stream.write(doc)
        with (directory/SUMS).open('xb') as stream: stream.write(sums)
    require((directory/META).read_bytes()==doc and (directory/SUMS).read_bytes()==sums,'asset manifest/checksum mismatch')
    inventory(directory,base+[META,SUMS]);return info


class GitHub:
    def __init__(self, repo): self.repo=repo
    def get(self,path,paginated=False):
        args=['gh','api','--hostname','github.com','--method','GET',f'repos/{self.repo}/{path}']
        if paginated: args.extend(['--paginate','--slurp'])
        data=strict_json(command(args).encode('utf-8'))
        if paginated:
            require(isinstance(data,list) and all(isinstance(page,list) for page in data),'invalid paginated API response')
            return [value for page in data for value in page]
        return data
    def download(self,asset_id,path,size):
        require(type(asset_id) is int and asset_id>0 and 0<size<=MAX_ASSET,'invalid remote asset')
        with path.open('xb') as out:
            process=subprocess.run(['gh','api','--hostname','github.com','--method','GET',f'repos/{self.repo}/releases/assets/{asset_id}', '-H','Accept: application/octet-stream'],
                                   stdout=out,stderr=subprocess.PIPE,timeout=180,check=False)
        require(process.returncode==0,'draft asset download failed')
        require(path.stat().st_size==size,'downloaded asset size mismatch')


def tag_state(api, expected, draft):
    tag='tags/v'+expected['version']; rows=api.get('git/matching-refs/'+tag)
    require(isinstance(rows,list),'invalid tag refs')
    exact=[entry for entry in rows if entry.get('ref')=='refs/'+tag]
    require(len(exact)<=1,'duplicate tag ref')
    if not exact:
        require(draft,'published tag missing');return None
    obj=exact[0]['object'];ref=(obj['type'],obj['sha'])
    for _ in range(5):
        require(COMMIT.fullmatch(obj['sha']),'invalid tag object SHA')
        if obj['type']=='commit':
            require(obj['sha']==expected['candidateCommit'],'tag points to wrong candidate');return ref
        require(obj['type']=='tag','unexpected tag object')
        obj=api.get('git/tags/'+obj['sha'])['object']
    raise ValueError('tag indirection too deep')


def snapshot(api, expected, release_id, draft):
    release=api.get(f'releases/{release_id}')
    version=expected['version'];tag='v'+version
    require(type(release.get('id')) is int and release['id']==release_id and release.get('tag_name')==tag and release.get('draft') is draft and release.get('prerelease') is False,'wrong release identity/state')
    require(release.get('target_commitish')==expected['candidateCommit'],'wrong release target commit')
    require(release.get('name')==f'RikkaHub Mod {version}','wrong release title')
    releases=api.get('releases?per_page=100',paginated=True)
    require([r.get('id') for r in releases if r.get('tag_name')==tag]==[release_id],'release with tag is missing/ambiguous')
    assets=api.get(f'releases/{release_id}/assets?per_page=100',paginated=True)
    wanted=set(names(expected)+[META,SUMS]);listed={};ids=set()
    for a in assets:
        n=a['name'];size=a['size'];asset_id=a['id'];digest=a.get('digest')
        require(n in wanted and n not in listed and type(asset_id) is int and asset_id>0 and asset_id not in ids,'unexpected/duplicate remote asset')
        require(a.get('state')=='uploaded' and type(size) is int and 0<size<=MAX_ASSET and isinstance(digest,str) and digest.startswith('sha256:') and HEX.fullmatch(digest[7:]),'invalid remote asset state/size/digest')
        listed[n]={'id':asset_id,'size':size,'sha256':digest[7:],'updated_at':a.get('updated_at')};ids.add(asset_id)
    require(wanted==set(listed),'remote asset set incomplete')
    # Compare release metadata, identities and all asset hashes before/after downloads;
    # ignore counters that legitimately change as people download assets.
    meta={k:release.get(k) for k in ['id','tag_name','target_commitish','draft','prerelease','name','body','updated_at']}
    return meta,listed,tag_state(api,expected,draft)


def bind_run_id(directory, expected):
    run_id=strict_json((directory/META).read_bytes()).get('runId')
    require(type(run_id) is int and 0<run_id<2**63,'invalid sealed Actions run ID')
    # A release asset is not an authority for the successful historical run.
    require(type(expected.get('runId')) is int and expected['runId']==run_id,'sealed Actions run ID differs')


def historical_record(expected, release_id, release, assets, reference_tree):
    require(type(expected.get('runId')) is int and 0<expected['runId']<2**63,'historical Actions run ID required')
    require(isinstance(release.get('body'),str),'invalid release notes')
    return {**expected,'proofSchema':1,'releaseId':release_id,'tag':'v'+expected['version'],
            'notesSha256':hashlib.sha256(release['body'].encode('utf-8')).hexdigest(),
            'sourceTreeSha256':reference_tree,
            'assets':{name:{k:asset[k] for k in ('id','size','sha256')} for name,asset in assets.items()}}


def readback(directory, expected, release_id, aapt, apksigner, *, existing=False, draft=True, api=None, run=command,
             wanted=None, reference_tree=None, proof=None, proof_out=None):
    require(type(release_id) is int and release_id>0,'invalid release ID')
    require(type(expected.get('runId')) is int and 0<expected['runId']<2**63,'historical Actions run ID required')
    require(isinstance(reference_tree,str) and HEX.fullmatch(reference_tree),'independent reference source digest required')
    require((proof is None)!=(proof_out is None),'exactly one historical proof input or initial proof output is required')
    proof_bytes=None
    if proof_out is not None:
        require(draft and not existing,'historical proof output only allowed during initial draft readback')
        require(not proof_out.exists() and not proof_out.is_symlink() and proof_out.parent.is_dir() and
                not proof_out.resolve().is_relative_to(directory.resolve()),'proof output must be a fresh file outside the six release assets')
    else:
        # The caller must obtain this file from the independently authenticated,
        # immutable historical Actions artifact; never a mutable release asset.
        file_hash(proof,limit=65536)
        require(not proof.resolve().is_relative_to(directory.resolve()),'historical proof must not come from the release asset directory')
        proof_bytes=proof.read_bytes()
        record=strict_json(proof_bytes)
        require(isinstance(record,dict) and all(record.get(k)==v for k,v in expected.items()) and
                record.get('proofSchema')==1 and type(record.get('releaseId')) is int and record['releaseId']==release_id and
                record.get('sourceTreeSha256')==reference_tree and proof_bytes==canonical(record),
                'historical proof identity or independent source digest mismatch')
    api=api if api is not None else GitHub(expected['repository'])
    if existing:
        require(directory.is_dir() and not directory.is_symlink() and not any(directory.iterdir()),'fresh empty download directory required')
    else:
        bind_run_id(directory,expected)
        validate_local(directory,expected,aapt,apksigner,run,wanted=wanted,reference_tree=reference_tree)
    first=snapshot(api,expected,release_id,draft)
    release,assets,_=first
    recorded=canonical(historical_record(expected,release_id,release,assets,reference_tree))
    if proof_bytes is not None:
        require(proof_bytes==recorded,'current release or asset identities/digests differ from historical proof')
    with tempfile.TemporaryDirectory(prefix='release-readback-') as temp:
        downloaded=Path(temp)
        for name,asset in sorted(assets.items()):
            info={'size':asset['size'],'sha256':asset['sha256']}
            if not existing:
                require(file_hash(directory/name)==info,'local asset differs from remote metadata')
            api.download(asset['id'],downloaded/name,asset['size'])
            require(file_hash(downloaded/name)==info,'remote asset bytes differ from declared digest/size')
        bind_run_id(downloaded,expected)
        metadata=validate_local(downloaded,expected,aapt,apksigner,run,wanted=wanted,reference_tree=reference_tree)
        require(release.get('body')==metadata['changelog'],'release notes differ from sealed original.json')
        require(snapshot(api,expected,release_id,draft)==first,'release/tag/assets changed during readback')
        if existing:
            require(not any(directory.iterdir()),'download directory changed during readback')
            for name in sorted(assets):
                with (directory/name).open('xb') as out,(downloaded/name).open('rb') as inp:
                    for chunk in iter(lambda:inp.read(65536),b''): out.write(chunk)
                require(file_hash(directory/name)==file_hash(downloaded/name),'local staged copy mismatch')
        else:
            require(all(file_hash(directory/name)==file_hash(downloaded/name) for name in assets),'local sealed assets changed during readback')
        require(snapshot(api,expected,release_id,draft)==first,'release/tag/assets changed after local verification')
    if proof_out is not None:
        # Only the initial successful draft readback may create this independent
        # historical anchor. No file is written on any earlier verification failure.
        with proof_out.open('xb') as stream:
            stream.write(recorded)
    print(f"Verified {'draft' if draft else 'published'} release {release_id}, candidate {expected['candidateCommit']}, six assets with independent source and historical proof")
    print(f"verified_run_id={expected['runId']}")


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation',choices=['stamp-source','prepare','verify-draft','verify-existing','verify-published'])
    parser.add_argument('--directory',required=True,type=Path);parser.add_argument('--version',required=True);parser.add_argument('--code',required=True,type=int)
    parser.add_argument('--upstream-sha',required=True);parser.add_argument('--candidate',required=True);parser.add_argument('--run-id',type=int)
    parser.add_argument('--aapt',type=Path);parser.add_argument('--apksigner',type=Path);parser.add_argument('--unsigned',type=Path);parser.add_argument('--release-id',type=int)
    parser.add_argument('--reference-source',type=Path);parser.add_argument('--proof',type=Path);parser.add_argument('--proof-out',type=Path)
    args=parser.parse_args()
    try:
        expected=identity(args.version,args.code,args.upstream_sha,args.candidate,args.run_id);checkout(expected)
        require(args.run_id is not None,'Actions run ID required from trusted historical selection')
        if args.operation=='stamp-source':
            require(not any([args.aapt,args.apksigner,args.unsigned,args.release_id,args.reference_source,args.proof,args.proof_out]),'unexpected stamp arguments');stamp_source(args.directory,expected)
        else:
            require(args.aapt is not None and args.apksigner is not None,'APK verification tools required')
            require(args.reference_source is not None,'independent reference source required')
            reference_tree=reference_source(args.reference_source,expected)
            if args.operation=='prepare':
                require(args.release_id is None and args.unsigned is not None and args.proof is None and args.proof_out is None,'prepare needs unsigned APK and no release id/proof')
                validate_local(args.directory,expected,args.aapt,args.apksigner,unsigned=args.unsigned,create=True,reference_tree=reference_tree)
                print('Sealed six verified release assets; no remote release created')
            else:
                require(args.unsigned is None,'unexpected unsigned APK argument')
                require(args.operation=='verify-draft' or args.proof_out is None,'proof output is only for initial draft readback')
                readback(args.directory,expected,args.release_id,args.aapt,args.apksigner,existing=args.operation=='verify-existing',
                         draft=args.operation!='verify-published',reference_tree=reference_tree,proof=args.proof,proof_out=args.proof_out)
    except (OSError,ValueError,KeyError,TypeError,AttributeError,RuntimeError,subprocess.SubprocessError,tarfile.TarError,zipfile.BadZipFile) as exc:
        # subprocess output can contain sensitive server details; command() already
        # substitutes a short message. Never print token, API body or raw command.
        if isinstance(exc,(KeyError,TypeError,AttributeError,subprocess.SubprocessError)):
            parser.exit(1,'release verification failed: invalid metadata or failed tool\n')
        parser.exit(1,'release verification failed: '+str(exc).splitlines()[0]+'\n')


if __name__=='__main__':
    main()
