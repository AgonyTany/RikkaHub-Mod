"""Require actual successful results for the full original device suite and UI adaptation gates."""
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET
import sys

DISPLAY_CLASS = 'me.rerere.rikkahub.ui.pages.setting.DisplayFontUiTest'
REPORT_ROOTS = {
    'plugin-runtime': Path('mod/plugin-runtime/build/outputs/androidTest-results/connected'),
    'host': Path('mod/host/build/outputs/androidTest-results/connected'),
    'app': Path('app/build/outputs/androidTest-results/connected'),
}
REQUIRED = {
    'plugin-runtime': {
        'me.rerere.mod.runtime.WorkerTest.isolatedAndRecoverable',
        'me.rerere.mod.runtime.WorkerTest.cancelledWorkerDrainsBeforeNextInvocation',
        'me.rerere.mod.runtime.PolicyRecoveryTest.lostPreviouslySavedPolicyDoesNotAllowExecution',
        'me.rerere.mod.runtime.PolicyRecoveryTest.legacyPolicyMigratesWithoutChangingDecisionsAndLaterIncompleteFileIsClosed',
    },
    'host': {
        'me.rerere.mod.BackupServiceTest.serviceSurvivesCallerAndCancels',
        'me.rerere.mod.CompatibleInstallUiTest.corruptNativeZipUsesOriginalError',
        'me.rerere.mod.CompatibleInstallUiTest.localCompatiblePreviewThenInstall',
        'me.rerere.mod.CompatibleInstallUiTest.unsupportedLocalArchiveDoesNotInstall',
        'me.rerere.mod.CompatibleSkillRuntimeTest.importedStaticSkillsRunAndRemainReversible',
        'me.rerere.mod.ExtensionFitTest.narrowLargeFontCandidatesRemainDistinctAndSelectable',
        'me.rerere.mod.ExtensionFitTest.shortEmptyPluginPanelKeepsManagementReachable',
        'me.rerere.mod.ExtensionFitTest.shortInstallSheetAllowsAllChoicesWithLargeFont',
        'me.rerere.mod.FullDeviceTest.androidWorkspaceRoundTrip',
        'me.rerere.mod.HostRoundTripTest.pluginRoundTrip',
        'me.rerere.mod.InlineUiTest.atomicDelete',
        'me.rerere.mod.InlineUiTest.inlineIconPixels',
        'me.rerere.mod.ManagerTest.managerLifecycle',
        'me.rerere.mod.ManagerUsabilityTest.narrowManagerReadableAndPermissionCancel',
        'me.rerere.mod.MarketUiTest.cachedDetailsBlockUpgradeUntilRefresh',
        'me.rerere.mod.MarketUiTest.marketInstallOffline',
        'me.rerere.mod.MarketUiTest.reviewBatchBeforeUpdating',
        'me.rerere.mod.PerformanceProbeTest.offlineVmAndCatalogDiagnostics',
        'me.rerere.mod.PermissionUiTest.askAgainAfterGrant',
        'me.rerere.mod.PluginLibraryIntegrityTest.corruptHistoryRecordIsQuarantinedAndRepairable',
        'me.rerere.mod.PluginLibraryIntegrityTest.failedDependencyKeepsOtherActiveRegistration',
        'me.rerere.mod.PluginLibraryIntegrityTest.failedIndexWriteDoesNotRestartAnUnchangedPlugin',
        'me.rerere.mod.PluginLibraryIntegrityTest.quarantinedOlderVersionCannotReplaceAcceptedVersionOnRestart',
        'me.rerere.mod.PluginLibraryIntegrityTest.missingLegacyHistoryNeverAutomaticallyEnablesAnotherVersion',
        'me.rerere.mod.QuickTabTest.longPressMovesWithoutStealingTap',
        'me.rerere.mod.QuickTabTest.narrowModeSelectorsLocalizedAndIndependent',
        'me.rerere.mod.RecoveryTest.frozenStartRollbackAndReport',
        'me.rerere.mod.RecoveryTest.persistentFailureIsIsolated',
        'me.rerere.mod.SdkExampleTest.directExampleRequiresPermissionAndReturnsResult',
        'me.rerere.mod.SdkExampleTest.loadExampleRunsAfterNativeInstall',
        'me.rerere.mod.SdkExampleTest.templateExampleRunsAfterNativeInstall',
        'me.rerere.mod.SshBackupTest.restoreToDifferentDeviceKey',
        'me.rerere.mod.TaskDispatchTest.directSelectedOnly',
        'me.rerere.mod.UpdateCardTest.dismissUpdateError',
        'me.rerere.mod.WorkspaceUiTest.workspaceApprovalAndRevocation',
    },
    'app': {
        f'{DISPLAY_CLASS}.narrowChineseFontChoicesRemainReadable',
        f'{DISPLAY_CLASS}.enlargedEnglishFontChoicesRemainReadable',
        f'{DISPLAY_CLASS}.wideLandscapeFontChoicesKeepNativeSingleRow',
        f'{DISPLAY_CLASS}.importedFontSampleTracksImportedFileNotCurrentChoice',
        f'{DISPLAY_CLASS}.chatFontPreviewRatioDoesNotResizeSettings',
    },
}

def verify_source_inventory(root):
    from test_reports import source_test_ids
    for module,required in REQUIRED.items():
        paths=sorted((root/'mod'/module/'src/androidTest').rglob('*.kt')) if module!='app' else [
            root/'app/src/androidTest/java/me/rerere/rikkahub/ui/pages/setting/DisplayFontUiTest.kt']
        actual=Counter(identity for path in paths for identity in source_test_ids(path))
        wanted=Counter(required)
        if actual!=wanted:
            raise ValueError(f'{module}: device test source inventory differs: missing={list((wanted-actual).elements())}; extra={list((actual-wanted).elements())}')
    print(f'Device source inventory: {sum(map(len,REQUIRED.values()))} exact declarations')


def verify(root=Path('.')):
    failed = False
    for module, relative in REPORT_ROOTS.items():
        cases = []
        for report in sorted((root / relative).rglob('TEST-*.xml')):
            try:
                cases.extend(ET.parse(report).iter('testcase'))
            except (ET.ParseError, OSError) as exc:
                print('DEVICE FAILURE unreadable report', module, type(exc).__name__)
                failed = True
        if not cases:
            print('MISSING REPORT', module)
            failed = True
        counts=Counter()
        for case in cases:
            classname,method=case.get('classname',''),case.get('name','')
            name=classname+'.'+method
            counts[name]+=1
            problem=next((c for c in case if c.tag in ('failure','error','skipped')),None)
            if not classname or not method or name not in REQUIRED[module]:
                print('DEVICE FAILURE unexpected test',module,name)
                failed=True
            elif problem is not None:
                print('DEVICE FAILURE',name,problem.get('message','')[:360])
                for line in (problem.text or '').splitlines()[:16]:
                    print('DEVICE TRACE',line[:250])
                failed=True
            else:
                print('DEVICE PASS',name)
        for name in sorted(REQUIRED[module]):
            if counts[name] != 1:
                print('DEVICE FAILURE required test missing/duplicated',module,name,counts[name])
                failed=True
    return failed

if __name__=='__main__':
    sys.exit(int(verify()))
