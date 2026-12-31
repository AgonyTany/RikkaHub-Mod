"""Check that actual test reports certify exact class/method identities."""
import importlib.util
import json
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
GATE=ROOT/'tools/test_reports.py'
REQUIRED=json.loads((ROOT/'tools/jvm-test-cases.json').read_text())
spec=importlib.util.spec_from_file_location('jvm_gate',GATE)
gate=importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
FOLDERS=dict(gate.REPORT_ROOTS)
def split_identity(identity):
    match=re.fullmatch(r'([a-z]\w*(?:\.[a-z]\w*)*\.[A-Z]\w*Test)\.(.+)',identity)
    if match is None: raise ValueError(identity)
    return match.groups()
class JvmReportsTest(unittest.TestCase):
    def fixture(self, root):
        for module,folder in FOLDERS.items():
            directory=root/folder
            directory.mkdir(parents=True)
            suite=ET.Element('testsuite')
            for identity in REQUIRED[module]:
                classname,method=split_identity(identity)
                ET.SubElement(suite,'testcase',classname=classname,name=method)
            filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
            ET.ElementTree(suite).write(directory/filename)

    def checked(self,root):
        return subprocess.run([sys.executable,str(GATE),str(root)],capture_output=True,text=True)

    def test_exact_original_and_new_regression_counts(self):
        self.assertEqual({k:len(v) for k,v in REQUIRED.items()}, {'plugin-api': 2, 'plugin-core': 9, 'plugin-runtime': 18, 'host': 67, 'restore-journal': 37, 'common': 15, 'speech': 55, 'ai': 101, 'search': 115, 'oauth': 27, 'mediagen': 55})
        self.assertEqual(sum(map(len,REQUIRED.values())), 501)
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);self.fixture(root)
            result=self.checked(root)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)

    def test_duplicate_or_wrong_class_fails_even_when_count_matches(self):
        for mutation in ('duplicate','wrong-class','unexpected'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);self.fixture(root)
                path=root/FOLDERS['host']/'TEST-fixture.xml'
                xml=ET.parse(path);suite=xml.getroot()
                if mutation=='duplicate':
                    suite.remove(suite[0]);ET.SubElement(suite,'testcase',suite[0].attrib)
                elif mutation=='wrong-class':suite[0].set('classname','example.UnrelatedTest')
                else:ET.SubElement(suite,'testcase',classname='example.UnrelatedTest',name='other')
                xml.write(path)
                self.assertNotEqual(self.checked(root).returncode,0)

    def test_all_selected_common_and_speech_and_restore_cases_are_required(self):
        for module,filename in [('common','TEST-fixture.xml'),('speech','TEST-fixture.xml'),
                                ('restore-journal','TEST-PendingRestoreTest.xml'),('ai','TEST-fixture.xml'),('search','TEST-fixture.xml'),('oauth','TEST-fixture.xml'),('mediagen','TEST-fixture.xml')]:
            with self.subTest(module=module),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);self.fixture(root)
                path=root/FOLDERS[module]/filename
                xml=ET.parse(path);suite=xml.getroot()
                suite.remove(suite[0]);xml.write(path)
                self.assertNotEqual(self.checked(root).returncode,0)

    def test_failed_skipped_error_missing_and_unreadable_report_rejected(self):
        for mutation in ('failure','error','skipped','missing','unreadable'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);self.fixture(root)
                path=root/FOLDERS['speech']/'TEST-fixture.xml'
                if mutation=='missing':path.unlink()
                elif mutation=='unreadable':path.write_text('<testsuite')
                else:
                    xml=ET.parse(path);ET.SubElement(xml.getroot()[0],mutation);xml.write(path)
                self.assertNotEqual(self.checked(root).returncode,0)
    def test_source_inventory_rejects_a_new_omitted_test_and_preserves_backticks(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            for module,required in REQUIRED.items():
                classes={}
                for identity in required:
                    owner,method=split_identity(identity)
                    classes.setdefault(owner,[]).append(method)
                for owner,methods in classes.items():
                    package,cls=owner.rsplit('.',1)
                    if module in gate.MODS:
                        path=root/'mod'/module/'src/test'/f'{cls}.kt'
                    else:
                        path=next(root/path for path in gate.SOURCE_FILES[module] if Path(path).stem==cls)
                    path.parent.mkdir(parents=True,exist_ok=True)
                    ordinary=[]
                    labels=set()
                    for method in methods:
                        parameterized=re.fullmatch(r'(.+)\[([a-z0-9/\-]+)\]',method)
                        if parameterized:
                            ordinary.append(parameterized.group(1))
                            labels.add(parameterized.group(2))
                        else:
                            ordinary.append(method)
                    declarations=''.join(f'    @Test fun `{method}`() {{}}\n' for method in sorted(set(ordinary)))
                    runner='@RunWith(Parameterized::class)\n' if labels else ''
                    factory=''
                    if labels:
                        rows=''.join(f'        Case("{label}", "fixture"),\n' for label in sorted(labels))
                        factory='    @JvmStatic @Parameterized.Parameters(name="{0}") fun all(): List<Array<Case>> = listOf(\n'+rows+'    ).map{arrayOf(it)}\n'
                    path.write_text(f'package {package}\n{runner}class {cls} {{\n{factory}{declarations}}}\n')
            gate.verify_source_inventory(root)
            commands=gate.selected_commands(root)
            self.assertEqual(len({command[1] for command in commands}),len(commands))
            app=next(command for command in commands if command[1]==':app:testGithubDebugUnitTest')
            self.assertEqual(set(app[3::2]),{
                'me.rerere.rikkahub.data.sync.PendingRestoreTest',
                'me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest',
                'me.rerere.rikkahub.ui.pages.setting.ProxyConnectionProbeTest',
                'me.rerere.rikkahub.utils.UpdateCheckerRecoveryTest'})
            source=root/'mod/host/src/test/PackageTest.kt'
            original=source.read_text()
            source.write_text(original.replace('\n}', '\n    @Test fun newUnregisteredTest() {}\n}'))
            with self.assertRaisesRegex(ValueError,'inventory differs'):
                gate.verify_source_inventory(root)
            source.write_text(original.replace('@Test fun', '@Test private fun',1))
            with self.assertRaisesRegex(ValueError,'Unsupported test declaration'):
                gate.verify_source_inventory(root)
    def test_parameterized_inventory_requires_each_actual_named_case(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'ExampleParameterizedTest.kt'
            path.write_text('''package example
@RunWith(Parameterized::class)
class ExampleParameterizedTest {
    @JvmStatic @Parameterized.Parameters(name="{0}") fun all(): List<Array<Case>> = listOf(
        Case("media/normal", "fixture"),
        Case("media/error", "fixture"),
    ).map{arrayOf(it)}
    @Test fun closes() {}
}
''')
            self.assertEqual(set(gate.source_test_ids(path)),{
                'example.ExampleParameterizedTest.closes[media/normal]',
                'example.ExampleParameterizedTest.closes[media/error]'})
            baseline=path.read_text()
            for mutated in (baseline.replace('media/error','media/normal'),
                            baseline.replace('Case("media/error"','unsupported("media/error"'),
                            baseline.replace('name="{0}"','name="{index}"')):
                path.write_text(mutated)
                with self.assertRaisesRegex(ValueError,'[Pp]arameter'):
                    gate.source_test_ids(path)

    def test_parameterized_report_requires_named_rows_not_only_count(self):
        for mutation in ('wrong-label','duplicate','skipped'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);self.fixture(root)
                path=root/FOLDERS['search']/'TEST-fixture.xml'
                xml=ET.parse(path);suite=xml.getroot()
                rows=[case for case in suite if '[' in case.get('name','')]
                self.assertEqual(90,len(rows))
                if mutation=='wrong-label':rows[0].set('name',rows[0].get('name').split('[')[0]+'[unknown/search]')
                elif mutation=='duplicate':rows[0].attrib.update(rows[1].attrib)
                else:ET.SubElement(rows[0],'skipped')
                xml.write(path)
                self.assertNotEqual(self.checked(root).returncode,0)
