"""Offline release-verifier regression: simulated GitHub and tool output only."""
import copy
import hashlib
import io
import json
import tarfile
import tempfile
import struct
import unittest
from unittest.mock import patch
import zipfile
from pathlib import Path
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
import release_assets as release


class FakeGitHub:
    def __init__(self,directory,identity,release_id=77,draft=True):
        self.payloads={i+1:p.read_bytes() for i,p in enumerate(sorted(directory.iterdir()))}
        self.assets=[{'id':i+1,'name':p.name,'state':'uploaded','size':p.stat().st_size,
                      'digest':'sha256:'+hashlib.sha256(p.read_bytes()).hexdigest(),'updated_at':'fixture'}
                     for i,p in enumerate(sorted(directory.iterdir()))]
        self.release={'id':release_id,'tag_name':'v'+identity['version'],'draft':draft,'prerelease':False,
                      'target_commitish':identity['candidateCommit'],'name':'RikkaHub Mod '+identity['version'],
                      'body':json.loads((directory/'original.json').read_text())['changelog'],'updated_at':'fixture'}
        self.refs=[] if draft else [{'ref':'refs/tags/v'+identity['version'],'object':{'type':'commit','sha':identity['candidateCommit']}}]
        self.others=[];self.downloads=0;self.after=None;self.tag_objects={}
    def get(self,path,paginated=False):
        if path==f"releases/{self.release['id']}": return copy.deepcopy(self.release)
        if path==f"releases/{self.release['id']}/assets?per_page=100": return copy.deepcopy(self.assets)
        if path=='releases?per_page=100': return copy.deepcopy([self.release]+self.others)
        if path.startswith('git/matching-refs/tags/'): return copy.deepcopy(self.refs)
        if path.startswith('git/tags/'): return copy.deepcopy(self.tag_objects[path.rsplit('/',1)[1]])
        raise AssertionError('Unexpected API: '+path)
    def download(self,asset_id,path,size):
        self.downloads+=1
        with path.open('xb') as out: out.write(self.payloads[asset_id])
        if self.after is not None: self.after()


class ReleaseAssetTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name);self.directory=self.root/'assets';self.directory.mkdir()
        self.expected=release.identity(f"{release.BASE['version']}.{release.BASE['revision']}",
            release.BASE['code']*100+release.BASE['revision'],release.BASE['commit'],'a'*40,1234567)
        self.apk=self.directory/release.names(self.expected)[0];self.unsigned=self.root/'unsigned.apk'
        self.proof=self.root/'release-readback-proof.json';self.wanted={'mod/host/fixture.kt':{'sha256':hashlib.sha256(b'text').hexdigest(),'size':4}}
        self.cert=self.expected['signerSha256'];self.signers='1';self.bad_version=None;self.bad_abi=False;self.unsigned_result=False;self.scheme=True
        self.make_apk(self.unsigned)
        self.make_apk(self.apk,signed=True)
        self.make_source()
        (self.directory/'update.json').write_bytes((release.ROOT/'legacy.json').read_bytes())
        version=self.expected['version'];v=version.rsplit('.',1)[0]
        notes=f'### 官方更新 · {v}\n\nFixture notes\n\n### 修改版说明\n\n'+(release.ROOT/'docs/release.md').read_text().strip()
        metadata={'version':version,'publishedAt':'2026-12-31T01:00:00Z','changelog':notes,
            'downloads':[{'name':self.apk.name,'size':f'{self.apk.stat().st_size/1048576:.1f} MB',
                         'url':f"https://github.com/{self.expected['repository']}/releases/download/v{version}/{self.apk.name}"}]}
        (self.directory/'original.json').write_bytes(release.canonical(metadata))
    def make_apk(self,path,signed=False,content=b'Same payload',duplicate=False):
        with zipfile.ZipFile(path,'w') as z:
            z.writestr('AndroidManifest.xml',b'fixture manifest')
            z.writestr('lib/arm64-v8a/libfixture.so',content)
            if duplicate: z.writestr('AndroidManifest.xml',b'other')
            if signed: z.writestr('META-INF/FIXTURE.SF',b'FAKE SIGNATURE ONLY FOR TOOL MOCK')
    def make_source(self,wrong_stamp=False,tamper=False,extra_mod=False,missing=False,symlink_escape=False,restamped=False):
        identity=copy.deepcopy(self.expected)
        if wrong_stamp: identity['candidateCommit']='b'*40
        files={'app/build.gradle.kts':f"applicationId = {json.dumps(self.expected['package'])}\nversionName = {json.dumps(self.expected['version'])}\nversionCode = {self.expected['versionCode']}\n".encode(),
               'MODIFICATIONS.md':('Example'+release.upstream_note(self.expected)).encode(),
               'mod/host/fixture.kt':b'text','app/src/Example.kt':b'original'}
        if restamped: files['app/src/Example.kt']=b'changed independently after verified draft, harmless fixture'
        if extra_mod: files['mod/host/extra.kt']=b'unknown'
        if missing: del files['mod/host/fixture.kt']
        tree={name:{'sha256':hashlib.sha256(data).hexdigest(),'size':len(data)} for name,data in files.items()}
        target='../outside' if symlink_escape else 'Example.kt'
        tree['app/src/alias.kt']={'link':target if not symlink_escape else '../../../../outside'}
        if not hasattr(self,'reference_tree'):
            reference=self.root/'independent-source';reference.mkdir()
            for name,data in files.items():
                path=reference/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
            (reference/'app/src/alias.kt').symlink_to(tree['app/src/alias.kt']['link'])
            self.reference_tree=release.source_tree(reference)
            self.assertEqual(release.source_tree_digest(tree),self.reference_tree)
        files[release.STAMP]=release.canonical({**identity,'treeSha256':release.source_tree_digest(tree)})
        if tamper: files['app/src/Example.kt']=b'altered after source stamp'
        with tarfile.open(self.directory/'source.tar.gz','w:gz') as tar:
            for name,data in files.items():
                member=tarfile.TarInfo('./'+name);member.size=len(data);tar.addfile(member,io.BytesIO(data))
            link=tarfile.TarInfo('./app/src/alias.kt');link.type=tarfile.SYMTYPE;link.linkname=tree['app/src/alias.kt']['link'];tar.addfile(link)
    def tools(self,args):
        # Exercise the production parser, not the Android crypto implementation.
        if args[0]=='aapt':
            version=self.bad_version or self.expected['version']
            abi='x86_64' if self.bad_abi else 'arm64-v8a'
            return f"package: name='{self.expected['package']}' versionCode='{self.expected['versionCode']}' versionName='{version}'\nnative-code: '{abi}'\n"
        if args[0]=='apksigner':
            if self.unsigned_result: raise ValueError('verification tool failed')
            return f'Verifies\nVerified using v2 scheme (APK Signature Scheme v2): {str(self.scheme).lower()}\nNumber of signers: {self.signers}\nSigner #1 certificate SHA-256 digest: {self.cert}\n'
        raise AssertionError(args)
    def seal(self,write_proof=True):
        result=release.validate_local(self.directory,self.expected,'aapt','apksigner',run=self.tools,unsigned=self.unsigned,
                                      create=True,wanted=self.wanted,reference_tree=self.reference_tree)
        if write_proof:
            release.readback(self.directory,self.expected,77,'aapt','apksigner',api=FakeGitHub(self.directory,self.expected),
                             run=self.tools,wanted=self.wanted,reference_tree=self.reference_tree,proof_out=self.proof)
        return result
    def verify(self,api,existing=False,draft=True,expected=None,proof=True,proof_out=None,reference_tree=True):
        dest=self.root/'download' if existing else self.directory
        if existing: dest.mkdir(exist_ok=True)
        release.readback(dest,self.expected if expected is None else expected,77,'aapt','apksigner',existing=existing,draft=draft,
                         api=api,run=self.tools,wanted=self.wanted,
                         reference_tree=self.reference_tree if reference_tree is True else reference_tree,
                         proof=self.proof if proof is True else proof,proof_out=proof_out)
        return dest
    def reject(self,func,pattern=None):
        with self.assertRaises(ValueError) as context: func()
        if pattern: self.assertIn(pattern,str(context.exception))
    def test_strict_json_and_identity(self):
        self.reject(lambda:release.strict_json(b'{"version":"old","version":"new"}'),'duplicate')
        self.reject(lambda:release.strict_json(b'{"v":NaN}'),'non-finite')
        self.reject(lambda:release.identity(self.expected['version'],1,release.BASE['commit'],'a'*40,1),'identity')
        self.reject(lambda:release.identity(self.expected['version'],self.expected['versionCode'],'b'*40,'a'*40,1),'upstream')
        self.reject(lambda:release.identity(self.expected['version'],self.expected['versionCode'],release.BASE['commit'],'a'*40,0),'run ID')
    def test_success_seal_and_complete_readback(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        self.assertEqual(6,len(list(self.directory.iterdir())))
        self.assertEqual(5,len((self.directory/release.SUMS).read_text().splitlines()))
        self.verify(api);self.assertEqual(6,api.downloads)
        self.assertEqual(self.expected['runId'],json.loads((self.directory/release.META).read_text())['runId'])
    def test_published_readback_requires_tag(self):
        self.seal();api=FakeGitHub(self.directory,self.expected,draft=False)
        self.verify(api,draft=False)
        api.refs=[];self.reject(lambda:self.verify(api,draft=False),'published tag missing')
    def test_existing_requires_trusted_run_and_downloads_only_after_success(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        expected={k:v for k,v in self.expected.items() if k!='runId'}
        self.reject(lambda:self.verify(api,existing=True,expected=expected),'historical Actions run ID required')
        out=self.verify(api,existing=True)
        self.assertEqual({p.name:p.read_bytes() for p in self.directory.iterdir()},{p.name:p.read_bytes() for p in out.iterdir()})
    def test_invalid_signature_and_identity(self):
        self.unsigned_result=True;self.reject(self.seal,'verification tool failed');self.unsigned_result=False;self.scheme=True
        self.scheme=False;self.reject(self.seal,'v2/v3');self.scheme=True
        self.cert='b'*64; self.reject(self.seal,'fingerprint');self.cert=self.expected['signerSha256']
        self.signers='2';self.reject(self.seal,'one verified signer');self.signers='1'
        self.bad_version='0.0.0.0';self.reject(self.seal,'package/version');self.bad_version=None
        self.bad_abi=True;self.reject(self.seal,'ABI')
    def test_apk_signing_payload_mismatch(self):
        self.make_apk(self.apk,signed=True,content=b'Changed payload')
        self.reject(self.seal,'payload differs')
    def test_source_archive_stamp_and_module_mismatch(self):
        for kw,reason in [({'wrong_stamp':True},'stamp mismatch'),({'tamper':True},'stamp mismatch'),
                          ({'extra_mod':True},'missing/extra'),({'missing':True},'missing/extra'),({'symlink_escape':True},'symlink escapes')]:
            with self.subTest(kw=kw):
                self.make_source(**kw);self.reject(self.seal,reason)
    def test_original_and_legacy_metadata_mismatch(self):
        path=self.directory/'update.json';old=path.read_bytes();path.write_bytes(b'{}');self.reject(self.seal,'legacy');path.write_bytes(old)
        path=self.directory/'original.json';info=json.loads(path.read_text());info['downloads'][0]['url']='https://example.invalid/other.apk';path.write_bytes(release.canonical(info))
        self.reject(self.seal,'download does not match')
    def test_local_extra_or_missing_asset_and_checksum(self):
        extra=self.directory/'extra.zip';extra.write_bytes(b'x');self.reject(self.seal,'unexpected/missing');extra.unlink()
        self.seal();api=FakeGitHub(self.directory,self.expected)
        sums=self.directory/release.SUMS;sums.write_bytes(b'forged');self.reject(lambda:self.verify(api),'manifest/checksum')
        sums.unlink();self.reject(lambda:self.verify(api),'unexpected/missing')
    def test_remote_wrong_target_state_tag_and_duplicates(self):
        self.seal()
        for key,value,message in [('draft',False,'identity/state'),('prerelease',True,'identity/state'),('target_commitish','b'*40,'target commit'),('tag_name','v0.0.0.0','identity/state')]:
            api=FakeGitHub(self.directory,self.expected);api.release[key]=value;self.reject(lambda:self.verify(api),message)
        api=FakeGitHub(self.directory,self.expected);api.others=[dict(api.release,id=78)];self.reject(lambda:self.verify(api),'ambiguous')
        api=FakeGitHub(self.directory,self.expected);api.refs=[{'ref':'refs/tags/v'+self.expected['version'],'object':{'type':'commit','sha':'b'*40}}];self.reject(lambda:self.verify(api),'wrong candidate')
    def test_existing_correct_annotated_tag(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        api.refs=[{'ref':'refs/tags/v'+self.expected['version'],'object':{'type':'tag','sha':'c'*40}}]
        api.tag_objects['c'*40]={'object':{'type':'commit','sha':self.expected['candidateCommit']}}
        self.verify(api)
    def test_remote_assets_missing_extra_duplicate_bad_digest_and_state(self):
        self.seal()
        for edit in [lambda a:a.pop(),lambda a:a.append(dict(a[0],name='extra')),lambda a:a.append(dict(a[0],id=789)),
                     lambda a:a[0].update(digest=None),lambda a:a[0].update(state='starter'),lambda a:a[0].update(size=0),lambda a:a[0].update(id=a[1]['id'])]:
            api=FakeGitHub(self.directory,self.expected);edit(api.assets);self.reject(lambda:self.verify(api))
    def test_download_mismatch_and_no_partial_existing_output(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        asset=api.assets[0];api.payloads[asset['id']]=b'x'*asset['size']
        self.reject(lambda:self.verify(api,existing=True),'remote asset bytes')
        self.assertFalse(any((self.root/'download').iterdir()))
    def test_readback_rejects_remote_races_and_notes_mismatch(self):
        self.seal();api=FakeGitHub(self.directory,self.expected);api.after=lambda:api.assets[0].update(updated_at='changed')
        self.reject(lambda:self.verify(api),'changed during readback')
        api=FakeGitHub(self.directory,self.expected);api.after=lambda:api.refs.append({'ref':'refs/tags/v'+self.expected['version'],'object':{'type':'commit','sha':self.expected['candidateCommit']}}) if not api.refs else None
        self.reject(lambda:self.verify(api),'changed during readback')
        api=FakeGitHub(self.directory,self.expected);api.release['body']='different release notes';self.reject(lambda:self.verify(api),'historical proof')
    def test_run_id_mismatch(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        self.reject(lambda:self.verify(api,expected={**self.expected,'runId':999}),'historical proof identity')

    def test_presigned_unsigned_rejected(self):
        self.make_apk(self.unsigned,signed=True)
        self.reject(self.seal,'signature metadata')

    def test_cli_transport_get_only_and_asset_id_bytes(self):
        gh=release.GitHub(self.expected['repository'])
        with patch('release_assets.command',return_value='[[{"id":1}],[{"id":2}]]') as cmd:
            self.assertEqual([{'id':1},{'id':2}],gh.get('releases?per_page=100',paginated=True))
            args=cmd.call_args.args[0]
            self.assertEqual(['gh','api','--hostname','github.com','--method','GET'],args[:6])
            self.assertIn('--paginate',args);self.assertIn('--slurp',args)
        def download(args,stdout,**kwargs):
            self.assertEqual(['gh','api','--hostname','github.com','--method','GET'],args[:6])
            self.assertEqual(f"repos/{self.expected['repository']}/releases/assets/99",args[6])
            self.assertEqual(['-H','Accept: application/octet-stream'],args[7:])
            stdout.write(b'asset bytes');return type('Result',(),{'returncode':0})()
        out=self.root/'transfer'
        with patch('release_assets.subprocess.run',side_effect=download):
            gh.download(99,out,len(b'asset bytes'))
        self.assertEqual(b'asset bytes',out.read_bytes())

    def test_unsigned_v2_v3_block_magic_rejected(self):
        original=self.unsigned.read_bytes();end=original.rfind(b'PK\x05\x06')
        central=struct.unpack_from('<I',original,end+16)[0]
        mutated=bytearray(original[:central]+b'APK Sig Block 42'+original[central:])
        struct.pack_into('<I',mutated,end+16+16,central+16)
        self.unsigned.write_bytes(mutated)
        self.reject(self.seal,'existing APK signing block')

    def replace_and_restamp_source(self):
        self.make_source(restamped=True)
        doc,sums=release.documents(self.directory,self.expected)
        (self.directory/release.META).write_bytes(doc)
        (self.directory/release.SUMS).write_bytes(sums)

    def test_self_consistent_replacement_of_previously_verified_source_rejected(self):
        self.seal()
        self.replace_and_restamp_source()
        api=FakeGitHub(self.directory,self.expected)
        self.reject(lambda:self.verify(api,existing=True),'historical proof')
        self.assertEqual(0,api.downloads)

    def test_independent_source_rejects_restamped_archive_even_with_rewritten_proof(self):
        self.seal()
        self.replace_and_restamp_source()
        api=FakeGitHub(self.directory,self.expected)
        release_snapshot,assets,_=release.snapshot(api,self.expected,77,True)
        rewritten=self.root/'untrusted-proof.json'
        rewritten.write_bytes(release.canonical(release.historical_record(self.expected,77,release_snapshot,assets,self.reference_tree)))
        self.reject(lambda:self.verify(api,existing=True,proof=rewritten),'independently assembled reference tree')
        self.assertEqual(6,api.downloads)
        self.assertFalse(any((self.root/'download').iterdir()))

    def test_historical_proof_exact_ids_notes_hash_and_six_assets(self):
        self.seal();record=json.loads(self.proof.read_bytes());api=FakeGitHub(self.directory,self.expected)
        self.assertEqual(self.expected['runId'],record['runId']);self.assertEqual(77,record['releaseId'])
        self.assertEqual(self.reference_tree,record['sourceTreeSha256']);self.assertEqual(6,len(record['assets']))
        self.assertEqual(hashlib.sha256(api.release['body'].encode()).hexdigest(),record['notesSha256'])
        api.assets[0]['id']=991
        self.reject(lambda:self.verify(api),'historical proof')
        self.assertEqual(0,api.downloads)

    def test_missing_or_changed_historical_proof_fails_before_download(self):
        self.seal();api=FakeGitHub(self.directory,self.expected)
        self.reject(lambda:self.verify(api,proof=None),'exactly one historical proof')
        self.reject(lambda:self.verify(api,reference_tree=None),'independent reference')
        original=self.proof.read_bytes()
        for key,value in [('runId',999),('releaseId',78),('candidateCommit','b'*40),('sourceTreeSha256','f'*64)]:
            altered=json.loads(original);altered[key]=value;self.proof.write_bytes(release.canonical(altered))
            self.reject(lambda:self.verify(api),'historical proof identity')
        altered=json.loads(original);altered['assets'].pop(release.SUMS);self.proof.write_bytes(release.canonical(altered))
        self.reject(lambda:self.verify(api),'historical proof')
        self.assertEqual(0,api.downloads)

    def test_initial_proof_only_written_for_successful_readback(self):
        self.seal(write_proof=False);api=FakeGitHub(self.directory,self.expected)
        api.after=lambda:api.assets[0].update(updated_at='raced')
        self.reject(lambda:self.verify(api,proof=None,proof_out=self.proof),'changed during readback')
        self.assertFalse(self.proof.exists())
        api=FakeGitHub(self.directory,self.expected,draft=False)
        self.reject(lambda:self.verify(api,draft=False,proof=None,proof_out=self.proof),'only allowed during initial draft')
        self.assertFalse(self.proof.exists())
        api=FakeGitHub(self.directory,self.expected)
        self.verify(api,proof=None,proof_out=self.proof)
        self.assertTrue(self.proof.is_file());before=self.proof.read_bytes()
        self.reject(lambda:self.verify(api,proof=None,proof_out=self.proof),'fresh file')
        self.assertEqual(before,self.proof.read_bytes())
