"""Generate one JUnit4 suite per selected device module from the exact test inventory.

AGP 9.4.1's device test engine serializes runner arguments as comma-separated
key=value pairs. Its parser consequently drops every class after the first
when AndroidJUnitRunner's usual comma-separated class selector is used.
One fully qualified suite class avoids that transport ambiguity without
changing runners or invoking a connected test task more than once.
"""
from collections import Counter
from pathlib import Path
import re
import runpy
import sys

from test_reports import TEST_CLASS, source_test_ids

SUITES = {'app': 'me.rerere.mod.ci.AppDeviceSuite',
          'speech': 'me.rerere.mod.ci.SpeechDeviceSuite'}


def selected_classes(root, module, paths, required):
    classes=[]
    actual=Counter()
    prefix=Path(module)/'src/androidTest/java'
    for raw in paths:
        path=Path(raw)
        if path.is_absolute() or '..' in path.parts or not path.is_relative_to(prefix) or path.suffix!='.kt':
            raise ValueError(f'Invalid device suite source: {raw}')
        source=(root/path).read_text()
        package=re.search(r'^package\s+([\w.]+)',source,re.M)
        owners=TEST_CLASS.findall(source)
        if package is None or len(owners)!=1:
            raise ValueError(f'Expected one selected test class: {raw}')
        name=f'{package.group(1)}.{owners[0]}'
        if not re.fullmatch(r'[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+', name):
            raise ValueError(f'Invalid selected test name: {name}')
        classes.append(name)
        actual.update(source_test_ids(root/path))
    if len(classes)!=len(set(classes)):
        raise ValueError(f'Duplicate device class: {module}')
    if not classes or actual!=Counter(required):
        raise ValueError(f'{module}: selected device tests differ from exact inventory')
    return classes


def render_suite(suite, classes):
    package,name=suite.rsplit('.',1)
    entries='\n'.join(f'    {classname}::class,' for classname in classes)
    return (f'// Generated from the exact device test inventory; do not edit.\npackage {package}\n\n'
            '@org.junit.runner.RunWith(org.junit.runners.Suite::class)\n'
            '@org.junit.runners.Suite.SuiteClasses(\n'+entries+f'\n)\nclass {name}\n')


def generate(root, sources, required):
    if set(sources)!=set(SUITES) or not set(SUITES)<=set(required):
        raise ValueError('Device suite modules differ from source inventory')
    plans={}
    for module,suite in SUITES.items():
        classes=selected_classes(root,module,sources[module],required[module])
        package,name=suite.rsplit('.',1)
        target=root/module/'src/androidTest/java'/Path(package.replace('.','/'))/(name+'.kt')
        content=render_suite(suite,classes)
        if target.exists() and target.read_text()!=content:
            raise ValueError(f'Refusing to replace existing non-generated suite: {target}')
        plans[module]=(target,content)
    # Validate every selection first; no partial output on malformed inventory.
    for target,content in plans.values():
        target.parent.mkdir(parents=True,exist_ok=True)
        if not target.exists():
            target.write_text(content)
    return {module:target for module,(target,_) in plans.items()}


if __name__=='__main__':
    reports=runpy.run_path(str(Path(__file__).with_name('device-reports.py')))
    for module,target in generate(Path(sys.argv[1]),reports['SOURCE_FILES'],reports['REQUIRED']).items():
        print(f'Device suite {module}: {target}')
