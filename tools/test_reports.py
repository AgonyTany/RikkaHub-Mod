"""Require one successful JUnit result per declared class.method, not a count."""
from collections import Counter
import hashlib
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
    'ui':Path('ui/build/test-results/testDebugUnitTest'),
    'terminal':Path('terminal/build/test-results/testDebugUnitTest'),
    'document':Path('document/build/test-results/testDebugUnitTest'),
    'workspace':Path('workspace/build/test-results/testDebugUnitTest'),
})
# Only these explicitly selected upstream classes are invoked by ordinary CI;
# every mod JUnit class is included. Future additions within this scope must
# update the versioned test identity list instead of silently reducing coverage.
SOURCE_FILES=json.loads(Path(__file__).with_name('jvm-test-sources.json').read_text())
# Exact reviewed mixed Kotlin methods and bounded terminal Java declarations.
REVIEWED=json.loads(Path(__file__).with_name('jvm-test-methods.json').read_text())
TASKS={
    'restore-journal': ':app:testGithubDebugUnitTest',
    'common': ':common:testDebugUnitTest',
    'speech': ':speech:testDebugUnitTest',
    'ai': ':ai:testReleaseUnitTest',
    'search': ':search:testDebugUnitTest',
    'oauth': ':oauth:testDebugUnitTest',
    'mediagen': ':mediagen:testDebugUnitTest',
    'ui': ':ui:testDebugUnitTest',
    'terminal': ':terminal:testDebugUnitTest',
    'document': ':document:testDebugUnitTest',
    'workspace': ':workspace:testDebugUnitTest',
}
TEST_MARKER=re.compile(r'^\s*@(?:org\.junit\.)?Test\b',re.M)
# Ordinary upstream migration tests mark legacy types with the exact literal deprecation annotation.
# Other annotation shapes must still be explicitly reviewed; the marker count remains exact.
TEST_METHOD=re.compile(r'^\s*@(?:org\.junit\.)?Test(?:\([^\n)]*\))?\s+(?:@Suppress\("DEPRECATION"\)\s+)?fun\s+(`[^`]+\u0060|\w+)\s*\(',re.M)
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

# This is deliberately not a general Java parser or arbitrary Java module selector.
# Only hashed, explicitly reviewed terminal sources are admitted. Lexical blanking
# keeps comment/string text from turning into a declaration or a brace.
JAVA_LITERAL=re.compile(r"""//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'""",re.S)
JAVA_OWNER=re.compile(r'(?m)^public\s+class\s+([A-Za-z_]\w*)(?:\s+extends\s+(TestCase|TerminalTestCase))?\s*\{')
JAVA_TEST3=re.compile(r'(?m)^[ \t]*public\s+void\s+((?:test|disabledTest)[A-Za-z_]\w*)\s*\(\s*\)\s*(?:throws\s+[\w., \t]+\s*)?\{')
JAVA_POSSIBLE3=re.compile(r'(?m)^[ \t]*(?:(?:public|protected|private|static|final|synchronized)\s+)*[\w.$]+\s+((?:test|disabledTest)[A-Za-z_]\w*)\s*\(')
JAVA_TEST4=re.compile(r'(?m)^[ \t]*@(?:org\.junit\.)?Test(?:\(\s*timeout\s*=\s*\d+\s*\))?\s+public\s+void\s+([A-Za-z_]\w*)\s*\(\s*\)\s*(?:throws\s+[\w., \t]+\s*)?\{')
JAVA_MARKER4=re.compile(r'(?m)^[ \t]*@(?:org\.junit\.)?Test\b')

def java_test_declarations(path):
    """Recognize reviewed JUnit3 public test methods and ordinary JUnit4 methods."""
    clean=JAVA_LITERAL.sub(lambda m: ''.join('\n' if c=='\n' else ' ' for c in m[0]),path.read_text())
    package=re.findall(r'(?m)^package\s+([\w.]+)\s*;',clean)
    owners=list(JAVA_OWNER.finditer(clean))
    if package!=['com.termux.terminal'] or len(owners)!=1 or owners[0].group(1)!=path.stem:
        raise ValueError(f'Unsupported reviewed Java class: {path}')
    owner,base=owners[0].groups()
    if re.search(r'@(?:org\.junit\.)?(?:Ignore|RunWith|Disabled|Parameterized)\b',clean):
        raise ValueError(f'Unsupported Java runner/disabled annotation: {path}')
    def in_owner(match):
        prefix=clean[:match.start()]
        return prefix.count('{')-prefix.count('}')==1
    if base:
        if base=='TestCase' and not re.search(r'(?m)^import\s+junit\.framework\.TestCase\s*;',clean):
            raise ValueError(f'JUnit3 import not recognized: {path}')
        possible=[m.group(1) for m in JAVA_POSSIBLE3.finditer(clean) if in_owner(m)]
        found=[m.group(1) for m in JAVA_TEST3.finditer(clean) if in_owner(m)]
        if Counter(possible)!=Counter(found) or JAVA_MARKER4.search(clean):
            raise ValueError(f'Unsupported JUnit3 test declaration: {path}')
        active=[name for name in found if name.startswith('test')]
        disabled=[name for name in found if name.startswith('disabledTest')]
    else:
        if not re.search(r'(?m)^import\s+org\.junit\.Test\s*;',clean):
            raise ValueError(f'JUnit4 import not recognized: {path}')
        markers=list(JAVA_MARKER4.finditer(clean))
        active=[m.group(1) for m in JAVA_TEST4.finditer(clean) if in_owner(m)]
        disabled=[]
        if len(active)!=len(markers) or not all(in_owner(m) for m in markers):
            raise ValueError(f'Unsupported JUnit4 test declaration: {path}')
    if not active or len(active+disabled)!=len(set(active+disabled)):
        raise ValueError(f'Empty or duplicate reviewed Java test declaration: {path}')
    identity=lambda name: f'{package[0]}.{owner}.{name}'
    return [identity(name) for name in active],[identity(name) for name in disabled]

JAVA_HELPER='terminal/src/test/java/com/termux/terminal/TerminalTestCase.java'

def validate_reviewed_registry(root):
    """Reject dangling/duplicate/unknown review records before selecting any task."""
    if set(REVIEWED)!= {'sources','java_helpers'} or not all(isinstance(v,dict) for v in REVIEWED.values()):
        raise ValueError('Invalid reviewed test selection registry')
    sources=REVIEWED['sources']
    owners={}
    for module,paths in SOURCE_FILES.items():
        for raw in paths:
            if not isinstance(raw,str):
                raise ValueError(f'Invalid selected source path: {raw}')
            path=Path(raw)
            source=root/path
            if (raw in owners or path.is_absolute() or '..' in path.parts
                    or path.as_posix()!=raw or path.suffix not in ('.kt','.java')
                    or not source.is_file() or source.is_symlink()
                    or not source.resolve().is_relative_to(root.resolve())):
                raise ValueError(f'Duplicate or invalid selected source: {raw}')
            owners[raw]=module
            if path.suffix=='.java' and raw not in sources:
                raise ValueError(f'Unreviewed selected Java source: {raw}')
    if not set(sources)<=set(owners):
        raise ValueError('Reviewed test source not bound to selection')
    helpers=REVIEWED['java_helpers']
    if not set(helpers)<= {JAVA_HELPER} or set(helpers)&set(owners):
        raise ValueError('Invalid reviewed Java helper')
    for raw,expected in helpers.items():
        path=root/raw
        if not path.is_file() or path.is_symlink() or hashlib.sha256(path.read_bytes()).hexdigest()!=expected:
            raise ValueError('Reviewed Java helper bytes changed')
    for raw,rec in sources.items():
        if not isinstance(rec,dict) or rec.get('module')!=owners[raw]:
            raise ValueError(f'Wrong reviewed test module: {raw}')

def reviewed_selection(root,raw,module):
    rec=REVIEWED['sources'][raw]
    path=root/raw
    keys={'module','owner','language','source_sha256','selected','held','disabled'}
    if set(rec)!=keys or rec['module']!=module or not isinstance(rec['owner'],str):
        raise ValueError(f'Invalid reviewed selection: {raw}')
    owner=rec['owner']
    if not re.fullmatch(r'[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+',owner) or owner.rsplit('.',1)[-1]!=path.stem:
        raise ValueError(f'Invalid reviewed owner: {raw}')
    if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(root.resolve()):
        raise ValueError(f'Invalid reviewed source path: {raw}')
    if hashlib.sha256(path.read_bytes()).hexdigest()!=rec['source_sha256']:
        raise ValueError(f'Reviewed test source bytes changed: {raw}')
    selected,held,disabled=(rec[k] for k in ('selected','held','disabled'))
    if not all(isinstance(v,list) for v in (selected,held,disabled)) or not selected:
        raise ValueError(f'Invalid reviewed test selection lists: {raw}')
    combined=selected+held+disabled
    if any(not isinstance(i,str) or not i.startswith(owner+'.') for i in combined) or len(set(combined))!=len(combined):
        raise ValueError(f'Reviewed identities overlap or retarget: {raw}')
    # Gradle uses "*" as a wildcard. Only literal reviewed method names, including
    # ordinary Kotlin backtick words/spaces/hyphens/commas, are accepted.
    if any(not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_ ,-]*',i[len(owner)+1:]) for i in selected):
        raise ValueError(f'Invalid exact reviewed method filter: {raw}')
    if rec['language']=='java':
        if module!='terminal' or not Path(raw).is_relative_to('terminal/src/test/java/com/termux/terminal') or path.suffix!='.java':
            raise ValueError(f'Unsupported Java source scope: {raw}')
        if re.search(r'(?m)^public\s+class\s+\w+\s+extends\s+TerminalTestCase\b',path.read_text()) and JAVA_HELPER not in REVIEWED['java_helpers']:
            raise ValueError('Missing reviewed Java base helper')
        actual,actual_disabled=java_test_declarations(path)
    elif rec['language']=='kotlin':
        prefix={'restore-journal':'app/src/test/java','ai':'ai/src/test/java',
                'ui':'ui/src/test/java','workspace':'workspace/src/test/java'}.get(module)
        if not prefix or not Path(raw).is_relative_to(prefix) or path.suffix!='.kt' or not held or disabled:
            raise ValueError(f'Unsupported mixed Kotlin source scope: {raw}')
        actual=source_test_ids(path)
        actual_disabled=[]
    else:
        raise ValueError(f'Unsupported reviewed test language: {raw}')
    if Counter(actual)!=Counter(selected+held) or Counter(actual_disabled)!=Counter(disabled):
        raise ValueError(f'Reviewed source declarations differ: {raw}')
    if not set(selected)<=set(REQUIRED[module]) or (set(held+disabled)&set(REQUIRED[module])):
        raise ValueError(f'Reviewed manifest partition differs: {raw}')
    return selected,selected  # exact FQCN.method filters; never the whole class

def selected_commands(root):
    """One Gradle invocation per selected variant; separate invocations of the same task overwrite XML."""
    if set(SOURCE_FILES)!=set(TASKS):
        raise ValueError('selected test module/task mismatch')
    validate_manifest()
    validate_reviewed_registry(root)
    results=[]
    for module,task in TASKS.items():
        filters=[]
        selected_owners=set()
        actual=Counter()
        for path in SOURCE_FILES[module]:
            if path in REVIEWED['sources']:
                identities,exact=reviewed_selection(root,path,module)
                actual.update(identities)
                owner=REVIEWED['sources'][path]['owner']
                if owner in selected_owners:
                    raise ValueError(f'Duplicate Gradle test owner: {module} {owner}')
                selected_owners.add(owner)
                filters.extend(exact)
                continue
            source=(root/path).read_text()
            package=re.search(r'^package\s+([\w.]+)',source,re.M)
            owners=TEST_CLASS.findall(source)
            if not package or len(owners)!=1:
                raise ValueError(f'Expected one selected test class: {path}')
            owner=f'{package.group(1)}.{owners[0]}'
            if owner in selected_owners:
                raise ValueError(f'Duplicate Gradle test owner: {module} {owner}')
            selected_owners.add(owner)
            actual.update(source_test_ids(root/path))
            filters.append(owner)
        # Validate the exact module inventory at this command entry point, not
        # just in the earlier source-verification job. Missing mixed review
        # records must never silently turn a selected subset into a class filter.
        wanted=Counter(REQUIRED[module])
        if actual!=wanted:
            missing=list((wanted-actual).elements())
            extra=list((actual-wanted).elements())
            raise ValueError(f'{module}: selected JVM test source inventory differs: missing={missing}; extra={extra}')
        if len(filters)!=len(set(filters)):
            raise ValueError(f'Duplicate Gradle filter: {module}')
        args=['./gradlew',task]
        if module == 'ai':
            # AGP 9.0+ defaults host unit tests to only the tested build type
            # (debug). Keep AI's intentional release variant: request logging
            # is disabled there, rather than mocking Android APIs in JVM tests.
            # This supported option is scoped to this test invocation only.
            args.append('-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false')
        for selector in filters:
            args += ['--tests',selector]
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
    validate_reviewed_registry(root)
    for module,required in REQUIRED.items():
        paths=sorted((root/'mod'/module/'src/test').rglob('*.kt')) if module in MODS else [
            root/path for path in SOURCE_FILES[module]]
        actual=Counter()
        for path in paths:
            raw=path.relative_to(root).as_posix()
            if raw in REVIEWED['sources']:
                selected,_=reviewed_selection(root,raw,module)
                actual.update(selected)
            else:
                actual.update(source_test_ids(path))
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
