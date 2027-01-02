"""Regression gates for the original four integrations, applied to the generated tree."""
import sys
import runpy
from pathlib import Path
from prepare import BASE, require, sdk_fixtures
from test_reports import verify_source_inventory


def verify(target, version):
    ai = target / 'ai/src/main/java/me/rerere/ai/provider/providers'
    app = target / 'app/src/main/java/me/rerere/rikkahub'
    def check(path, *markers):
        text = path.read_text()
        for marker in markers:
            require(marker in text, f'{path}: missing {marker}')
        return text
    require(check(ai/'chatgpt/ChatGPTProvider.kt', 'ChatGPTLoginMethod.CODEX', 'CHATGPT_CAPABILITIES').count('allowPlainReasoning = false') == 2, 'both subscription modes must filter history')
    check(ai/'openai/ResponseAPI.kt', 'allowPlainReasoning: Boolean = true',
          'buildMessages(messages, capabilities.allowPlainReasoning)', 'if (allowPlain && encryptedContent == null',
          'if (!allowPlain && reasoningMetadata?.encryptedContent.isNullOrBlank()')
    check(app/'di/ViewModelModule.kt', 'analytics = null,')
    vm=check(app/'ui/pages/chat/ChatVM.kt','analytics?.logEvent(')
    require('analytics.logEvent(' not in vm, 'unprotected Firebase access')
    check(app/'utils/UpdateChecker.kt','me.rerere.mod.UpdateChannel.validate(', 'me.rerere.mod.UpdateSources.read')
    check(target/'app/build.gradle.kts', 'signingConfig = null', 'implementation(project(":mod:host"))',
          f'applicationId = "{BASE["package"]}"', f'versionName = "{version}"')
    check(target/'settings.gradle.kts','include(":mod:host")')
    for module in ("plugin-api", "plugin-core", "plugin-runtime"):
        check(target/"settings.gradle.kts", f'include(":mod:{module}")')
        check(target/"mod"/module/"build.gradle.kts", "rikkahub.android.library")
    check(app/"RikkaHubApp.kt", "android.os.Process.myUid() != applicationInfo.uid")
    check(target/"mod/plugin-runtime/src/main/AndroidManifest.xml", 'android:isolatedProcess="true"', 'android:exported="false"')
    check(app/"data/ai/ChatRequestFactory.kt", "ChatExtensions.appendTools(", "HookPoint.USER_TEXT", "HookPoint.ASSISTANT_TEXT")
    check(app/"RouteActivity.kt", "entry<Screen.Plugins>", "PluginBootstrap.restore")
    check(app/"ui/pages/extensions/ExtensionsPage.kt", "Screen.Plugins", "me.rerere.mod.PluginIcon")
    check(app/"ui/components/ui/ExtensionSelector.kt", "ExtensionTab.PLUGINS", "extensionPanelOrder", "PluginQuickList(")
    check(app/"ui/components/ai/FilesPicker.kt", "onNavigateToPlugins =")
    check(app/"data/ai/ChatRequestFactory.kt", "enabledOwners = dispatch.plugins", "PluginHost.availableToolOwners()", "turn.payload?.start(")
    check(app/"ui/components/ai/ChatInput.kt", "me.rerere.mod.InlineField(", "inlineRefs.insert(")
    check(app/"ui/hooks/ChatInputState.kt", "inlineRefs.restore(", "inlineRefs.message(")
    check(app/"data/ai/ChatRequestFactory.kt", "TurnDispatch.resolve(", "dispatch.prepare(", "it.attach(request.messages)")
    check(app/"data/model/ConversationConfig.kt", "enabledPlugins = config.enabledPlugins", "skillMode = config.skillMode")
    updater = check(app/"utils/UpdateChecker.kt", "private var muted: Throwable? = null",
        "private val demand = MutableStateFlow(Demand())", "private var completed: Completed? = null",
        "private val mutableUpdateState = MutableStateFlow<UiState<UpdateInfo>>(UiState.Loading)",
        "val updateState: StateFlow<UiState<UpdateInfo>> = mutableUpdateState.asStateFlow()",
        "demand.collectLatest { current ->", "if (current.active) checkUpdate(current)",
        "if (--visibleObservers == 0) setDemand(demand.value.copy(active = false))",
        "if (demand.value == current)")
    require(all(updater.index(field) < updater.index("appScope.launch {") for field in
        ("private val lock", "private var visibleObservers", "private var muted", "private val demand",
         "private var completed", "private val mutableUpdateState", "val updateState: StateFlow")),
        "update state initialization order")
    require(updater.count("demand.collectLatest { current ->") == 1 and "SharingStarted.WhileSubscribed" not in updater,
        "update checks must have one visible-demand owner")
    check(app/"data/sync/BackupManager.kt", "PluginArchive.export(", "PluginArchive.stage(", "withoutChatGPTCredentials()")
    check(app/"ui/pages/backup/tabs/ImportExportTab.kt", "FullBackup.write(", "ArchiveImport.stage(", "onLongClick =", "confirmRestore")
    check(app/"data/sync/PendingRestore.kt", "files/workspaces", "WorkspaceArchive.discard")
    check(app/"ui/pages/backup/tabs/ImportExportTab.kt", "BackupJobs.start(", "BackupJobs.cancel()")
    check(target/"mod/host/src/main/AndroidManifest.xml", "BackupService", 'android:exported="false"')
    check(app/"ui/activity/SafeModeActivity.kt", "ArchiveImport.stage(", "restoreLocal(archive)")
    check(app/"utils/CrashHandler.kt", "CrashReport.persist(", "Recovery.freeze(")
    check(app/"ui/activity/SafeModeActivity.kt", "RescuePanel()", "CrashReport.export(")
    check(app/"ui/components/ui/ExtensionSelector.kt", "panel.toggle", "panel.items")
    # Keep upstream's localized retry reason and counters; the mod must not reclassify it.
    chat = check(app/"service/ChatService.kt", "R.string.chat_generation_network_disconnected",
                 "R.string.chat_generation_network_retrying,\n            context.getString(reason),",
                 "attempt.retry,", "attempt.maxRetries,")
    require("NetworkReason.describe(" not in chat, "retry wording must come from upstream")
    # SDK sample Android tests must run the exact public packer output.
    fixtures = sdk_fixtures()
    sdk = target/'mod/host/src/androidTest/assets/sdk'
    require(sdk.is_dir() and {p.name for p in sdk.iterdir()} == set(fixtures), 'missing or extra SDK test fixture')
    require(all((sdk/name).read_bytes()==data for name,data in fixtures.items()), 'SDK test fixture differs from developer ZIP')
    require(not (target/'mod/host/src/main/assets/sdk').exists(), 'SDK fixtures must not be installed as app resources')
    # Only adapt the native display settings and plugin-specific surfaces. Chat font ratio
    # remains the original per-message/preview setting, never a global theme multiplier.
    check(app/'ui/pages/setting/SettingPreferencesUIPage.kt', 'rememberDisplayFontChoices(displaySetting)',
          'displaySetting.withoutCustomChatFont()', 'DisplayChatFontPreview(displaySetting, chatFontFamily)',
          'base.fontSize * displaySetting.fontSizeRatio', 'base.lineHeight * displaySetting.fontSizeRatio')
    require('fontSizeRatio' not in (app/'ui/theme/Theme.kt').read_text(),'chat font ratio must not scale the global theme')
    check(app/'ui/components/message/ChatMessage.kt', 'LocalTextStyle.current.fontSize * settings.fontSizeRatio',
          'LocalTextStyle.current.lineHeight * settings.fontSizeRatio')
    check(app/'ui/components/message/ChatMessageReasoning.kt', 'bodySmall.fontSize * fontSizeRatio')
    check(app/'ui/components/ai/ChatInput.kt', 'me.rerere.mod.MentionCandidateRow(mention)')
    check(app/'ui/components/ui/ExtensionSelector.kt', 'me.rerere.mod.PluginEmptyPanel(')
    check(target/'mod/host/src/main/java/me/rerere/mod/PluginPage.kt','PluginInstallChoices(')
    display_test=target/'app/src/androidTest/java/me/rerere/rikkahub/ui/pages/setting/DisplayFontUiTest.kt'
    check(display_test, 'narrowChineseFontChoicesRemainReadable', 'enlargedEnglishFontChoicesRemainReadable',
          'wideLandscapeFontChoicesKeepNativeSingleRow','importedFontSampleTracksImportedFileNotCurrentChoice',
          'chatFontPreviewRatioDoesNotResizeSettings')
    extension_test=target/'mod/host/src/androidTest/java/me/rerere/mod/ExtensionFitTest.kt'
    check(extension_test,'narrowLargeFontCandidatesRemainDistinctAndSelectable',
          'shortInstallSheetAllowsAllChoicesWithLargeFont','shortEmptyPluginPanelKeepsManagementReachable')
    verify_source_inventory(target)
    runpy.run_path(str(Path(__file__).with_name("device-reports.py")))["verify_source_inventory"](target)
    print('Source integration gates passed:',version)

if __name__ == '__main__':
    verify(Path(sys.argv[1]),sys.argv[2])
