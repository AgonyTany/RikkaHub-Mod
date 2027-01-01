"""Verify the observed ordinary-CI toolchain without downloading or running a build.

This is a deliberately scoped lock: the Gradle distribution, current source
inputs, observed tools and the previously floating SQLite Android runtime AAR.
It is not a full Gradle transitive dependency lock or APK reproducibility claim.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import quote

ROOT=Path(__file__).resolve().parents[1]
LOCK=Path(__file__).with_name('toolchain-lock.json')
JAVA_ARCHIVE_NAME='rikka-temurin.tar.gz'
JAVA_ARCHIVE_STEP='''name: Fetch and verify the exact Temurin archive
        run: |
          set -euo pipefail
          curl --fail --location --silent --show-error "$(python3 tools/toolchain.py java-url)" --output "$RUNNER_TEMP/rikka-temurin.tar.gz"
          python3 tools/toolchain.py java-archive "$RUNNER_TEMP/rikka-temurin.tar.gz"
'''
JAVA_CACHE_FOLDER='Java_jdkfile_jdk'
SQLITE_REPOSITORY='''        exclusiveContent {
            forRepository {
                maven {
                    name = "RikkaPinnedSqlite"
                    url = uri("https://jitpack.io")
                }
            }
            filter { includeModule("com.github.rikkahub", "sqlite-android") }
        }
'''


def require(ok,message):
    if not ok:
        raise ValueError('toolchain: '+message)


def sha256(path):
    with path.open('rb') as source:
        digest=hashlib.sha256()
        for block in iter(lambda: source.read(1024*1024),b''):
            digest.update(block)
        return digest.hexdigest()


def read_lock(path=LOCK):
    lock=json.loads(path.read_text())
    require(lock['schema']==1,'unsupported lock schema')
    require(all(re.fullmatch(r'[0-9a-f]{40}',v) for v in lock['actions'].values()),'action SHA not immutable')
    java=lock['java_package']
    require(set(java)=={'release_tag','setup_version','vendor','architecture','archive_url','archive_sha256'},'invalid Java package lock')
    require(re.fullmatch(r'jdk-\d+\.\d+\.\d+(?:\.\d+)?\+\d+',java['release_tag']),'invalid published Java release tag')
    version=java['release_tag'].removeprefix('jdk-')
    require(lock['runtime']['java']==version+'-LTS','Java runtime/tag mismatch')
    require(re.fullmatch(r'\d+\.\d+\.\d+\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*',java['setup_version']),'invalid exact setup-java SemVer')
    require(java['vendor']=='Eclipse Adoptium' and java['architecture']=='x64','unexpected Java vendor or architecture')
    archive='OpenJDK'+version.split('.')[0]+'U-jdk_x64_linux_hotspot_'+version.replace('+','_')+'.tar.gz'
    expected='https://github.com/adoptium/temurin21-binaries/releases/download/'+quote(java['release_tag'],safe='')+'/'+archive
    require(java['archive_url']==expected,'Java archive URL does not match the locked Temurin release')
    hashes=list(lock['source_sha256'].values())+[lock['gradle']['distribution_sha256'],java['archive_sha256']]+[lock['sqlite'][k] for k in ('aar_sha256','pom_sha256','module_sha256')]
    require(all(re.fullmatch(r'[0-9a-f]{64}',v) for v in hashes),'invalid SHA256')
    return lock


def job_section(workflow,name):
    match=re.findall(r'(?ms)^  '+re.escape(name)+r':\n(.*?)(?=^  [A-Za-z][\w-]*:\n|\Z)',workflow)
    require(len(match)==1,f'missing or duplicate ordinary CI job {name}')
    return match[0]


def step_with_inputs(step,label):
    """Read direct fields of the step's own block-style YAML with mapping.

    Ordinary CI uses block mappings for action inputs. Do not infer inputs
    from env/run or nested fields, or accept unsupported flow/alias forms as
    though they were the locked scalar values. The first step key follows
    the dash and later step keys are indented eight spaces.
    """
    lines=step.splitlines()
    headers=[]
    for index,line in enumerate(lines):
        indent=len(line)-len(line.lstrip(' '))
        if index==0 or indent==8:
            match=re.fullmatch(r'with[ \t]*:(.*)',line if index==0 else line[8:])
            if match:
                headers.append((index,match[1]))
    require(len(headers)==1,f'{label} missing or repeated with mapping')
    start,tail=headers[0]
    require(re.fullmatch(r'(?:[ \t]+#.*|[ \t]*)',tail),f'{label} expected block-style with mapping')
    body=[]
    for line in lines[start+1:]:
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        indent=len(line)-len(line.lstrip(' '))
        if indent<=8:
            break
        body.append((indent,line[indent:]))
    require(body,f'{label} empty with mapping')
    direct=body[0][0]
    inputs={}
    current=None
    for indent,content in body:
        require(indent>=direct,f'{label} unsupported with indentation')
        if indent>direct:
            # Preserve the fact that a field has nested or continued values.
            # A required one-line version must never match just its first line.
            inputs[current].append(content)
            continue
        match=re.fullmatch(r'([A-Za-z_][\w.-]*)[ \t]*:(?:[ \t]+(.*))?',content)
        require(match,f'{label} expected direct with input key')
        current,value=match.groups()
        require(current not in inputs,f'{label} duplicate with input {current}')
        inputs[current]=[value or '']
    return inputs


def locked_input_matches(values,expected):
    # Existing pins are simple scalars. Accept plain or literal quoted values
    # and ordinary trailing YAML comments, not interpolated/multiline values.
    if len(values)!=1:
        return False
    scalar='|'.join(re.escape(value) for value in (expected,"'"+expected+"'",'"'+expected+'"'))
    return re.fullmatch(r'(?:'+scalar+r')(?:[ \t]+#.*)?[ \t]*',values[0]) is not None


def verify_workflow(workflow,lock):
    runtime=lock['runtime']
    for name in ('check','build','device'):
        job=job_section(workflow,name)
        require(re.findall(r'(?m)^    runs-on: (\S+)\s*$',job)==[lock['runner']],f'{name} runner label drifted')
        # Scope keys to individual steps. The first mapping key follows
        # the dash; subsequent mapping keys use the step indentation. A
        # nested run block or with input is not a step-level uses field.
        action_steps=[]
        steps=re.findall(r'(?ms)^      - (.*?)(?=^      - |\Z)',job)
        for step in steps:
            uses=re.findall(r'(?m)^(?:        )?uses: ([^\n]+)$',step)
            require(len(uses)<=1,f'{name} repeated uses field')
            if uses:
                action_steps.append((uses[0],step))
        actions=[ref for ref,_ in action_steps]
        require(actions and actions.count('actions/checkout@'+lock['actions']['actions/checkout'])==(1 if name=='check' else 2),f'{name} checkout drifted')
        for ref in actions:
            repo,separator,sha=ref.partition('@')
            require(separator and lock['actions'].get(repo)==sha,f'{name} unpinned or changed action: {repo}')
        if name in ('build','device'):
            # Each setup input must be on the pinned action's own step, not an unrelated line.
            package=lock['java_package']
            java_ref='actions/setup-java@'+lock['actions']['actions/setup-java']
            java_steps=[body for ref,body in action_steps if ref==java_ref]
            require(len(java_steps)==1,f'{name} missing or repeated actions/setup-java')
            java_index=steps.index(java_steps[0])
            require(java_index>0 and steps[java_index-1]==JAVA_ARCHIVE_STEP
                    and steps.count(JAVA_ARCHIVE_STEP)==1,
                    f'{name} locked Java archive verification missing or reordered')
            for action,settings in [('actions/setup-java',{'distribution':'jdkfile','java-version':package['setup_version'],
                                               'architecture':package['architecture'],'jdkFile':'${{ runner.temp }}/'+JAVA_ARCHIVE_NAME}),
                                    ('actions/setup-node',{'node-version':runtime['node']}),
                                    ('pnpm/action-setup',{'version':runtime['pnpm']})]:
                ref=action+'@'+lock['actions'][action]
                step=[body for candidate,body in action_steps if candidate==ref]
                require(len(step)==1,f'{name} missing or repeated {action}')
                inputs=step_with_inputs(step[0],f'{name} {action}')
                for key,val in settings.items():
                    require(locked_input_matches(inputs.get(key,[]),val),f'{name} {key} drifted')
            require('pnpm install --frozen-lockfile' in job,f'{name} missing web lock enforcement')
            require('python3 tools/toolchain.py source src' in job and 'python3 tools/toolchain.py runtime' in job,f'{name} source/runtime verification missing')
            require('toolchain.py resolved' in job,f'{name} runtime AAR verification missing')
        if name=='build':
            require(f'aapt="$ANDROID_HOME/build-tools/{lock["build_tools"]}/aapt"' in job,'normal aapt version drifted')


def property_value(path,key):
    require(path.is_file(),f'missing {path.name}: {path.parent.name}')
    values=re.findall(r'(?m)^'+re.escape(key)+r'\s*=\s*([^\r\n]+)$',path.read_text())
    require(len(values)==1,f'missing or duplicate property {key} in {path.name}')
    return values[0].strip()


def verify_source(src,lock):
    for name,value in lock['source_sha256'].items():
        path=src/name
        require(path.is_file() and sha256(path)==value,f'locked source input changed: {name}')
    wrapper=src/'gradle/wrapper/gradle-wrapper.properties'
    require(property_value(wrapper,'distributionUrl')==lock['gradle']['url'],'Gradle distribution URL drifted')
    require(property_value(wrapper,'distributionSha256Sum')==lock['gradle']['distribution_sha256'],'Gradle distribution checksum drifted')
    catalog=(src/'gradle/libs.versions.toml').read_text()
    require(re.findall(r'(?m)^sqlite-android = "([^"\r\n]+)"$',catalog)==[lock['sqlite']['version']],'SQLite coordinate drifted')
    require(SQLITE_REPOSITORY in (src/'settings.gradle.kts').read_text(),'pinned SQLite repository constraint missing')


def verify_versions(actual,lock):
    expected=lock['runtime']
    for key in ('python','pnpm'):
        require(actual.get(key)==expected[key],f'{key} version mismatch: {actual.get(key)}')
    require(actual.get('node')=='v'+expected['node'],f'node version mismatch: {actual.get("node")}')
    require(actual.get('java')==expected['java'],f'java version mismatch: {actual.get("java")}')
    require(actual.get('java_vendor')==lock['java_package']['vendor'],f'java vendor mismatch: {actual.get("java_vendor")}')


def verify_java_archive(path,cache,lock):
    package=lock['java_package']
    require(path.is_file() and not path.is_symlink(),'locked JDK archive missing or invalid')
    require(sha256(path)==package['archive_sha256'],'JDK archive checksum mismatch')
    # The pinned jdkfile installer checks its toolcache before unpacking the provided
    # archive. Require its separate local-file cache to be empty (do not delete it).
    local=cache/JAVA_CACHE_FOLDER
    require(not local.is_symlink() and (not local.exists() or (local.is_dir() and not any(local.iterdir()))),
            'pre-existing local-file JDK cache prevents verified archive installation')
    print('TOOLCHAIN verified JDK archive',package['archive_sha256'])


def verify_java_home(actual,environment,cache,lock):
    package=lock['java_package']
    expected=cache/JAVA_CACHE_FOLDER/package['setup_version'].replace('+','-')/package['architecture']
    require(bool(actual) and bool(environment) and expected.is_dir()
            and Path(actual).resolve()==Path(environment).resolve()==expected.resolve(),
            'Java home does not match the verified local-file JDK installation')


def runner_tool_cache():
    value=os.environ.get('RUNNER_TOOL_CACHE')
    require(bool(value) and Path(value).is_absolute() and Path(value).is_dir(),'RUNNER_TOOL_CACHE is not available')
    return Path(value)


def verify_sdk(sdk,lock):
    for name,revision in lock['sdk'].items():
        actual=property_value(sdk/name/'source.properties','Pkg.Revision')
        require(actual==revision,f'SDK {name}: expected {revision}, observed {actual}')
    require((sdk/'build-tools'/lock['build_tools']/'aapt').is_file(),'pinned aapt missing')


def verify_sqlite_cache(gradle_home,lock):
    sqlite=lock['sqlite']
    root=gradle_home/'caches/modules-2/files-2.1'/sqlite['group']/sqlite['module']/sqlite['version']
    # Gradle may cache different metadata forms. Require the runtime AAR used by
    # the normal app build; verify every matching copy rather than choosing one.
    for suffix in ('aar','pom','module'):
        files=sorted(root.glob(f'*/{sqlite["module"]}-{sqlite["version"]}.{suffix}'))
        require(suffix!='aar' or files,'no pinned SQLite AAR in actual Gradle cache')
        for file in files:
            require(sha256(file)==sqlite[suffix+'_sha256'],f'SQLite {suffix} bytes diverged from observed published artifact')
        if files:
            print(f'TOOLCHAIN sqlite {suffix} {sqlite[suffix+"_sha256"]} copies={len(files)}')


def _command(*args):
    result=subprocess.run(args,check=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    return result.stdout.strip()


def actual_versions():
    java=_command('java','-XshowSettings:properties','-version')
    def prop(name):
        match=re.findall(r'(?m)^\s*'+re.escape(name)+r'\s*=\s*([^\r\n]+)$',java)
        require(len(match)==1,f'cannot read real Java property {name}')
        return match[0].strip()
    return {'python':'.'.join(map(str,sys.version_info[:3])),'java':prop('java.runtime.version'),
            'java_vendor':prop('java.vendor'),'java_home':prop('java.home'),
            'node':_command('node','--version'),'pnpm':_command('pnpm','--version')}


def sdk_root():
    root=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    require(bool(root),'ANDROID_HOME is not set')
    return Path(root)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    subs=parser.add_subparsers(dest='command',required=True)
    subs.add_parser('workflow');source=subs.add_parser('source');source.add_argument('directory',type=Path)
    subs.add_parser('runtime');resolved=subs.add_parser('resolved');resolved.add_argument('--device',action='store_true')
    subs.add_parser('java-url');archive=subs.add_parser('java-archive');archive.add_argument('path',type=Path)
    args=parser.parse_args();lock=read_lock()
    if args.command=='java-url':
        print(lock['java_package']['archive_url']);return
    elif args.command=='java-archive':
        verify_java_archive(args.path,runner_tool_cache(),lock)
    elif args.command=='workflow':
        verify_workflow((ROOT/'.github/workflows/release.yml').read_text(),lock)
    elif args.command=='source':
        verify_source(args.directory,lock)
    elif args.command=='runtime':
        versions=actual_versions();verify_versions(versions,lock)
        verify_java_home(versions['java_home'],os.environ.get('JAVA_HOME'),runner_tool_cache(),lock)
        verify_sdk(sdk_root(),lock)
        print('TOOLCHAIN observed runtime',json.dumps(versions,sort_keys=True))
        print('TOOLCHAIN observed SDK',json.dumps(lock['sdk'],sort_keys=True))
    else:
        home=Path(os.environ.get('GRADLE_USER_HOME') or str(Path.home()/'.gradle'))
        verify_sqlite_cache(home,lock)
        if args.device:
            # Emulator and system-image revisions are not known from the historical
            # CI logs. Record actual package revisions after normal install, without
            # inventing pins or replacing the device regression/visual gates.
            sdk=sdk_root();verify_sdk(sdk,lock)
            for name in ('emulator','system-images/android-34/google_apis/x86_64'):
                print(f'TOOLCHAIN device-revision {name} {property_value(sdk/name/"source.properties","Pkg.Revision")}')
    print('TOOLCHAIN verified',args.command)


if __name__=='__main__':main()
