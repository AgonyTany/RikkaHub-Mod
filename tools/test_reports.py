"""Do not silently accept a NO-SOURCE or skipped test task."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

for module, minimum in [('plugin-api', 2), ('plugin-core', 9), ('host', 38), ('plugin-runtime', 12)]:
    folder = Path(sys.argv[1])/'mod'/module/'build/test-results/testDebugUnitTest'
    cases = [case for path in folder.glob('TEST-*.xml') for case in ET.parse(path).iter('testcase')]
    if len(cases) < minimum or any(case.find(tag) is not None for case in cases for tag in ['failure','error','skipped']):
        raise SystemExit(f'{module}: incomplete test results: {len(cases)}')
    print(f'{module}: {len(cases)} passed')
folder=Path(sys.argv[1])/'app/build/test-results/testGithubDebugUnitTest'
records=[case for f in folder.glob('TEST-*PendingRestoreTest.xml') for case in ET.parse(f).iter('testcase')]
required={'rollbackRestoresBothTreesAndDatabase','resumeReplacedTreesAndCleanWithoutFollowingLinks'}
if not required.issubset({c.get('name') for c in records}) or any(c.find(t) is not None for c in records for t in ('failure','skipped','error')):
    raise SystemExit('Restore journal tests missing or failed')
print(f'restore-journal: {len(records)} passed')
