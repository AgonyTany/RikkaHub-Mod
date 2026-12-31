"""The device gate must certify each required original and new UI test, not just XML text."""
import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

spec=importlib.util.spec_from_file_location('device_reports',Path(__file__).resolve().parents[1]/'tools/device-reports.py')
reports=importlib.util.module_from_spec(spec)
spec.loader.exec_module(reports)


class DeviceReportsTest(unittest.TestCase):
    def fixture(self, root):
        for name, folder in reports.REPORT_ROOTS.items():
            directory=root/folder
            directory.mkdir(parents=True)
            suite=ET.Element('testsuite')
            for case in sorted(reports.REQUIRED[name]):
                classname,method=case.rsplit('.',1)
                ET.SubElement(suite,'testcase',{'classname':classname,'name':method})
            ET.ElementTree(suite).write(directory/'TEST-fixture.xml')
    def checked(self,root):
        with contextlib.redirect_stdout(io.StringIO()):
            return reports.verify(root)
    def test_all_original_and_eight_new_device_tests_required(self):
        self.assertEqual(37,sum(map(len,reports.REQUIRED.values())))
        self.assertEqual(1,len(reports.REQUIRED['plugin-runtime']))
        self.assertEqual(31,len(reports.REQUIRED['host']))
        self.assertEqual(5,len(reports.REQUIRED['app']))
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);self.fixture(root)
            self.assertFalse(self.checked(root))
    def test_same_method_from_wrong_host_class_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);self.fixture(root)
            path=root/reports.REPORT_ROOTS['host']/'TEST-fixture.xml'
            xml=ET.parse(path);suite=xml.getroot()
            suite[0].set('classname','fixture.UnrelatedHostTest')
            xml.write(path)
            self.assertTrue(self.checked(root))

    def test_missing_duplicate_failed_skipped_or_wrong_display_class_fails(self):
        for problem in ('missing','duplicate','failure','skipped','wrong-class','missing-module'):
            with self.subTest(problem=problem),tempfile.TemporaryDirectory() as temp:
                root=Path(temp);self.fixture(root)
                path=root/reports.REPORT_ROOTS['app']/'TEST-fixture.xml'
                xml=ET.parse(path);suite=xml.getroot();case=suite[0]
                if problem=='missing':suite.remove(case)
                elif problem=='duplicate':ET.SubElement(suite,'testcase',case.attrib)
                elif problem in ('failure','skipped'):ET.SubElement(case,problem)
                elif problem=='wrong-class':case.set('classname','fixture.wrong')
                elif problem=='missing-module':path.unlink()
                if problem!='missing-module':xml.write(path)
                self.assertTrue(self.checked(root))


if __name__=='__main__':
    unittest.main()
