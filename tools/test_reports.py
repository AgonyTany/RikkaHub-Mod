"""Do not silently accept a NO-SOURCE or skipped test task."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

for module, minimum in [('plugin-api', 2), ('plugin-core', 9), ('host', 20), ('plugin-runtime', 12)]:
    folder = Path(sys.argv[1])/'mod'/module/'build/test-results/testDebugUnitTest'
    cases = [case for path in folder.glob('TEST-*.xml') for case in ET.parse(path).iter('testcase')]
    if len(cases) < minimum or any(case.find(tag) is not None for case in cases for tag in ['failure','error','skipped']):
        raise SystemExit(f'{module}: incomplete test results: {len(cases)}')
    print(f'{module}: {len(cases)} passed')
