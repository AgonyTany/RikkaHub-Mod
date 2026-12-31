"""Check that actual test reports certify exact class/method identities."""
import importlib.util
import json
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
FOLDERS={m:Path('mod')/m/'build/test-results/testDebugUnitTest'
         for m in ('plugin-api','plugin-core','plugin-runtime','host')}
FOLDERS.update({
    'restore-journal':Path('app/build/test-results/testGithubDebugUnitTest'),
    'common':Path('common/build/test-results/testDebugUnitTest'),
    'speech':Path('speech/build/test-results/testDebugUnitTest'),
})
class JvmReportsTest(unittest.TestCase):
    def fixture(self, root):
        for module,folder in FOLDERS.items():
            directory=root/folder
            directory.mkdir(parents=True)
            suite=ET.Element('testsuite')
            for identity in REQUIRED[module]:
                classname,method=identity.rsplit('.',1)
                ET.SubElement(suite,'testcase',classname=classname,name=method)
            filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
            ET.ElementTree(suite).write(directory/filename)

    def checked(self,root):
        return subprocess.run([sys.executable,str(GATE),str(root)],capture_output=True,text=True)

    def test_exact_original_and_new_regression_counts(self):
        self.assertEqual({k:len(v) for k,v in REQUIRED.items()},
                         {'plugin-api':2,'plugin-core':9,'plugin-runtime':18,'host':67,
                          'restore-journal':11,'common':10,'speech':17})
        self.assertEqual(sum(map(len,REQUIRED.values())),134)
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
                                ('restore-journal','TEST-PendingRestoreTest.xml')]:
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
                    owner,method=identity.rsplit('.',1)
                    classes.setdefault(owner,[]).append(method)
                for owner,methods in classes.items():
                    package,cls=owner.rsplit('.',1)
                    if module in gate.MODS:
                        path=root/'mod'/module/'src/test'/f'{cls}.kt'
                    else:
                        path=next(root/path for path in gate.SOURCE_FILES[module] if Path(path).stem==cls)
                    path.parent.mkdir(parents=True,exist_ok=True)
                    declarations=''.join(f'    @Test fun `{method}`() {{}}\n' for method in methods)
                    path.write_text(f'package {package}\nclass {cls} {{\n{declarations}}}\n')
            gate.verify_source_inventory(root)
            source=root/'mod/host/src/test/PackageTest.kt'
            original=source.read_text()
            source.write_text(original.replace('\n}', '\n    @Test fun newUnregisteredTest() {}\n}'))
            with self.assertRaisesRegex(ValueError,'inventory differs'):
                gate.verify_source_inventory(root)
            source.write_text(original.replace('@Test fun', '@Test private fun',1))
            with self.assertRaisesRegex(ValueError,'Unsupported test declaration'):
                gate.verify_source_inventory(root)
