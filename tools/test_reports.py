"""Require one successful JUnit result per declared class.method, not a count."""
from collections import Counter
import json
from pathlib import Path
import re
import sys
import subprocess
import xml.etree.ElementTree as ET

REQUIRED=json.loads(Path(__file__).with_name('jvm-test-cases.json').read_text())
MODS=('plugin-api','plugin-core','plugin-runtime','host')
REPORT_ROOTS={m:Path('mod')/m/'build/test-results/testDebugUnitTest' for m in MODS}
REPORT_ROOTS.update({
    'restore-journal':Path('app/build/test-results/testGithubDebugUnitTest'),
    'common':Path('common/build/test-results/testDebugUnitTest'),
    'speech':Path('speech/build/test-results/testDebugUnitTest'),
    'ai':Path('ai/build/test-results/testReleaseUnitTest'),
    'search':Path('search/build/test-results/testDebugUnitTest'),
    'oauth':Path('oauth/build/test-results/testDebugUnitTest'),
    'mediagen':Path('mediagen/build/test-results/testDebugUnitTest'),
})
# Only these explicitly selected upstream classes are invoked by ordinary CI;
# every mod JUnit class is included. Future additions within this scope must
# update the versioned test identity list instead of silently reducing coverage.
SOURCE_FILES=json.loads(Path(__file__).with_name('jvm-test-sources.json').read_text())
TASKS={
    'restore-journal': ':app:testGithubDebugUnitTest',
    'common': ':common:testDebugUnitTest',
    'speech': ':speech:testDebugUnitTest',
    'ai': ':ai:testReleaseUnitTest',
    'search': ':search:testDebugUnitTest',
    'oauth': ':oauth:testDebugUnitTest',
    'mediagen': ':mediagen:testDebugUnitTest',
}
TEST_MARKER=re.compile(r'^\s*@(?:org\.junit\.)?Test\b',re.M)
TEST_METHOD=re.compile(r'^\s*@(?:org\.junit\.)?Test(?:\([^\n)]*\))?\s+fun\s+(`[^`]+\u0060|\w+)\s*\(',re.M)
TEST_CLASS=re.compile(r'^(?:(?:public|internal) )?class\s+(\w+)\b',re.M)

def parameter_labels(source, path):
    """Only the explicit JUnit4 named, literal row pattern used by these suites.
    Unknown/dynamic parameter factories must receive explicit review, not disappear from the gate.
    """
    if not re.search(r'@RunWith\(Parameterized::class\)',source):
        if '@Parameterized.Parameters' in source:
            raise ValueError(f'Parameterized runner missing: {path}')
        return ()
    found=re.findall(r'@Parameterized\.Parameters\(\s*name\s*=\s*"\{0\}"\s*\)\s+fun\s+all\(\)\s*:\s*List<Array<Case>>\s*=\s*listOf\(\s*\n(.*?)^\s*\)\.map\s*\{\s*arrayOf\(it\)\s*\}',source,re.M|re.S)
    if len(found)!=1:
        raise ValueError(f'Parameterized factory is not an explicit literal list: {path}')
    labels=[]
    for line in found[0].splitlines():
        if not line.strip():
            continue
        row=re.match(r'^\s*(Case|search|scrape|speech)\("([a-z0-9/-]+)",',line)
        if not row or not line.rstrip().endswith('),'):
            raise ValueError(f'Parameterized row is not an explicit literal: {path}')
        kind,label=row.groups()
        label=label+'/'+kind if kind in ('search','scrape') else ('tts/'+label if kind=='speech' else label)
        labels.append(label)
    if not labels or len(labels)!=len(set(labels)):
        raise ValueError(f'Parameterized labels missing or duplicated: {path}')
    return labels

def source_test_ids(path):
    """Enumerate the existing JUnit4 Kotlin declarations; reject unknown shapes."""
    source=path.read_text()
    methods=list(TEST_METHOD.finditer(source))
    if len(methods)!=len(TEST_MARKER.findall(source)):
        raise ValueError(f'Unsupported test declaration: {path}')
    if not methods:
        return []
    package=re.search(r'^package\s+([\w.]+)',source,re.M)
    classes=list(TEST_CLASS.finditer(source))
    if not package or not classes:
        raise ValueError(f'Missing test class: {path}')
    result=[]
    for method in methods:
        owners=[cls for cls in classes if cls.start()<method.start()]
        if not owners:
            raise ValueError(f'Missing test owner: {path}')
        name=method.group(1).strip(chr(96))
        result.append(f'{package.group(1)}.{owners[-1].group(1)}.{name}')
    labels=parameter_labels(source,path)
    if labels and len(classes)!=1:
        raise ValueError(f"Parameterized inventory requires one owner: {path}")
    return [f'{identity}[{label}]' for identity in result for label in labels] if labels else result

def selected_commands(root):
    """One Gradle invocation per selected variant; separate invocations of the same task overwrite XML."""
    if set(SOURCE_FILES)!=set(TASKS):
        raise ValueError('selected test module/task mismatch')
    results=[]
    for module,task in TASKS.items():
        classes=[]
        for path in SOURCE_FILES[module]:
            source=(root/path).read_text()
            package=re.search(r'^package\s+([\w.]+)',source,re.M)
            owners=TEST_CLASS.findall(source)
            if not package or len(owners)!=1:
                raise ValueError(f'Expected one selected test class: {path}')
            classes.append(f'{package.group(1)}.{owners[0]}')
        if len(classes)!=len(set(classes)):
            raise ValueError(f'Duplicate Gradle class filter: {module}')
        args=['./gradlew',task]
        if module == 'ai':
            # AGP 9.0+ defaults host unit tests to only the tested build type
            # (debug). Keep AI's intentional release variant: request logging
            # is disabled there, rather than mocking Android APIs in JVM tests.
            # This supported option is scoped to this test invocation only.
            args.append('-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false')
        for classname in classes:
            args += ['--tests',classname]
        results.append(args)
    return results

def run_selected(root):
    for command in selected_commands(root):
        subprocess.run(command,cwd=root,check=True)

def validate_manifest():
    if set(REQUIRED)!=set(REPORT_ROOTS):
        raise ValueError('JVM test manifest module mismatch')
    all_ids=[]
    for module,ids in REQUIRED.items():
        if not ids or any(not isinstance(identity,str) or '.' not in identity for identity in ids):
            raise ValueError(f'Invalid JVM test manifest: {module}')
        all_ids.extend(ids)
    if len(all_ids)!=len(set(all_ids)):
        raise ValueError('Duplicate JVM test manifest identity')

def verify_source_inventory(root):
    validate_manifest()
    for module,required in REQUIRED.items():
        paths=sorted((root/'mod'/module/'src/test').rglob('*.kt')) if module in MODS else [
            root/path for path in SOURCE_FILES[module]]
        actual=Counter(identity for path in paths for identity in source_test_ids(path))
        wanted=Counter(required)
        if actual!=wanted:
            missing=list((wanted-actual).elements())
            extra=list((actual-wanted).elements())
            raise ValueError(f'{module}: JVM test source inventory differs: missing={missing}; extra={extra}')
    print(f'JVM source inventory: {sum(map(len,REQUIRED.values()))} exact identities')

def verify(root):
    validate_manifest()
    failed=False
    for module,required in REQUIRED.items():
        expected=set(required)
        counts=Counter()
        invalid=set()
        for path in sorted((root/REPORT_ROOTS[module]).glob('TEST-*.xml')):
            try:
                cases=ET.parse(path).iter('testcase')
                for case in cases:
                    classname,method=case.get('classname',''),case.get('name','')
                    identity=f'{classname}.{method}'
                    counts[identity]+=1
                    if not classname or not method or identity not in expected:
                        print('JVM FAILURE unexpected test',module,identity)
                        failed=True
                    elif any(case.find(tag) is not None for tag in ('failure','error','skipped')):
                        print('JVM FAILURE failed or skipped',module,identity)
                        invalid.add(identity)
                        failed=True
            except (ET.ParseError,OSError) as exc:
                print('JVM FAILURE unreadable report',module,type(exc).__name__)
                failed=True
        for identity in required:
            if counts[identity]!=1:
                print('JVM FAILURE required test missing/duplicated',module,identity,counts[identity])
                failed=True
            elif identity not in invalid:
                print('JVM CASE PASS',module,identity)
        if all(counts[i]==1 for i in required) and set(counts)==expected and not invalid:
            print(f'{module}: {len(required)} exact passed')
    if not failed:
        print(f'JVM PASS: {sum(map(len,REQUIRED.values()))} exact test identities')
    return failed

if __name__=='__main__':
    if len(sys.argv)==3 and sys.argv[1]=='--run-selected':
        run_selected(Path(sys.argv[2]).resolve())
    else:
        sys.exit(int(verify(Path(sys.argv[1]))))
