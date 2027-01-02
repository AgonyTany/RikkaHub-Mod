"""Check that actual test reports certify exact class/method identities."""
import importlib.util
import copy
import hashlib
from unittest.mock import patch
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
TASK2_QUEUE_IDENTITIES = {
    'me.rerere.ai.agent.AgentLoopTest.approval continuation with zero model allowance settles authorized fake tools only',
    'me.rerere.ai.agent.AgentLoopTest.queued input cannot yield during approval or after the step cap',
    'me.rerere.ai.agent.AgentLoopTest.queued input waits for whole benign tool batch and keeps results on continuation',
    'me.rerere.ai.agent.AgentLoopTest.queued input yields only after full response before a second request',
    'me.rerere.ai.agent.AgentLoopTest.queued input yields with original compression action after settled tools',
    'me.rerere.ai.agent.AgentLoopTest.resumed settled tool reply may yield without a new model step',
    'me.rerere.ai.provider.providers.QueuedInputRequestOrderingTest.chatCompletionsKeepsTwoToolResultsBeforeRealUser',
    'me.rerere.ai.provider.providers.QueuedInputRequestOrderingTest.claudeAndGoogleKeepToolOutputAndInsertedUserContentInOrder',
    'me.rerere.ai.provider.providers.QueuedInputRequestOrderingTest.responsesAndInteractionsKeepResultsBeforeNewUser',
    'me.rerere.mod.GuardedTurnPreparationTest.changedInputDuringFirstAdmittedInertCallbackStopsBeforeNextBoundary',
    'me.rerere.mod.GuardedTurnPreparationTest.changedInputDuringSuspendedLocalFixtureStopsBeforeSecondPreparation',
    'me.rerere.mod.GuardedTurnPreparationTest.unchangedPreparationPreservesLiteralResultsAndDefaultOrdinaryCall',
    'me.rerere.rikkahub.service.DurableInboxTest.editingInsertionHeadBlocksLaterMatchingButNeverChangesTarget',
    'me.rerere.rikkahub.service.DurableInboxTest.insertionClaimAndModeArePersistedBeforeAcceptanceAndSurviveWriteFailure',
    'me.rerere.rikkahub.service.DurableInboxTest.insertionOvertakesOnlyWaitAndKeepsSameTokenSubmissionOrder',
    'me.rerere.rikkahub.service.DurableInboxTest.legacyJournalDefaultsToWaitAndInsertionRequiresOrdinaryReplyInput',
    'me.rerere.rikkahub.service.DurableInboxTest.restoredInsertionRemainsPausedAndFallsBackToOrdinaryFifoForNewToken',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.actualPreparationRejectsBranchChangeBeforeNewActionWithoutRetryingInput',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.actualPreparationStartsOnceOnlyAfterDurableNewUserAndChecksLiveHistory',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.budgetAndOldTokenCannotBeReusedByReplacement',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.changedEarlierSelectedMessagePreventsClaimEvenWithSameReplyTail',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.committedInsertionWithAckFailureNeverExposesEditableCopyOrNewRequest',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.exactCompressionCheckpointKeepsOldResultsOutsideFreshUserInput',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.historyChangeDuringWriteKeepsAcceptedReceiptButCannotStartFreshContext',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.oneActiveOwnerDurablyInsertsNewUserAfterCompletedReplyWithoutTakingWait',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.parkedApprovalKeepsTokenAndBudgetAcrossActualSuccessorOnly',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.precommitFailurePreservesCompletedHistoryAndUnwrittenInputForExplicitRecovery',
    'me.rerere.rikkahub.service.QueueInsertionSessionTest.stoppingAfterClaimNeverStartsAnotherRequestButSettlesOneReceipt',
}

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
        self.assertEqual({k:len(v) for k,v in REQUIRED.items()}, {'plugin-api': 2, 'plugin-core': 9, 'plugin-runtime': 33, 'host': 127, 'restore-journal': 768, 'common': 15, 'speech': 55, 'ai': 403, 'search': 115, 'oauth': 27, 'mediagen': 55, 'ui': 7, 'terminal': 144, 'document': 12, 'workspace': 82})
        self.assertEqual(sum(map(len,REQUIRED.values())), 1854)
        self.assertEqual(len(TASK2_QUEUE_IDENTITIES), 28)
        task2_search = {
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.all three subscription routes project exactly one native search without mutating models',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.disabled search does not enable an eligible subscription',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.ordinary and renamed providers are not classified as subscriptions',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.unavailable sign in and unsupported model declarations do not auto route',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.refreshable ordinary stored sign in retains routing metadata',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.api and account overwrite copies never borrow a subscription identity',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.explicit top level tools custom body keeps its original precedence',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.bound model switching restores original configured local search without saving projection',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.official enable stores the existing portable intent and off clears both flags',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.existing manual model search remains native without making portable external intent',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.stale picker target and account session changes reject old selection',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.local provider edit follows stable service identity only for current local route',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.missing configured service uses the original dispatch default without writing settings',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.ambiguous duplicate stored account identity is not automatically selected',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.changed model wire identity or raw search intent invalidates a picker snapshot',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.binding an automatic route stores only original flags and fallback uses current actual model',
            'me.rerere.ai.provider.providers.openai.SubscriptionSearchRequestTest.official chatgpt native search stays top level beside additional tools',
            'me.rerere.ai.provider.providers.openai.SubscriptionSearchRequestTest.codex native search stays beside ordinary top level functions',
            'me.rerere.ai.provider.providers.openai.SubscriptionSearchRequestTest.grok native search stays beside ordinary top level functions',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.automatic subscription requires the final actual wire model to equal its selected declaration',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.effective wire model identity rejects stale native choices and distinct unknown values',
            'me.rerere.rikkahub.data.model.ChatSearchRoutingTest.explicit manual native search and custom model body keep original precedence',
        }
        self.assertEqual(22,len(task2_search))
        self.assertTrue(task2_search <= set(i for group in REQUIRED.values() for i in group))
        self.assertTrue(TASK2_QUEUE_IDENTITIES <= set(i for group in REQUIRED.values() for i in group))
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);self.fixture(root)
            result=self.checked(root)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)

    def test_backup_and_restore_regressions_cannot_be_missing_from_required_reports(self):
        cases={
            'host': [i for i in REQUIRED['host'] if i.startswith('me.rerere.mod.BackupArchiveIntegrityTest.')]
                + ['me.rerere.mod.PluginArchiveTest.completeEmptyPluginsAreExplicitAndLegacyOrdinaryOmissionRemainsAbsent'],
            'restore-journal': [
                'me.rerere.rikkahub.data.sync.PendingRestoreTest.attachmentCategoryAliasIsNotAnActualAttachmentTarget',
                'me.rerere.rikkahub.data.sync.PendingRestoreTest.committedCleanupFailureDoesNotBlockStartupOrReplayRestore',
                'me.rerere.rikkahub.data.sync.PendingRestoreTest.repeatedSeparatorsAreNotDistinctCanonicalAttachmentNames',
            ],
        }
        self.assertEqual({k:len(v) for k,v in cases.items()},{'host':10,'restore-journal':3})
        for module,identities in cases.items():
            for identity in identities:
                with self.subTest(module=module,identity=identity),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[module]/filename
                    xml=ET.parse(path);suite=xml.getroot()
                    matching=[case for case in suite if case.get('classname')+'.'+case.get('name')==identity]
                    self.assertEqual(1,len(matching))
                    suite.remove(matching[0]);xml.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)

    def test_new_policy_market_and_account_cases_cannot_be_missing_from_required_reports(self):
        cases = {
            "plugin-runtime": [
                "me.rerere.mod.runtime.PermissionEditTest.stalePluginEditCannotOverwriteLatestGlobalOrOtherPluginSettings",
                "me.rerere.mod.runtime.PermissionEditTest.globalAndPluginDraftsAreSingleRevisionAndKeepTheirScope",
                "me.rerere.mod.runtime.PermissionEditTest.draftCannotBeAppliedToAnotherEngineWithSameRevision"
            ],
            "host": [
                "me.rerere.mod.CrashReportTest.nestedAndSuppressedExceptionsKeepTypesAndFramesNotExternalMessagesOrThread",
                "me.rerere.mod.MarketDownloadFallbackTest.primaryHttp403404503FallsBackToExistingVerifiedMirror",
                "me.rerere.mod.MarketDownloadFallbackTest.primaryAssetHttpFailureAlsoFallsBackToHistoryMatchedMirror",
                "me.rerere.mod.MarketDownloadFallbackTest.socketIOExceptionPreservesExistingFallbackAndHealthyPrimaryDoesNotUseMirror",
                "me.rerere.mod.MarketDownloadFallbackTest.wrongPrimaryDigestAndWrongCatalogIdentityNeverFallBack",
                "me.rerere.mod.MarketDownloadFallbackTest.invalidMetadataSourceTagOrMirrorBytesAreNotAcceptedAsValidPackage",
                "me.rerere.mod.MarketSourceEditTest.sixOrderedInteractionsUseLatestStoreNotOriginalVisibleSnapshot",
                "me.rerere.mod.MarketSourceEditTest.distinctCatalogInstancesSerializeGenuinelyConcurrentActions",
                "me.rerere.mod.MarketSourceEditTest.canonicalDuplicateDefaultAndEmptySourceRules",
                "me.rerere.mod.MarketSourceEditTest.deleteThenReaddAndReversedPublicationDoNotRestoreOldSnapshot",
                "me.rerere.mod.MarketSourceEditTest.sourceLimitAndFailedAtomicWriteDoNotCorruptPreviousState",
                "me.rerere.mod.MarketSourceEditTest.canceledCatalogLoadDoesNotBecomeCachedSuccessAndCurrentRepoGenerationIsBound",
                "me.rerere.mod.NormalCatalogCacheOrderTest.olderSameSourceRefreshMustNotReplaceLaterRefreshOfflineCache",
                "me.rerere.mod.NormalCatalogCacheOrderTest.failedNewerRefreshDoesNotSuppressPendingSuccessfulRefresh",
                "me.rerere.mod.NormalCatalogCacheOrderTest.cancelledNewerRefreshDoesNotSuppressPendingSuccessfulRefresh",
                "me.rerere.mod.NormalCatalogCacheOrderTest.newerFailureAndCancellationDoNotForgetCommittedLaterResponse",
                "me.rerere.mod.NormalCatalogCacheOrderTest.newerFailedCacheWriteDoesNotSuppressOlderSuccessfulWrite",
                "me.rerere.mod.NormalCatalogCacheOrderTest.otherRepositoryAndOtherHomeDoNotSuppressPendingCommit",
                "me.rerere.mod.NormalCatalogCacheOrderTest.equivalentHomePathsShareTheSameCacheOrdering",
                "me.rerere.mod.NormalCatalogCacheOrderTest.ordinarySequentialCacheAndMalformedCatalogFallbackRemainUnchanged"
            ],
            "restore-journal": [
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.accountGenerationIsOptionalInLegacyDataAndRoundTripsLocally",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.discardedOldRotationCannotSupplyAnotherAccountsRevocation",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.explicitOldLogoutUsesItsOwnRotationAndDoesNotClearNewLogin",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.oldQueuedRefreshDoesNotFollowNewLoginModeAfterFirstResponse",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.removedAccountNeverRefreshesOldProviderSnapshot",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.sameAccountReloginChangesGenerationButRotationKeepsCurrentGeneration",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.staleDisplayedLogoutDoesNotClearCurrentCodexAndCodexRemainsLocalOnly",
                "me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest.staleRouteOrAccountSnapshotCannotBorrowCurrentCredentials"
            ]
        }
        self.assertEqual({k:len(v) for k,v in cases.items()},{'plugin-runtime':3,'host':20,'restore-journal':8})
        for module,identities in cases.items():
            self.assertTrue(set(identities)<=set(REQUIRED[module]))
            for identity in identities:
                with self.subTest(module=module,identity=identity),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[module]/filename
                    xml=ET.parse(path);suite=xml.getroot()
                    matching=[case for case in suite if case.get('classname')+'.'+case.get('name')==identity]
                    self.assertEqual(1,len(matching))
                    suite.remove(matching[0]);xml.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)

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
                                ('restore-journal','TEST-PendingRestoreTest.xml'),('ai','TEST-fixture.xml'),('search','TEST-fixture.xml'),('oauth','TEST-fixture.xml'),('mediagen','TEST-fixture.xml'),('ui','TEST-fixture.xml'),('terminal','TEST-fixture.xml'),('document','TEST-fixture.xml'),('workspace','TEST-fixture.xml')]:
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
    def fixture_sources(self,root):
        """Synthetic equivalent declarations only; preserve real review schema,
        partition and owner while binding hashes to this fixture's own bytes."""
        reviewed=copy.deepcopy(gate.REVIEWED)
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
                raw=path.relative_to(root).as_posix()
                rec=reviewed['sources'].get(raw)
                if rec:
                    methods+= [identity[len(owner)+1:] for identity in rec['held']]
                    if rec['language']=='java':
                        # Ordinary JVM Java syntax: JUnit3 test-prefixed methods
                        # or JUnit4 annotated methods. Disabled methods are plain.
                        if all(name.startswith('test') for name in methods):
                            intro=f'package {package};\nimport junit.framework.TestCase;\npublic class {cls} extends TestCase {{\n'
                            decl=''.join(f'    public void {method}() {{}}\n' for method in methods)
                        else:
                            intro=f'package {package};\nimport org.junit.Test;\npublic class {cls} {{\n'
                            decl=''.join(f'    @Test public void {method}() {{}}\n' for method in methods)
                        decl+=''.join(f'    public void {identity[len(owner)+1:]}() {{}}\n' for identity in rec['disabled'])
                        path.write_text(intro+decl+'}\n')
                        rec['source_sha256']=hashlib.sha256(path.read_bytes()).hexdigest()
                        continue
                ordinary=[];labels=set()
                for method in methods:
                    parameterized=re.fullmatch(r'(.+)\[([a-z0-9/\-]+)\]',method)
                    if parameterized:
                        ordinary.append(parameterized.group(1));labels.add(parameterized.group(2))
                    else:
                        ordinary.append(method)
                declarations=''.join(f'    @Test fun {chr(96)}{method}{chr(96)}() {{}}\n' for method in sorted(set(ordinary)))
                runner='@RunWith(Parameterized::class)\n' if labels else ''
                factory=''
                if labels:
                    rows=''.join(f'        Case("{label}", "fixture"),\n' for label in sorted(labels))
                    factory='    @JvmStatic @Parameterized.Parameters(name="{0}") fun all(): List<Array<Case>> = listOf(\n'+rows+'    ).map{arrayOf(it)}\n'
                path.write_text(f'package {package}\n{runner}class {cls} {{\n{factory}{declarations}}}\n')
                if rec:
                    rec['source_sha256']=hashlib.sha256(path.read_bytes()).hexdigest()
        for raw in reviewed['java_helpers']:
            path=root/raw
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_text('package com.termux.terminal;\nimport junit.framework.TestCase;\npublic abstract class TerminalTestCase extends TestCase {}\n')
            reviewed['java_helpers'][raw]=hashlib.sha256(path.read_bytes()).hexdigest()
        return reviewed

    def test_source_inventory_rejects_a_new_omitted_test_and_preserves_backticks(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            fixture=self.fixture_sources(root)
            with patch.object(gate,'REVIEWED',fixture):
                gate.verify_source_inventory(root)
                commands=gate.selected_commands(root)
                self.assertEqual(len({command[1] for command in commands}),len(commands))
                app=next(command for command in commands if command[1]==':app:testGithubDebugUnitTest')
                self.assertEqual(set(app[3::2]),{
                    'me.rerere.rikkahub.ShareSheetTest',
                    'me.rerere.rikkahub.ui.components.ai.completion.ExtensionCompletionProviderModeTest',
                    'me.rerere.rikkahub.data.ai.BackgroundTextGenerationParamsTest',
                    'me.rerere.rikkahub.data.ai.TransformNewPartsTest',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.consent is requested again after plan usage was declined',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.first sign in registers under the app name',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.host id is generated once per device',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.later sign in reuses the issued client',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.malformed jwt yields null payload',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.plan usage follows the granted scopes',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.preserveCredential leaves api key providers untouched',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.refresh keeps the refresh token when no replacement is returned',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.ui edits keep the stored credential and registration',
                    'me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest.validSyntheticIdTokenVerifiesMatchingRegistration',
                    'me.rerere.rikkahub.data.ai.account.GrokAuthTest',
                    'me.rerere.rikkahub.data.ai.account.ProviderAccountManagerTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpSkillTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpToolNameTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpToolSchemaTest',
                    'me.rerere.rikkahub.data.ai.prompts.MemoryPromptTest',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.following next offset returns the whole text',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.long documents are previewed only when they can be read later',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.offset past the end reports the length',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.reading does not split surrogate pairs',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.search continues from next offset',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.search matches across line breaks but not as a regex',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.search reports page and usable offsets',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.short documents are inlined unchanged',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsTest.tool is only offered when there is a long document',
                    'me.rerere.rikkahub.data.ai.tools.ExternalWebSearchTest',
                    'me.rerere.rikkahub.data.ai.tools.McpSkillToolsTest.mcp skill is loaded from its server and tagged with the origin',
                    'me.rerere.rikkahub.data.ai.tools.McpSkillToolsTest.server argument is only offered when mcp skills exist',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.a version conflict returns the latest content so the edit can be retried',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.a written file can be read back and edited with the returned version',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.editing a missing file points to creating it',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.memory_delete removes the file and memory_list reflects it',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.memory_read accepts a single path string',
                    'me.rerere.rikkahub.data.ai.tools.MemoryToolsTest.ordinary numbers are not mistaken for card or ID numbers',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.action name is read from complete input only',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.observe lists elements on the grid',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.scroll down moves the finger up',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.tap by grid coordinates converts to pixels',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.tap on element hits its center in pixels while overlays yield',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.type with submit sets text then presses enter',
                    'me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest.waits for a service that is still connecting',
                    'me.rerere.rikkahub.data.ai.tools.SearchToolsTest',
                    'me.rerere.rikkahub.data.ai.tools.SkillsToolsTest.use_skill reads metadata directory when display name differs',
                    'me.rerere.rikkahub.data.ai.tools.TextReplacersTest',
                    'me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformerTest',
                    'me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformerTest',
                    'me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformerTest',
                    'me.rerere.rikkahub.data.datastore.FindProviderTest',
                    'me.rerere.rikkahub.data.datastore.PreferenceStoreV5MigrationTest',
                    'me.rerere.rikkahub.data.datastore.ProviderCategoryTest',
                    'me.rerere.rikkahub.data.datastore.SettingsFieldsTest',
                    'me.rerere.rikkahub.data.datastore.SettingsStoreTest',
                    'me.rerere.rikkahub.data.db.fts.FtsMatchQueryTest',
                    'me.rerere.rikkahub.data.db.migrations.Migration_27_28_Test',
                    'me.rerere.rikkahub.data.export.MemorySerializerTest',
                    'me.rerere.rikkahub.data.files.DocumentReaderTest',
                    'me.rerere.rikkahub.data.model.AssistantWorkspacesTest',
                    'me.rerere.rikkahub.data.model.ChatSearchRoutingTest',
                    'me.rerere.rikkahub.data.model.ConversationContextTokensTest',
                    'me.rerere.rikkahub.data.model.ConversationForkTest',
                    'me.rerere.rikkahub.data.model.ConversationModelSnapshotTest',
                    'me.rerere.rikkahub.data.model.ConversationPreviewTest',
                    'me.rerere.rikkahub.data.model.ConversationUpsertMessageTest',
                    'me.rerere.rikkahub.data.model.GenerationPhaseTest',
                    'me.rerere.rikkahub.data.model.MediaCreationTest',
                    'me.rerere.rikkahub.data.model.MemoryFileTest',
                    'me.rerere.rikkahub.data.model.WorkspaceStorageMountTest.aliasesFollowCurrentUser',
                    'me.rerere.rikkahub.data.model.WorkspaceStorageMountTest.normalizesSharedStorageAliases',
                    'me.rerere.rikkahub.data.remote.ModelsDevAssetTest',
                    'me.rerere.rikkahub.data.remote.ProxyConfigTest',
                    'me.rerere.rikkahub.data.skills.BuiltinSkillsTest',
                    'me.rerere.rikkahub.data.skills.SkillValidatorTest.missing name or description is rejected',
                    'me.rerere.rikkahub.data.skills.SkillValidatorTest.non-string name is rejected',
                    'me.rerere.rikkahub.data.skills.SkillValidatorTest.valid skill returns its name',
                    'me.rerere.rikkahub.data.sync.PendingRestoreTest',
                    'me.rerere.rikkahub.data.sync.importer.ChatboxImporterTest',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.does not import descendants or attachments outside the selected branch',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.imports only the current branch without alternatives or other continuations',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.imports text reasoning searches and attachments with session metadata',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.rejects unsupported formats and invalid parent graphs',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.retains missing file names and imports documents',
                    'me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest.skips empty sessions',
                    'me.rerere.rikkahub.data.sync.s3.AwsSignatureV4Test',
                    'me.rerere.rikkahub.service.BackgroundShellLogTailTest',
                    'me.rerere.rikkahub.service.ChatFloatingTrackerTest',
                    'me.rerere.rikkahub.ui.components.message.MarkdownParagraphsTest',
                    'me.rerere.rikkahub.ui.components.ui.QRCodeDecoderTest',
                    'me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceSandboxEditorStateTest',
                    'me.rerere.rikkahub.ui.pages.setting.ProxyConnectionProbeTest',
                    'me.rerere.rikkahub.ui.pages.setting.components.ProviderConfigureConvertToTest',
                    'me.rerere.rikkahub.utils.AIIconMatcherTest',
                    'me.rerere.rikkahub.utils.ChatUtilTest',
                    'me.rerere.rikkahub.utils.DiffUtilsTest',
                    'me.rerere.rikkahub.utils.MarkdownUtilsTest',
                    'me.rerere.rikkahub.utils.StringUtilsTest',
                    'me.rerere.rikkahub.utils.SurrogateUtilsTest',
                    'me.rerere.rikkahub.utils.UpdateCheckerRecoveryTest',
                    'me.rerere.rikkahub.utils.VersionTest',
                    'me.rerere.rikkahub.web.WebJwtTest.accepts tokens issued by java-jwt before the migration',
                    'me.rerere.rikkahub.web.WebJwtTest.verifies a token it signed',
                    'me.rerere.rikkahub.data.ai.ChatPluginModeTest',
                    'me.rerere.rikkahub.data.ai.CompressionSummaryTest',
                    'me.rerere.rikkahub.data.ai.ContinuationHintTest',
                    'me.rerere.rikkahub.data.ai.MemoryConsolidationSchedulerTest',
                    'me.rerere.rikkahub.data.ai.MemoryConsolidatorTest',
                    'me.rerere.rikkahub.data.ai.ToolApprovalReviewerTest.many tool calls do not push out what the user said',
                    'me.rerere.rikkahub.data.ai.ToolApprovalReviewerTest.only a verdict alone on the last line grants approval',
                    'me.rerere.rikkahub.data.ai.ToolApprovalReviewerTest.reason is the reply without thinking and verdict',
                    'me.rerere.rikkahub.data.ai.ToolApprovalReviewerTest.transcript leaves out tool outputs and checkpoints',
                    'me.rerere.rikkahub.data.ai.TranslationStreamTest',
                    'me.rerere.rikkahub.data.ai.UsageRecorderTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpBasicSettingsTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpConnectionKeyTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpIconTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpServerInfoTest',
                    'me.rerere.rikkahub.data.ai.mcp.McpToolSelectionTest',
                    'me.rerere.rikkahub.data.ai.tools.DocumentToolsOrdinarySelectionTest',
                    'me.rerere.rikkahub.data.ai.tools.RemoteWorkspacePathMetadataTest',
                    'me.rerere.rikkahub.data.ai.tools.SkillsToolsOrdinaryOriginTest',
                    'me.rerere.rikkahub.data.ai.tools.WorkspaceTargetsTest',
                    'me.rerere.rikkahub.data.ai.tools.local.JavascriptToolTest.bounds logs and output',
                    'me.rerere.rikkahub.data.ai.tools.local.JavascriptToolTest.preserves completion values and logs',
                    'me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformerTest',
                    'me.rerere.rikkahub.data.datastore.PreferenceStoreV4MigrationTest',
                    'me.rerere.rikkahub.data.model.ConversationCheckpointTest',
                    'me.rerere.rikkahub.data.model.ConversationConfigTest',
                    'me.rerere.rikkahub.data.model.ConversationMessagesTest',
                    'me.rerere.rikkahub.data.model.ConversationToolCallsTest',
                    'me.rerere.rikkahub.data.model.ReferenceRegexTest',
                    'me.rerere.rikkahub.data.remote.RemoteFileStoreTest',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryOrdinaryImportTest',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.a title in the frontmatter takes precedence over the file name',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.an oversized file can shrink but not grow',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.append adds a line break when the file does not end with one',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.creating a file that already exists returns the current content',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.delete checks the version and removes the file',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.description and aliases come from the frontmatter',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.editing a missing file reports that it does not exist',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.files are grouped by directory with profile and preferences first',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.import keeps files that exceed the write limit',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.memory stores are isolated and can be copied',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.paths without a leading slash are normalized',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.replace is rejected when old_str matches nothing or several places',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.replacing a whole line with nothing removes the line',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.replacing part of a line keeps the rest of the line',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.the stated marker is hidden from the displayed body',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.titles are derived from the file name',
                    'me.rerere.rikkahub.data.repository.MemoryRepositoryTest.writing with a stale version is rejected and a fresh version succeeds',
                    'me.rerere.rikkahub.data.skills.SkillPathsOrdinaryResolutionTest',
                    'me.rerere.rikkahub.data.skills.SkillPathsTest.parse returns empty frontmatter for malformed YAML',
                    'me.rerere.rikkahub.data.skills.SkillPathsTest.parse supports CRLF frontmatter',
                    'me.rerere.rikkahub.data.skills.SkillPathsTest.parse supports YAML syntax',
                    'me.rerere.rikkahub.service.ConversationInboxTest',
                    'me.rerere.rikkahub.service.ConversationSessionManagerTest',
                    'me.rerere.rikkahub.service.ConversationSessionTest',
                    'me.rerere.rikkahub.service.DurableInboxRevisionTest',
                    'me.rerere.rikkahub.service.DurableInboxSessionTest',
                    'me.rerere.rikkahub.service.DurableInboxTest',
                    'me.rerere.rikkahub.service.QueueInsertionSessionTest',
                    'me.rerere.rikkahub.service.QueuedAttachmentCleanupTest',
                    'me.rerere.rikkahub.service.QueuedEditSaveTest',
                    'me.rerere.rikkahub.ui.floating.FloatingChatUiStateTest',
                    'me.rerere.rikkahub.ui.hooks.ChatInputStateTest',
                    'me.rerere.rikkahub.ui.pages.chat.VoiceSessionControllerTest',
                    'me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceErrorTest',
                })
                source=root/'mod/host/src/test/PackageTest.kt'
                original=source.read_text()
                source.write_text(original.replace('\n}', '\n    @Test fun newUnregisteredTest() {}\n}'))
                with self.assertRaisesRegex(ValueError,'inventory differs'):
                    gate.verify_source_inventory(root)
                source.write_text(original.replace('@Test fun', '@Test private fun',1))
                with self.assertRaisesRegex(ValueError,'Unsupported test declaration'):
                    gate.verify_source_inventory(root)

    def test_selected_variants_have_agp_9_4_host_tests_and_exact_xml_roots(self):
        # AGP 9.4.1 BooleanOption/VariantManager enable host unit tests only
        # for the tested (debug) build type by default. AI intentionally tests
        # release, where BuildConfig.DEBUG is false and Android log calls are
        # absent from the ordinary provider request path.
        expected={
            'restore-journal': ':app:testGithubDebugUnitTest',
            'common': ':common:testDebugUnitTest',
            'speech': ':speech:testDebugUnitTest',
            'ai': ':ai:testReleaseUnitTest',
            'search': ':search:testDebugUnitTest',
            'oauth': ':oauth:testDebugUnitTest',
            'mediagen': ':mediagen:testDebugUnitTest',
            'ui': ':ui:testDebugUnitTest',
            'terminal': ':terminal:testDebugUnitTest',
            'document': ':document:testDebugUnitTest',
            'workspace': ':workspace:testDebugUnitTest',
        }
        option='-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false'
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            fixture=self.fixture_sources(root)
            with patch.object(gate,'REVIEWED',fixture):
                commands=gate.selected_commands(root)
            self.assertEqual(len(commands),len(expected))
            self.assertEqual(gate.TASKS,expected)
            actual={command[1]:command for command in commands}
            self.assertEqual(set(actual),set(expected.values()))
            for module,task in expected.items():
                command=actual[task]
                module_path=Path(*task.split(':')[1:-1])
                self.assertEqual(gate.REPORT_ROOTS[module],module_path/'build/test-results'/task.split(':')[-1])
                args=command[2:]
                # Model the documented registration prerequisite, not a
                # substitute for invoking real Android Gradle tasks in CI.
                opts=[x for x in args if x.startswith('-P')]
                self.assertEqual(opts,[option] if module=='ai' else [],module)
                if module=='ai':
                    self.assertIn(option,args)
                filters=[x for x in args if not x.startswith('-P')]
                expected_filters={split_identity(i)[0] for i in REQUIRED[module]}
                for rec in fixture['sources'].values():
                    if rec['module']!=module:
                        continue
                    expected_filters.remove(rec['owner'])
                    expected_filters.update(rec['selected'])
                    self.assertNotIn(rec['owner'],filters)
                    self.assertFalse(set(rec['held']+rec['disabled'])&set(filters))
                self.assertEqual(len(filters),2*len(expected_filters),module)
                self.assertTrue(all(x=='--tests' for x in filters[::2]),module)
                self.assertEqual(set(filters[1::2]),expected_filters,module)
            for module in gate.MODS:
                self.assertEqual(gate.REPORT_ROOTS[module],Path('mod')/module/'build/test-results/testDebugUnitTest')
        # A complete AI report from debug cannot satisfy the selected
        # release variant's exact XML gate.
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);self.fixture(root)
            release=root/gate.REPORT_ROOTS['ai']
            release.rename(release.with_name('testDebugUnitTest'))
            wrong=self.checked(root)
            self.assertNotEqual(wrong.returncode,0)
            self.assertIn('JVM FAILURE required test missing/duplicated ai',wrong.stdout)
            release.with_name('testDebugUnitTest').rename(release)
            self.assertEqual(self.checked(root).returncode,0)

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

    def test_literal_deprecation_suppression_keeps_original_identity_and_unknown_shape_rejects(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'MigrationTest.kt'
            original='package example\nclass MigrationTest {\n    @Test\n    @Suppress("DEPRECATION")\n    fun `historical record round trip`() {}\n    @Test fun ordinary() {}\n}\n'
            path.write_text(original)
            self.assertEqual(gate.source_test_ids(path),[
                'example.MigrationTest.historical record round trip','example.MigrationTest.ordinary'])
            for replacement in ('@Suppress("OTHER")','@Ignore','@Unknown'):
                path.write_text(original.replace('@Suppress("DEPRECATION")',replacement))
                with self.assertRaisesRegex(ValueError,'Unsupported test declaration'):
                    gate.source_test_ids(path)

    def test_native_baseline_added_classes_remain_required_per_exact_identity(self):
        # All newly selected native presentation/model/text classes are actual
        # JUnit report requirements, not just source counts.
        selected = {
            'ai': {
                'NoticesTest','ModelFilterTest','MessageMetadataTest','MessageNoticeTest',
                'MessageUploadValidationTest','MessageVisibilityTest','UIMessagePartTest',
                'UIMessageSerializationTest','MessageToolMigrationTest','ToolApprovalStateTest','JsonTest',
            },
            'restore-journal': {
                'FtsMatchQueryTest','MarkdownParagraphsTest','DiffUtilsTest','StringUtilsTest',
                'SurrogateUtilsTest','VersionTest',
            },
            'ui': {'DiffViewTest'},
        }
        for module, classes in selected.items():
            by_owner={}
            for identity in REQUIRED[module]:
                owner,name=split_identity(identity)
                if owner.rsplit('.',1)[-1] in classes:
                    by_owner.setdefault(owner,name)
            self.assertEqual({owner.rsplit('.',1)[-1] for owner in by_owner},classes)
            for owner,name in by_owner.items():
                with self.subTest(module=module,owner=owner), tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[module]/filename
                    report=ET.parse(path);suite=report.getroot()
                    found=[case for case in suite if case.get('classname')==owner and case.get('name')==name]
                    self.assertEqual(len(found),1)
                    suite.remove(found[0]);report.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)

    def test_reviewed_additional_native_classes_and_exact_reports(self):
        import hashlib
        expected = {
            "ai": {
                "me.rerere.ai.provider.providers.google.GoogleToolSchemaTest": 2,
                "me.rerere.ai.provider.providers.openai.ChatCompletionsStreamDecoderNullTest": 2,
                "me.rerere.ai.registry.ModelRegistryTest": 14,
                "me.rerere.ai.registry.ModelsDevCatalogTest": 7,
                "me.rerere.ai.ui.StreamChunkHandlerTest": 7,
                "me.rerere.ai.util.FileEncoderExifTransformTest": 7
            },
            "restore-journal": {
                "me.rerere.rikkahub.data.ai.BackgroundTextGenerationParamsTest": 1,
                "me.rerere.rikkahub.data.ai.TransformNewPartsTest": 2,
                "me.rerere.rikkahub.data.ai.mcp.McpToolNameTest": 4,
                "me.rerere.rikkahub.data.ai.prompts.MemoryPromptTest": 5,
                "me.rerere.rikkahub.data.ai.tools.ExternalWebSearchTest": 5,
                "me.rerere.rikkahub.data.ai.tools.SearchToolsTest": 2,
                "me.rerere.rikkahub.data.ai.tools.TextReplacersTest": 14,
                "me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformerTest": 7,
                "me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformerTest": 10,
                "me.rerere.rikkahub.data.datastore.ProviderCategoryTest": 2,
                "me.rerere.rikkahub.data.db.migrations.Migration_27_28_Test": 2,
                "me.rerere.rikkahub.data.export.MemorySerializerTest": 2,
                "me.rerere.rikkahub.data.files.DocumentReaderTest": 10,
                "me.rerere.rikkahub.data.model.AssistantWorkspacesTest": 5,
                "me.rerere.rikkahub.data.model.ConversationContextTokensTest": 5,
                "me.rerere.rikkahub.data.model.ConversationModelSnapshotTest": 4,
                "me.rerere.rikkahub.data.model.ConversationUpsertMessageTest": 4,
                "me.rerere.rikkahub.data.model.GenerationPhaseTest": 4,
                "me.rerere.rikkahub.data.model.MemoryFileTest": 8,
                "me.rerere.rikkahub.data.remote.ModelsDevAssetTest": 1,
                "me.rerere.rikkahub.data.skills.BuiltinSkillsTest": 2,
                "me.rerere.rikkahub.data.sync.importer.ChatboxImporterTest": 1,
                "me.rerere.rikkahub.service.BackgroundShellLogTailTest": 4,
                "me.rerere.rikkahub.service.ChatFloatingTrackerTest": 8,
                "me.rerere.rikkahub.ui.components.ui.QRCodeDecoderTest": 2,
                "me.rerere.rikkahub.utils.AIIconMatcherTest": 5,
                "me.rerere.rikkahub.utils.ChatUtilTest": 2
            }
        }
        observed=[]
        for module,folded in expected.items():
            for owner,count in folded.items():
                ids=sorted(i for i in REQUIRED[module] if i.startswith(owner+'.'))
                self.assertEqual(count,len(ids),owner)
                observed.extend(ids)
                with self.subTest(module=module,owner=owner),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[module]/filename
                    xml=ET.parse(path);suite=xml.getroot()
                    chosen=ids[0]
                    cases=[case for case in suite if case.get('classname')+'.'+case.get('name')==chosen]
                    self.assertEqual(1,len(cases));suite.remove(cases[0]);xml.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)
        self.assertEqual(160,len(observed))
        self.assertEqual("a0d27aee53de6d8ba0cc4852061076068532146d575c5c0564bb1a6564ee9f1d",hashlib.sha256(('\n'.join(sorted(observed))+'\n').encode()).hexdigest())

    def test_reviewed_literal_transport_classes_and_exact_reports(self):
        import hashlib
        expected = {
            "ai": {
                "me.rerere.ai.provider.providers.ProviderMessageGroupingTest": 15,
                "me.rerere.ai.provider.providers.chatgpt.CodexEventStreamTest": 1,
                "me.rerere.ai.provider.providers.claude.ClaudePromptCacheRequestTest": 6,
                "me.rerere.ai.provider.providers.claude.ClaudeServerToolTest": 10,
                "me.rerere.ai.provider.providers.claude.ClaudeThinkingReplayTest": 5,
                "me.rerere.ai.provider.providers.google.GoogleThinkingConfigTest": 2,
                "me.rerere.ai.provider.providers.google.GoogleThoughtSignaturePartTest": 5,
                "me.rerere.ai.provider.providers.google.GoogleToolCombinationTest": 4,
                "me.rerere.ai.provider.providers.openai.ChatCompletionsMistralContentTest": 3,
                "me.rerere.ai.provider.providers.openai.ChatCompletionsMoonshotRequestTest": 3,
                "me.rerere.ai.provider.providers.openai.ChatCompletionsToolSchemaTest": 1,
                "me.rerere.ai.provider.providers.openai.ChatCompletionsUsageParsingTest": 1,
                "me.rerere.ai.provider.providers.openai.ResponseApiStreamDecoderTest": 14
            },
            "restore-journal": {
                "me.rerere.rikkahub.ShareSheetTest": 9,
                "me.rerere.rikkahub.data.ai.mcp.McpSkillTest": 2,
                "me.rerere.rikkahub.data.ai.mcp.McpToolSchemaTest": 6,
                "me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformerTest": 8,
                "me.rerere.rikkahub.data.datastore.FindProviderTest": 2,
                "me.rerere.rikkahub.data.model.ConversationForkTest": 7,
                "me.rerere.rikkahub.data.model.ConversationPreviewTest": 5,
                "me.rerere.rikkahub.data.model.MediaCreationTest": 11,
                "me.rerere.rikkahub.data.remote.ProxyConfigTest": 5,
                "me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceSandboxEditorStateTest": 4,
                "me.rerere.rikkahub.utils.MarkdownUtilsTest": 10
            }
        }
        observed=[]
        for module,folded in expected.items():
            for owner,count in folded.items():
                ids=sorted(i for i in REQUIRED[module] if i.startswith(owner+'.'))
                self.assertEqual(count,len(ids),owner);observed.extend(ids)
                with self.subTest(module=module,owner=owner),tempfile.TemporaryDirectory() as directory:
                    root=Path(directory);self.fixture(root)
                    filename='TEST-PendingRestoreTest.xml' if module=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[module]/filename
                    xml=ET.parse(path);suite=xml.getroot()
                    chosen=ids[0]
                    cases=[case for case in suite if case.get('classname')+'.'+case.get('name')==chosen]
                    self.assertEqual(1,len(cases));suite.remove(cases[0]);xml.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)
        self.assertEqual(139,len(observed))
        self.assertEqual("0d1e7fac1aa639f485d18f76311918957e421fed3c71b438f3e596935179a2d8",hashlib.sha256(('\n'.join(sorted(observed))+'\n').encode()).hexdigest())

    def test_terminal_pdf_and_reviewed_account_source_gate_keeps_exact_identity_set(self):
        owners = {
            "com.termux.terminal.ByteQueueTest": 4,
            "com.termux.terminal.ControlSequenceIntroducerTest": 6,
            "com.termux.terminal.CursorAndScreenTest": 13,
            "com.termux.terminal.DecSetTest": 3,
            "com.termux.terminal.DeviceControlStringTest": 3,
            "com.termux.terminal.HistoryTest": 2,
            "com.termux.terminal.KeyHandlerTest": 2,
            "com.termux.terminal.LocalPtyTransportTest": 4,
            "com.termux.terminal.OperatingSystemControlTest": 7,
            "com.termux.terminal.RectangularAreasTest": 8,
            "com.termux.terminal.ResizeTest": 13,
            "com.termux.terminal.ScreenBufferTest": 5,
            "com.termux.terminal.ScrollRegionTest": 14,
            "com.termux.terminal.TerminalRowTest": 16,
            "com.termux.terminal.TerminalSessionTest": 2,
            "com.termux.terminal.TerminalTest": 17,
            "com.termux.terminal.TextStyleTest": 5,
            "com.termux.terminal.UnicodeInputTest": 11,
            "com.termux.terminal.WcWidthTest": 9,
            "me.rerere.ui.crop.ImageCropStateTest": 2,
            "me.rerere.rikkahub.data.ai.tools.McpSkillToolsTest": 2,
            "me.rerere.rikkahub.data.model.WorkspaceStorageMountTest": 2,
            "me.rerere.rikkahub.data.skills.SkillValidatorTest": 3,
            "me.rerere.rikkahub.data.ai.tools.DocumentToolsTest": 9,
            "me.rerere.rikkahub.data.ai.tools.MemoryToolsTest": 6,
            "me.rerere.rikkahub.data.ai.tools.PhoneUseToolTest": 7,
            "me.rerere.rikkahub.data.ai.tools.SkillsToolsTest": 1,
            "me.rerere.rikkahub.data.sync.importer.DeepSeekImporterTest": 6,
            "me.rerere.document.pdf.PdfParserTest": 12,
            "me.rerere.ai.provider.QuotaQueryRunnerTest": 7,
            "me.rerere.rikkahub.data.ai.account.ChatGPTAuthTest": 10,
            "me.rerere.rikkahub.data.ai.account.GrokAuthTest": 3,
            "me.rerere.rikkahub.data.datastore.PreferenceStoreV5MigrationTest": 7,
            "me.rerere.rikkahub.data.datastore.SettingsFieldsTest": 7,
            "me.rerere.rikkahub.data.datastore.SettingsStoreTest": 13,
            "me.rerere.rikkahub.data.sync.s3.AwsSignatureV4Test": 7,
            "me.rerere.rikkahub.ui.pages.setting.components.ProviderConfigureConvertToTest": 7,
            "me.rerere.rikkahub.web.WebJwtTest": 2
        }
        identities=[i for group in REQUIRED.values() for i in group if i.rsplit('.',1)[0] in owners]
        self.assertEqual(owners,{owner:sum(i.startswith(owner+'.') for i in identities) for owner in owners})
        self.assertEqual(257,len(identities))
        self.assertEqual('79e3d49daa275d654786008dd72b2ae4fbc74fddd63ee3f4676159303e972787',hashlib.sha256(('\n'.join(sorted(identities))+'\n').encode()).hexdigest())
        for rec in gate.REVIEWED['sources'].values():
            for forbidden in rec['held']+rec['disabled']:
                with self.subTest(forbidden=forbidden),tempfile.TemporaryDirectory() as tmp:
                    root=Path(tmp);self.fixture(root)
                    name='TEST-PendingRestoreTest.xml' if rec['module']=='restore-journal' else 'TEST-fixture.xml'
                    path=root/FOLDERS[rec['module']]/name
                    xml=ET.parse(path)
                    cls,method=split_identity(forbidden)
                    ET.SubElement(xml.getroot(),'testcase',classname=cls,name=method)
                    xml.write(path)
                    self.assertNotEqual(self.checked(root).returncode,0)

    def test_b5_reviewed_native_and_standalone_positive_exact_cohorts(self):
        added_owners = {
            "me.rerere.ai.agent.AgentLoopTest": 27,
            "me.rerere.ai.provider.providers.claude.ClaudeSyntheticProtocolInvariantTest": 2,
            "me.rerere.ai.provider.providers.google.GoogleSyntheticProtocolInvariantTest": 3,
            "me.rerere.ai.provider.providers.openai.ChatCompletionsSyntheticProtocolInvariantTest": 2,
            "me.rerere.ai.provider.providers.openai.ResponseSyntheticProtocolInvariantTest": 2,
            "me.rerere.ai.util.SseFailureTest": 6,
            "me.rerere.rikkahub.data.ai.MemoryConsolidationSchedulerTest": 24,
            "me.rerere.rikkahub.data.ai.MemoryConsolidatorTest": 13,
            "me.rerere.rikkahub.data.ai.ToolApprovalReviewerTest": 4,
            "me.rerere.rikkahub.data.ai.UsageRecorderTest": 4,
            "me.rerere.rikkahub.data.ai.mcp.McpBasicSettingsTest": 3,
            "me.rerere.rikkahub.data.ai.mcp.McpConnectionKeyTest": 3,
            "me.rerere.rikkahub.data.ai.mcp.McpIconTest": 3,
            "me.rerere.rikkahub.data.ai.mcp.McpServerInfoTest": 5,
            "me.rerere.rikkahub.data.ai.tools.DocumentToolsOrdinarySelectionTest": 1,
            "me.rerere.rikkahub.data.ai.tools.SkillsToolsOrdinaryOriginTest": 1,
            "me.rerere.rikkahub.data.ai.tools.WorkspaceTargetsTest": 6,
            "me.rerere.rikkahub.data.ai.tools.local.JavascriptToolTest": 2,
            "me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformerTest": 36,
            "me.rerere.rikkahub.data.datastore.PreferenceStoreV4MigrationTest": 4,
            "me.rerere.rikkahub.data.model.ConversationConfigTest": 14,
            "me.rerere.rikkahub.data.model.ConversationMessagesTest": 11,
            "me.rerere.rikkahub.data.model.ConversationToolCallsTest": 6,
            "me.rerere.rikkahub.data.remote.RemoteFileStoreTest": 12,
            "me.rerere.rikkahub.data.repository.MemoryRepositoryOrdinaryImportTest": 1,
            "me.rerere.rikkahub.data.repository.MemoryRepositoryTest": 17,
            "me.rerere.rikkahub.data.skills.SkillPathsOrdinaryResolutionTest": 1,
            "me.rerere.rikkahub.data.skills.SkillPathsTest": 3,
            "me.rerere.rikkahub.ui.floating.FloatingChatUiStateTest": 4,
            "me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceErrorTest": 2,
            "me.rerere.ui.webview.WebViewContentCacheTest": 2,
            "me.rerere.workspace.ExampleUnitTest": 9,
            "me.rerere.workspace.LocalWorkspaceBackendTest": 5,
            "me.rerere.workspace.RootfsInstallerTest": 2,
            "me.rerere.workspace.RootfsPathResolutionTest": 7,
            "me.rerere.workspace.SymlinkDeletionTest": 1,
            "me.rerere.workspace.WorkspaceLayoutTest": 2,
            "me.rerere.workspace.WorkspaceOrdinaryLocalOperationsTest": 3,
            "me.rerere.workspace.sandbox.SandboxSessionsTest": 27,
            "me.rerere.workspace.ssh.SshJumpHostTest": 5,
            "me.rerere.workspace.ssh.SshOrdinaryDirectoryRoundTripTest": 1,
            "me.rerere.workspace.ssh.SshWorkspaceBackendTest": 20
        }
        # Preserve the exact historical B5 cohort; later ordinary methods are separately required above.
        added = sorted(i for group in REQUIRED.values() for i in group
                       if split_identity(i)[0] in added_owners and i not in TASK2_QUEUE_IDENTITIES)
        self.assertEqual(added_owners,{owner:sum(split_identity(i)[0]==owner for i in added) for owner in added_owners})
        self.assertEqual(306,len(added))
        self.assertEqual('439baa49946fe7f31eda3ba3b3abce3997392e0912ca31b1c211ac48d4722017',hashlib.sha256(('\n'.join(added)+'\n').encode()).hexdigest())
        owner_existing_owners = {
            "me.rerere.ai.ui.MessageContextLimitTest": 14,
            "me.rerere.rikkahub.data.ai.CompressionSummaryTest": 9,
            "me.rerere.rikkahub.data.ai.ContinuationHintTest": 4,
            "me.rerere.rikkahub.data.model.ConversationCheckpointTest": 2,
            "me.rerere.rikkahub.service.ConversationInboxTest": 20,
            "me.rerere.rikkahub.service.ConversationSessionManagerTest": 6,
            "me.rerere.rikkahub.service.ConversationSessionTest": 26,
            "me.rerere.rikkahub.service.QueuedAttachmentCleanupTest": 7,
            "me.rerere.rikkahub.ui.hooks.ChatInputStateTest": 17,
            "me.rerere.rikkahub.ui.pages.chat.VoiceSessionControllerTest": 14
        }
        owner_existing = sorted(i for group in REQUIRED.values() for i in group if split_identity(i)[0] in owner_existing_owners)
        self.assertEqual(owner_existing_owners,{owner:sum(split_identity(i)[0]==owner for i in owner_existing) for owner in owner_existing_owners})
        self.assertEqual(119,len(owner_existing))
        self.assertEqual('0976063bac0d4ebc571029919b2864514508c86be5f7afe866d4d343b59a03dd',hashlib.sha256(('\n'.join(owner_existing)+'\n').encode()).hexdigest())
