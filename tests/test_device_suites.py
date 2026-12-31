"""The connected test runner must transport every selected class without losing CSV entries."""
import contextlib
import io
from pathlib import Path
import re
import runpy
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'tools'))
reports = runpy.run_path(str(ROOT/'tools/device-reports.py'))
REQUIRED = reports['REQUIRED']
SOURCE_FILES = reports['SOURCE_FILES']
SUITES = {'app': 'me.rerere.mod.ci.AppDeviceSuite', 'speech': 'me.rerere.mod.ci.SpeechDeviceSuite'}


def generator():
    return runpy.run_path(str(ROOT/'tools/device-suites.py'))


def engine_parser(encoded):
    # Mirrors Google's fixed android-test-engine 1.0.1 CSV argument parser.
    return dict(tuple(part.strip() for part in field.split('=',1))
                for field in encoded.split(',') if '=' in field)


def names_and_paths(root, module):
    return [(path, '.'.join(Path(path).with_suffix('').relative_to(
        Path(module)/'src/androidTest/java').parts)) for path in SOURCE_FILES[module]]


def source_fixture(root):
    for module in SUITES:
        for path, owner in names_and_paths(root,module):
            package, classname = owner.rsplit('.',1)
            methods = sorted({case[len(owner)+1:].split('[')[0] for case in REQUIRED[module]
                              if case.startswith(owner+'.')})
            rows = sorted({re.search(r'\[([^\]]+)\]$', case).group(1)
                           for case in REQUIRED[module] if case.startswith(owner+'.') and '[' in case})
            body = [f'package {package}']
            if rows:
                body.append('@RunWith(Parameterized::class)')
            body += [f'class {classname} {{']+[f'    @Test fun {method}() {{}}' for method in methods]
            if rows:
                body += ['    @Parameterized.Parameters(name = "{0}") fun all(): List<Array<Case>> = listOf(']
                body += [f'        Case("{line}", 0),' for line in rows]
                body += ['    ).map { arrayOf(it) }']
            body += ['}']
            file=root/path
            file.parent.mkdir(parents=True,exist_ok=True)
            file.write_text('\n'.join(body)+'\n')


class DeviceSuitesTest(unittest.TestCase):
    def test_connected_tasks_each_select_one_suite_not_a_csv_of_classes(self):
        script=(ROOT/'tools/device-test.sh').read_text()
        for module, suite in SUITES.items():
            with self.subTest(module=module):
                task={'app':':app:connectedGithubDebugAndroidTest','speech':':speech:connectedDebugAndroidTest'}[module]
                matches=[line for line in script.splitlines() if task in line]
                self.assertEqual(1,len(matches))
                selected=re.search(r'-Pandroid.testInstrumentationRunnerArguments.class=([^\s]+)',matches[0]).group(1)
                self.assertEqual(suite, selected)
                self.assertEqual({'class':suite},engine_parser('class='+selected))
        self.assertEqual(1,script.count('python3 ../tools/device-suites.py .'))
        self.assertLess(script.index('python3 ../tools/device-suites.py .'),script.index(':app:connectedGithubDebugAndroidTest'))
        self.assertIn('-Pandroid.enableAdditionalTestOutput=true',script)

    def test_generated_suite_enrolls_each_manifest_class_once_with_original_named_rows(self):
        g=generator()
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            source_fixture(root)
            outputs=g['generate'](root,SOURCE_FILES,REQUIRED)
            self.assertEqual(set(SUITES),set(outputs))
            for module,suite in SUITES.items():
                package,classname=suite.rsplit('.',1)
                target=root/module/'src/androidTest/java'/Path(package.replace('.','/'))/(classname+'.kt')
                actual=target.read_text()
                self.assertIn('@org.junit.runner.RunWith(org.junit.runners.Suite::class)',actual)
                owners=[owner for _,owner in names_and_paths(root,module)]
                self.assertEqual(owners,re.findall(r'^    ([\w.]+)::class,?$',actual,re.M))
                self.assertEqual({'class':owners[0]},engine_parser('class='+','.join(owners)))
                self.assertEqual({'class':suite},engine_parser('class='+suite))
                self.assertNotIn('@Test',actual)
            self.assertEqual(outputs,g['generate'](root,SOURCE_FILES,REQUIRED))

    def test_missing_duplicate_or_unregistered_selected_class_fails_before_writing(self):
        g=generator()
        for mutation in ('missing','duplicate','unregistered'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as tmp:
                root=Path(tmp)
                source_fixture(root)
                sources={module:list(paths) for module,paths in SOURCE_FILES.items()}
                path=root/sources['speech'][0]
                if mutation=='missing': path.unlink()
                elif mutation=='duplicate': sources['speech'].append(sources['speech'][0])
                else: path.write_text(path.read_text().replace('@Test fun','@Test fun unregistered',1))
                with self.assertRaises((ValueError,OSError)):
                    g['generate'](root,sources,REQUIRED)
                self.assertFalse(list(root.rglob('*DeviceSuite.kt')))

    def test_existing_non_generated_suite_is_not_overwritten(self):
        g=generator()
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            source_fixture(root)
            path=root/'speech/src/androidTest/java/me/rerere/mod/ci/SpeechDeviceSuite.kt'
            path.parent.mkdir(parents=True)
            path.write_text('// existing manually maintained test\n')
            with self.assertRaises(ValueError):
                g['generate'](root,SOURCE_FILES,REQUIRED)
            self.assertEqual('// existing manually maintained test\n',path.read_text())
            self.assertFalse(list(root.rglob('AppDeviceSuite.kt')))

    def test_historical_report_pattern_accepts_future_registered_method_in_same_class(self):
        future='me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.futureRegisteredLifecycleCase'
        self.assertNotIn(future,REQUIRED['speech'])
        REQUIRED['speech'].add(future)
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root=Path(tmp)
                source_fixture(root)
                outputs=generator()['generate'](root,SOURCE_FILES,REQUIRED)
                self.assertIn('me.rerere.tts.provider.providers.QwenStreamingLifecycleTest::class,',
                              outputs['speech'].read_text())
            self.assert_first_class_only_report_pattern_is_rejected_not_counted()
        finally:
            REQUIRED['speech'].remove(future)

    def test_actual_first_class_only_report_pattern_is_rejected_not_counted(self):
        self.assert_first_class_only_report_pattern_is_rejected_not_counted()

    def assert_first_class_only_report_pattern_is_rejected_not_counted(self):
        first={'app':'me.rerere.rikkahub.ui.pages.setting.DisplayFontUiTest',
               'speech':'me.rerere.tts.provider.providers.OrdinarySpeechConsumedResponseTest'}
        # Exact seven missing identities in real run 53015096258. Do not
        # derive this historical set from future additions to any test class.
        legacy_missing={
            'me.rerere.rikkahub.data.ai.mcp.McpDiscoveryLifecycleTest.discoverySuccessClosesAndCancellationStopsWithoutExtraCall',
            'me.rerere.rikkahub.data.ai.mcp.McpDiscoveryLifecycleTest.normalDiscoveryFallbackClosesBothResponses',
            'me.rerere.rikkahub.ui.pages.chat.DrawerUpdateVisibilityTest.modalClosedCancelsAndReopensOnlyOneCollectionAcrossScrollAndLifecycle',
            'me.rerere.rikkahub.ui.pages.chat.DrawerUpdateVisibilityTest.permanentDrawerStaysVisibleAndOnlyDisablingOrLeavingStopsCollection',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.cancellationBeforeHeadersCancelsSingleCall',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.firstChunkDeliveredBeforeLaterBlockedBodyAndStopCancelsCall',
            'me.rerere.tts.provider.providers.QwenStreamingLifecycleTest.ordinaryOrderAndEofAndHttpErrorClose',
        }
        self.assertEqual(7,len(legacy_missing))
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            omitted=set()
            for module,relative in reports['REPORT_ROOTS'].items():
                directory=root/relative
                directory.mkdir(parents=True)
                xml=ET.Element('testsuite')
                for identity in sorted(REQUIRED[module]):
                    classname,method=identity.rsplit('.',1)
                    if module in first and classname!=first[module]:
                        omitted.add((module,identity))
                    else: ET.SubElement(xml,'testcase',classname=classname,name=method)
                ET.ElementTree(xml).write(directory/'TEST-fixture.xml')
            self.assertTrue(legacy_missing <= {identity for _,identity in omitted})
            output=io.StringIO()
            with contextlib.redirect_stdout(output):
                self.assertTrue(reports['verify'](root))
            for module,identity in omitted:
                self.assertIn(f'DEVICE FAILURE required test missing/duplicated {module} {identity} 0',output.getvalue())
            for module,relative in reports['REPORT_ROOTS'].items():
                path=root/relative/'TEST-fixture.xml'
                xml=ET.parse(path)
                for owner,identity in sorted(omitted):
                    if owner==module:
                        classname,method=identity.rsplit('.',1)
                        ET.SubElement(xml.getroot(),'testcase',classname=classname,name=method)
                xml.write(path)
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertFalse(reports['verify'](root))


if __name__=='__main__':
    unittest.main()
