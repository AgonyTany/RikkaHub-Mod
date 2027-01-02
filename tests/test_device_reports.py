"""The device gate must certify each required original and new UI test, not just XML text."""
import contextlib
import importlib.util
import hashlib
import io
import json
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
    def test_all_original_and_new_device_tests_required(self):
        self.assertEqual(154,sum(map(len,reports.REQUIRED.values())))
        self.assertEqual(5,len(reports.REQUIRED['plugin-runtime']))
        self.assertEqual(47,len(reports.REQUIRED['host']))
        self.assertEqual(75,len(reports.REQUIRED['app']))
        self.assertIn('me.rerere.rikkahub.ui.components.ai.SubscriptionSearchPickerUiTest.firstLevelLabelFollowsModelAndRestoresLocalDefault', reports.REQUIRED['app'])
        self.assertIn('me.rerere.rikkahub.ui.components.ai.SubscriptionSearchPickerUiTest.officialPageHasNoLocalProviderChoiceAndOffRemainsOff', reports.REQUIRED['app'])
        self.assertIn('me.rerere.rikkahub.ui.components.ai.QueueSendMenuUiTest.choicesKeepCapturedTaskAndDisableStaleInsertion', reports.REQUIRED['app'])
        self.assertIn('me.rerere.rikkahub.ui.components.ai.QueueSendMenuUiTest.queueRowsDisplayWaitAndMatchingInsertionButStaleTargetReturnsToWait', reports.REQUIRED['app'])
        self.assertIn('me.rerere.rikkahub.ui.pages.setting.DisplayFontUiTest.restoredCustomFontAvailabilityKeepsPreferenceAndOffersReimport',reports.REQUIRED['app'])
        self.assertEqual(27,len(reports.REQUIRED['speech']))
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);self.fixture(root)
            self.assertFalse(self.checked(root))
    def test_backup_device_classes_run_all_exact_cases_in_same_app_invocation(self):
        repo=Path(__file__).resolve().parents[1]
        owners={
            'me.rerere.rikkahub.data.sync.BackupManagerTest':10,
            'me.rerere.rikkahub.data.sync.DatabaseBackupTest':4,
        }
        required={owner:sorted(i for i in reports.REQUIRED['app'] if i.startswith(owner+'.')) for owner in owners}
        self.assertEqual(owners,{owner:len(ids) for owner,ids in required.items()})
        app_sources={Path(p).stem for p in reports.SOURCE_FILES['app']}
        self.assertTrue(all(owner.rsplit('.',1)[-1] in app_sources for owner in owners))
        app_lines=[line for line in (repo/'tools/device-test.sh').read_text().splitlines()
                   if ':app:connectedGithubDebugAndroidTest' in line]
        self.assertEqual(1,len(app_lines))
        # B2's single generated suite is the transport. Never append a CSV
        # of classes: the AGP engine would silently keep only the first.
        selector=app_lines[0].split('-Pandroid.testInstrumentationRunnerArguments.class=',1)[1].split()[0]
        self.assertEqual('me.rerere.mod.ci.AppDeviceSuite',selector)
        script=(repo/'tools/device-test.sh').read_text()
        self.assertEqual(1,script.count('python3 ../tools/device-suites.py .'))
        self.assertLess(script.index('python3 ../tools/device-suites.py .'),script.index(':app:connectedGithubDebugAndroidTest'))
        for ids in required.values():
            for identity in ids:
                with self.subTest(identity=identity),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    path=root/reports.REPORT_ROOTS['app']/'TEST-fixture.xml'
                    xml=ET.parse(path);suite=xml.getroot()
                    matching=[case for case in suite if case.get('classname')+'.'+case.get('name')==identity]
                    self.assertEqual(1,len(matching))
                    suite.remove(matching[0]);xml.write(path)
                    self.assertTrue(self.checked(root))

    def test_new_policy_and_market_device_cases_cannot_be_missing(self):
        cases = {
            "plugin-runtime": [
                "me.rerere.mod.runtime.PolicyRecoveryTest.deviceCopiedPolicyIsUntrustedButLocallyMarkedPolicyStillWorks"
            ],
            "host": [
                "me.rerere.mod.PermissionEditorUiTest.openEditorKeepsOriginalSubjectWhenPackageChangesAndRejectsSave",
                "me.rerere.mod.PermissionEditorUiTest.legacySystemCopyOfEnabledPluginAndPolicyRequiresReviewAndRemainsPaused",
                "me.rerere.mod.MarketSourceUiTest.sourceDeleteAndReaddCanBeQueuedBeforeFirstCommit",
                "me.rerere.mod.MarketSourceUiTest.lateCatalogAndSourceEditCannotReplaceNewerSelection",
                "me.rerere.mod.MarketSourceUiTest.failedSourceEditPreservesInputAndCanRetryWithoutReentry"
            ]
        }
        self.assertEqual({k:len(v) for k,v in cases.items()},{'plugin-runtime':1,'host':5})
        for module,identities in cases.items():
            self.assertTrue(set(identities)<=set(reports.REQUIRED[module]))
            for identity in identities:
                with self.subTest(module=module,identity=identity),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    path=root/reports.REPORT_ROOTS[module]/'TEST-fixture.xml'
                    xml=ET.parse(path);suite=xml.getroot()
                    matching=[case for case in suite if case.get('classname')+'.'+case.get('name')==identity]
                    self.assertEqual(1,len(matching))
                    suite.remove(matching[0]);xml.write(path)
                    self.assertTrue(self.checked(root))

    def test_reviewed_nine_isolated_app_device_classes_require_every_identity(self):
        import hashlib
        expected = {
            "me.rerere.rikkahub.data.db.dao.UsageRecordDAOTest": 1,
            "me.rerere.rikkahub.data.db.fts.MessageFtsManagerTest": 3,
            "me.rerere.rikkahub.data.db.migrations.Migration_11_12_Test": 7,
            "me.rerere.rikkahub.data.db.migrations.Migration_30_31_Test": 1,
            "me.rerere.rikkahub.data.db.migrations.Migration_32_33_Test": 2,
            "me.rerere.rikkahub.data.db.migrations.Migration_34_35_Test": 1,
            "me.rerere.rikkahub.data.repository.ConversationRepositoryLoneSurrogateTest": 5,
            "me.rerere.rikkahub.data.repository.MediaCreationRepositoryTest": 7,
            "me.rerere.rikkahub.data.repository.MessageIndexCorruptionTest": 1
        }
        ids=sorted(i for i in reports.REQUIRED['app'] if i.rsplit('.',1)[0] in expected)
        self.assertEqual(expected,{owner:sum(i.startswith(owner+'.') for i in ids) for owner in expected})
        self.assertEqual(28,len(ids))
        self.assertEqual('48af3d46b66d4afec696d2ae3701a6980e78b3836b23580c47a874f29e996882',hashlib.sha256(('\n'.join(ids)+'\n').encode()).hexdigest())
        owners={Path(p).stem for p in reports.SOURCE_FILES['app']}
        self.assertTrue(all(owner.rsplit('.',1)[-1] in owners for owner in expected))
        for identity in ids:
            with self.subTest(identity=identity),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);self.fixture(root)
                path=root/reports.REPORT_ROOTS['app']/'TEST-fixture.xml'
                xml=ET.parse(path);suite=xml.getroot()
                matching=[case for case in suite if case.get('classname')+'.'+case.get('name')==identity]
                self.assertEqual(1,len(matching))
                suite.remove(matching[0]);xml.write(path)
                self.assertTrue(self.checked(root))

    def test_missing_or_changed_parameter_label_fails_even_with_equal_count(self):
        for mutation in ('absent','wrong-label','duplicate'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as temp:
                root=Path(temp);self.fixture(root)
                path=root/reports.REPORT_ROOTS['speech']/'TEST-fixture.xml'
                xml=ET.parse(path);suite=xml.getroot()
                rows=[case for case in suite if '[' in case.get('name','')]
                self.assertEqual(24,len(rows))
                if mutation=='absent': suite.remove(rows[0])
                elif mutation=='wrong-label': rows[0].set('name',rows[0].get('name').split('[')[0]+'[tts/unknown]')
                else: rows[0].attrib.update(rows[1].attrib)
                xml.write(path)
                self.assertTrue(self.checked(root))

    def test_manifest_duplicate_identity_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'manifest.json'
            raw={module:sorted(ids) for module,ids in reports.REQUIRED.items()}
            raw['speech'].append(raw['speech'][0])
            path.write_text(json.dumps(raw))
            with self.assertRaisesRegex(ValueError,'Duplicate'):
                reports.load_manifest(path)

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


    def test_b5_device_exact_native_owner_cohort(self):
        owners = {
            "me.rerere.rikkahub.ui.components.message.WorkspaceUriHandlerTest": 7,
            "me.rerere.rikkahub.ui.components.richtext.MathBlockSelectionTest": 3
        }
        identities=sorted(i for group in reports.REQUIRED.values() for i in group if i.rsplit('.',1)[0] in owners)
        self.assertEqual(owners,{owner:sum(i.rsplit('.',1)[0]==owner for i in identities) for owner in owners})
        self.assertEqual(10,len(identities))
        self.assertEqual('05f3cb65e3b482939323f7802c8edee1592b325bbe010a1403d9cc3a9b1b92e3',hashlib.sha256(('\n'.join(identities)+'\n').encode()).hexdigest())


if __name__=='__main__':
    unittest.main()
