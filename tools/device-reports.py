"""Require actual successful results for the full original device suite and UI adaptation gates."""
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET
import sys
import json

DISPLAY_CLASS = 'me.rerere.rikkahub.ui.pages.setting.DisplayFontUiTest'
REPORT_ROOTS = {
    'plugin-runtime': Path('mod/plugin-runtime/build/outputs/androidTest-results/connected'),
    'host': Path('mod/host/build/outputs/androidTest-results/connected'),
    'app': Path('app/build/outputs/androidTest-results/connected'),
    'speech': Path('speech/build/outputs/androidTest-results/connected'),
}
def load_manifest(path):
    raw=json.loads(path.read_text())
    if set(raw)!=set(REPORT_ROOTS):
        raise ValueError('Device test manifest module mismatch')
    all_ids=[]
    for module,ids in raw.items():
        if not isinstance(ids,list) or not ids or any(not isinstance(i,str) or '.' not in i for i in ids):
            raise ValueError(f'Invalid device test manifest: {module}')
        all_ids.extend(ids)
    if len(all_ids)!=len(set(all_ids)):
        raise ValueError('Duplicate device test manifest identity')
    return {module:set(ids) for module,ids in raw.items()}

REQUIRED = load_manifest(Path(__file__).with_name('device-test-cases.json'))
SOURCE_FILES=json.loads(Path(__file__).with_name('device-test-sources.json').read_text())

def verify_source_inventory(root):
    from test_reports import source_test_ids
    if set(REQUIRED)!=set(REPORT_ROOTS) or set(SOURCE_FILES)!={'app','speech'}:
        raise ValueError('Device test inventory module mismatch')
    for module,required in REQUIRED.items():
        paths=sorted((root/'mod'/module/'src/androidTest').rglob('*.kt')) if module not in SOURCE_FILES else [root/path for path in SOURCE_FILES[module]]
        actual=Counter(identity for path in paths for identity in source_test_ids(path))
        wanted=Counter(required)
        if actual!=wanted:
            raise ValueError(f'{module}: device test source inventory differs: missing={list((wanted-actual).elements())}; extra={list((actual-wanted).elements())}')
    print(f'Device source inventory: {sum(map(len,REQUIRED.values()))} exact identities')


def verify(root=Path('.')):
    failed = False
    for module, relative in REPORT_ROOTS.items():
        cases = []
        for report in sorted((root / relative).rglob('TEST-*.xml')):
            try:
                cases.extend(ET.parse(report).iter('testcase'))
            except (ET.ParseError, OSError) as exc:
                print('DEVICE FAILURE unreadable report', module, type(exc).__name__)
                failed = True
        if not cases:
            print('MISSING REPORT', module)
            failed = True
        counts=Counter()
        for case in cases:
            classname,method=case.get('classname',''),case.get('name','')
            name=classname+'.'+method
            counts[name]+=1
            problem=next((c for c in case if c.tag in ('failure','error','skipped')),None)
            if not classname or not method or name not in REQUIRED[module]:
                print('DEVICE FAILURE unexpected test',module,name)
                failed=True
            elif problem is not None:
                print('DEVICE FAILURE',name,problem.get('message','')[:360])
                for line in (problem.text or '').splitlines()[:16]:
                    print('DEVICE TRACE',line[:250])
                failed=True
            else:
                print('DEVICE PASS',name)
        for name in sorted(REQUIRED[module]):
            if counts[name] != 1:
                print('DEVICE FAILURE required test missing/duplicated',module,name,counts[name])
                failed=True
    return failed

if __name__=='__main__':
    sys.exit(int(verify()))
