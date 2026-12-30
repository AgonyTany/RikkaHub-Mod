from pathlib import Path
import xml.etree.ElementTree as ET
import sys
failed = False
for module in ('plugin-runtime', 'host'):
    root = Path('mod') / module / 'build/outputs/androidTest-results/connected'
    cases = [case for f in root.rglob('TEST-*.xml') for case in ET.parse(f).iter('testcase')]
    if not cases:
        print('MISSING REPORT', module)
        failed = True
    for case in cases:
        name = case.get('classname','') + '.' + case.get('name','')
        problem = next((c for c in case if c.tag in ('failure','error','skipped')),None)
        if problem is not None:
            print('DEVICE FAILURE',name,problem.get('message','')[:360])
            for line in (problem.text or '').splitlines()[:16]:
                print('DEVICE TRACE',line[:250])
            failed = True
        else:
            print('DEVICE PASS',name)
sys.exit(int(failed))
