"""Synthetic tests of explicit reviewed test selection only; never execute app tools."""
import contextlib
import copy
import hashlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import xml.etree.ElementTree as ET
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'tools'))
import test_reports as gate

KOTLIN = 'app/src/test/java/example/MixedTest.kt'
JAVA = 'terminal/src/test/java/com/termux/terminal/LegacyTest.java'
MODERN = 'terminal/src/test/java/com/termux/terminal/ModernTest.java'
PICKED = 'example.MixedTest.ordinary normal method'
HELD = 'example.MixedTest.deferred method'
J1 = 'com.termux.terminal.LegacyTest.testOne'
DISABLED = 'com.termux.terminal.LegacyTest.disabledTestSetClipboard'
J2 = 'com.termux.terminal.ModernTest.ordinaryMethod'

class ExactNativeSelectionTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.texts = {
            KOTLIN: 'package example\nclass MixedTest {\n    @Test fun `ordinary normal method`() {}\n    @Test fun `deferred method`() {}\n}\n',
            JAVA: 'package com.termux.terminal;\nimport junit.framework.TestCase;\npublic class LegacyTest extends TestCase {\n    public void testOne() {}\n    public void disabledTestSetClipboard() {}\n}\n',
            MODERN: 'package com.termux.terminal;\nimport org.junit.Test;\npublic class ModernTest {\n    @Test(timeout = 5000)\n    public void ordinaryMethod() throws Exception {}\n}\n',
        }
        for path,text in self.texts.items():
            self.write(path,text)
        self.review={'sources': {
            KOTLIN: self.record(KOTLIN,'restore-journal','example.MixedTest','kotlin',[PICKED],[HELD],[]),
            JAVA: self.record(JAVA,'terminal','com.termux.terminal.LegacyTest','java',[J1],[],[DISABLED]),
            MODERN: self.record(MODERN,'terminal','com.termux.terminal.ModernTest','java',[J2],[],[]),
        },'java_helpers':{}}
        self.required={'restore-journal':[PICKED],'terminal':[J1,J2]}
        self.files={'restore-journal':[KOTLIN],'terminal':[JAVA,MODERN]}
        self.tasks={'restore-journal':':app:testGithubDebugUnitTest','terminal':':terminal:testDebugUnitTest'}
        self.roots={'restore-journal':Path('app/build/test-results/testGithubDebugUnitTest'),
                    'terminal':Path('terminal/build/test-results/testDebugUnitTest')}
    def write(self,path,text):
        f=self.root/path;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(text)
    def record(self,path,module,owner,language,selected,held,disabled):
        return dict(module=module,owner=owner,language=language,source_sha256=hashlib.sha256((self.root/path).read_bytes()).hexdigest(),
                    selected=selected,held=held,disabled=disabled)
    def fixture_gate(self,review=None,required=None):
        return patch.multiple(gate,create=True,REVIEWED=self.review if review is None else review,
                              REQUIRED=self.required if required is None else required,
                              SOURCE_FILES=self.files,TASKS=self.tasks,REPORT_ROOTS=self.roots,MODS=())
    def test_exact_mixed_and_java_methods_not_whole_class_or_disabled(self):
        with self.fixture_gate():
            with contextlib.redirect_stdout(io.StringIO()):
                gate.verify_source_inventory(self.root)
            self.assertEqual(gate.selected_commands(self.root),[
                ['./gradlew',self.tasks['restore-journal'],'--tests',PICKED],
                ['./gradlew',self.tasks['terminal'],'--tests',J1,'--tests',J2],
            ])
    def test_partial_registry_cannot_omit_or_duplicate_or_select_disabled(self):
        for mutation in ('missing-held','duplicate-selected','overlap','disabled','wrong-owner','unbound-path','wildcard'):
            with self.subTest(mutation=mutation):
                cfg=copy.deepcopy(self.review)
                rec=cfg['sources'][KOTLIN]
                if mutation=='missing-held':rec['held']=[]
                elif mutation=='duplicate-selected':rec['selected']=[PICKED,PICKED]
                elif mutation=='overlap':rec['held']=[PICKED,HELD]
                elif mutation=='disabled':cfg['sources'][JAVA]['selected'].append(DISABLED)
                elif mutation=='wrong-owner':rec['owner']='example.Wrong'
                elif mutation=='unbound-path':cfg['sources']['unapproved.kt']=cfg['sources'].pop(KOTLIN)
                else:rec['selected']=['example.MixedTest.*']
                with self.fixture_gate(cfg):
                    with self.assertRaises(ValueError):gate.selected_commands(self.root)
                    with contextlib.redirect_stdout(io.StringIO()),self.assertRaises(ValueError):gate.verify_source_inventory(self.root)
    def test_missing_mixed_record_cannot_fall_back_to_a_whole_class(self):
        # Both synthetic methods are harmless empty bodies. Only one is admitted.
        cfg=copy.deepcopy(self.review)
        del cfg['sources'][KOTLIN]
        with self.fixture_gate(cfg),self.assertRaises(ValueError):
            gate.selected_commands(self.root)

    def test_unreviewed_class_member_inventory_must_match_manifest_before_commands(self):
        normal='app/src/test/java/example/NormalTest.kt'
        normal_id='example.NormalTest.ordinary'
        self.write(normal,'package example\nclass NormalTest {\n    @Test fun ordinary() {}\n}\n')
        self.files['restore-journal'].append(normal)
        required=copy.deepcopy(self.required)
        required['restore-journal'].append(normal_id)
        with self.fixture_gate(required=required):
            self.assertIn('example.NormalTest',gate.selected_commands(self.root)[0])
        # Source drift adds a second harmless method. No reviewed record authorizes a subset.
        self.write(normal,'package example\nclass NormalTest {\n    @Test fun ordinary() {}\n    @Test fun another() {}\n}\n')
        with self.fixture_gate(required=required),self.assertRaises(ValueError):
            gate.selected_commands(self.root)

    def test_missing_selected_source_owner_must_fail_before_commands(self):
        required=copy.deepcopy(self.required)
        required['restore-journal'].append('example.MissingTest.ordinary')
        with self.fixture_gate(required=required),self.assertRaises(ValueError):
            gate.selected_commands(self.root)

    def test_stale_registry_path_and_mismatched_record_fail_before_commands(self):
        for mutation in ('stale-path','wrong-source-module','wrong-member'):
            with self.subTest(mutation=mutation):
                cfg=copy.deepcopy(self.review)
                rec=cfg['sources'][KOTLIN]
                if mutation=='stale-path':
                    cfg['sources'][KOTLIN+'.typo']=cfg['sources'].pop(KOTLIN)
                elif mutation=='wrong-source-module':
                    rec['module']='terminal'
                else:
                    rec['selected']=['example.MixedTest.other ordinary method']
                with self.fixture_gate(cfg),self.assertRaises(ValueError):
                    gate.selected_commands(self.root)

    def test_invalid_inventory_stops_run_before_any_gradle_invocation(self):
        cfg=copy.deepcopy(self.review)
        del cfg['sources'][KOTLIN]
        with self.fixture_gate(cfg),patch.object(gate.subprocess,'run') as execute:
            with self.assertRaises(ValueError):gate.run_selected(self.root)
            execute.assert_not_called()

    def test_mixed_owner_cannot_be_selected_a_second_time_as_whole_class(self):
        alias='app/src/test/java/example/MixedAlias.kt'
        self.write(alias,self.texts[KOTLIN])
        self.files['restore-journal'].append(alias)
        with self.fixture_gate(),self.assertRaises(ValueError):
            gate.selected_commands(self.root)

    def test_reviewed_ai_mixed_fixture_keeps_ai_release_flag_and_exact_methods(self):
        ai='ai/src/test/java/example/MixedTest.kt'
        self.write(ai,self.texts[KOTLIN])
        review={'sources':{ai:self.record(ai,'ai','example.MixedTest','kotlin',[PICKED],[HELD],[])},'java_helpers':{}}
        with patch.multiple(gate,REVIEWED=review,REQUIRED={'ai':[PICKED]},
                            SOURCE_FILES={'ai':[ai]},TASKS={'ai':':ai:testReleaseUnitTest'},
                            REPORT_ROOTS={'ai':Path('ai/build/test-results/testReleaseUnitTest')},MODS=()):
            self.assertEqual(gate.selected_commands(self.root),[
                ['./gradlew',':ai:testReleaseUnitTest','-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false','--tests',PICKED]])

    def test_reviewed_ui_and_workspace_literal_comma_select_exact_methods(self):
        ui='ui/src/test/java/example/UiOrdinaryTest.kt'
        workspace='workspace/src/test/java/example/WorkspaceOrdinaryTest.kt'
        ui_text='package example\nclass UiOrdinaryTest {\n    @Test fun `normal display`() {}\n    @Test fun `another ordinary case`() {}\n}\n'
        workspace_text='package example\nclass WorkspaceOrdinaryTest {\n    @Test fun `normal file, with comma`() {}\n    @Test fun `another ordinary case`() {}\n}\n'
        self.write(ui,ui_text)
        self.write(workspace,workspace_text)
        picked_ui='example.UiOrdinaryTest.normal display'
        picked_workspace='example.WorkspaceOrdinaryTest.normal file, with comma'
        review={'sources':{
            ui:self.record(ui,'ui','example.UiOrdinaryTest','kotlin',[picked_ui],['example.UiOrdinaryTest.another ordinary case'],[]),
            workspace:self.record(workspace,'workspace','example.WorkspaceOrdinaryTest','kotlin',[picked_workspace],['example.WorkspaceOrdinaryTest.another ordinary case'],[]),
        },'java_helpers':{}}
        with patch.multiple(gate,REVIEWED=review,REQUIRED={'ui':[picked_ui],'workspace':[picked_workspace]},
                            SOURCE_FILES={'ui':[ui],'workspace':[workspace]},
                            TASKS={'ui':':ui:testDebugUnitTest','workspace':':workspace:testDebugUnitTest'},
                            REPORT_ROOTS={'ui':Path('ui/build/test-results/testDebugUnitTest'),'workspace':Path('workspace/build/test-results/testDebugUnitTest')},MODS=()):
            with contextlib.redirect_stdout(io.StringIO()):
                gate.verify_source_inventory(self.root)
            self.assertEqual(gate.selected_commands(self.root),[
                ['./gradlew',':ui:testDebugUnitTest','--tests',picked_ui],
                ['./gradlew',':workspace:testDebugUnitTest','--tests',picked_workspace],
            ])
            self.write(workspace,workspace_text.replace('}\n','}\n',1).replace('\n}\n','\n    @Test fun ordinaryNewMethod() {}\n}\n'))
            with self.assertRaises(ValueError):
                gate.selected_commands(self.root)

    def test_reviewed_source_change_requires_review_not_same_name_retarget(self):
        self.write(KOTLIN,self.texts[KOTLIN].replace('{}','{ /* changed */ }',1))
        with self.fixture_gate(),self.assertRaises(ValueError):
            gate.selected_commands(self.root)
    def test_java_excludes_disabled_and_rejects_unrecognized_test_shapes(self):
        with self.fixture_gate():
            actual=gate.java_test_declarations(self.root/JAVA)
            self.assertEqual(actual,([J1],[DISABLED]))
            self.assertEqual(gate.java_test_declarations(self.root/MODERN),([J2],[]))
        for bad in (
            self.texts[JAVA].replace('public void testOne','private void testOne'),
            self.texts[JAVA].replace('public void testOne()','public void testOne(int x)'),
            self.texts[MODERN].replace('@Test(timeout = 5000)','@Ignore\n    @Test'),
            self.texts[MODERN].replace('@Test(timeout = 5000)','@Test(expected = RuntimeException.class)'),
        ):
            path=JAVA if 'LegacyTest' in bad else MODERN
            self.write(path,bad)
            with self.assertRaises(ValueError):gate.java_test_declarations(self.root/path)
    def report_rows(self,module,ids):
        folder=self.root/self.roots[module];folder.mkdir(parents=True,exist_ok=True)
        suite=ET.Element('testsuite')
        for identity in ids:
            cls,method=identity.rsplit('.',1)
            ET.SubElement(suite,'testcase',classname=cls,name=method)
        ET.ElementTree(suite).write(folder/'TEST-fixture.xml')
    def test_actual_report_gate_rejects_held_disabled_missing_duplicate_and_unexpected(self):
        scenarios=[([PICKED],[J1,J2],False),([PICKED,HELD],[J1,J2],True),
                   ([PICKED],[J1,J2,DISABLED],True),([],[J1,J2],True),
                   ([PICKED],[J1,J1,J2],True),([PICKED],[J1,J2,'example.Other.test'],True)]
        with self.fixture_gate():
            for app,terminal,failed in scenarios:
                with self.subTest(app=app,terminal=terminal),contextlib.redirect_stdout(io.StringIO()):
                    self.report_rows('restore-journal',app)
                    self.report_rows('terminal',terminal)
                    self.assertEqual(failed,gate.verify(self.root))
