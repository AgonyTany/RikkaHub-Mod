from pathlib import Path
import re,sys,datetime
repo,v=sys.argv[1:]
assert re.fullmatch(r'[\w.-]+/[\w.-]+',repo) and re.fullmatch(r'\d+\.\d+\.\d+',v)
def sub(path,*pairs):
 p=Path(path);s=p.read_text()
 for old,new in pairs:
  if s.count(old)!=1: raise RuntimeError(f'{path}: upstream changed: {old}')
  s=s.replace(old,new)
 if p.suffix=='.kt':s='// RikkaHub Mod: '+str(datetime.date.today())+' — independent updates / ChatGPT compatibility\n'+s
 p.write_text(s)
a='ai/src/main/java/me/rerere/ai/provider/providers/'
sub(a+'chatgpt/ChatGPTProvider.kt',('alwaysIncludeEncryptedContent = true,','alwaysIncludeEncryptedContent = true,\n    allowPlainReasoning = false,'))
sub(a+'openai/ResponseAPI.kt',('internal data class ResponseProviderCapabilities(', 'internal data class ResponseProviderCapabilities(\n    val allowPlainReasoning: Boolean = true,'),('buildMessages(messages).forEach','buildMessages(messages, capabilities.allowPlainReasoning).forEach'),('fun buildMessages(messages: List<UIMessage>)','fun buildMessages(messages: List<UIMessage>, allowPlain: Boolean = true)'),('addAssistantItems(message)','addAssistantItems(message, allowPlain)'),('addAssistantItems(message: UIMessage)','addAssistantItems(message: UIMessage, allowPlain: Boolean)'),('add(buildJsonObject {\n                                    put("type", "reasoning")','''if (!allowPlain && reasoningMetadata?.encryptedContent.isNullOrBlank() &&
                                    reasoningParts.none { it.reasoningType == ReasoningType.SUMMARY_TEXT && it.reasoning.isNotBlank() }) return@forEach
                                add(buildJsonObject {
                                    put("type", "reasoning")'''),('if (encryptedContent == null && content.isNotEmpty())','if (allowPlain && encryptedContent == null && content.isNotEmpty())'))
sub('app/src/main/java/me/rerere/rikkahub/utils/UpdateChecker.kt',('https://updates.rikka-ai.com/',f'https://github.com/{repo}/releases/latest/download/update.json'),('json.decodeFromString<UpdateInfo>(response.body.string())','''json.decodeFromString<UpdateInfo>(response.body.string()).also { info ->
                            val file = "RikkaHub-Mod-${info.version}-arm64-v8a.apk"
                            require(info.version.matches(Regex("[0-9]+([.][0-9]+){3}")))
                            require(info.downloads.single().name == file && info.downloads.single().url ==
                                "https://github.com/REPO/releases/download/v${info.version}/$file")
                        }'''.replace('REPO',repo)))
g=Path('app/build.gradle.kts');code=int(re.search(r'versionCode = (\d+)',g.read_text())[1]);sub(g,('applicationId = "me.rerere.rikkahub"','applicationId = "me.rerere.rikkahub.zifei"'),(f'versionName = "{v}"',f'versionName = "{v}.3"'),(f'versionCode = {code}',f'versionCode = {100*code+3}'),('signingConfig = signingConfigs.getByName("release")','signingConfig = null'),('alias(libs.plugins.google.services)','// no upstream Firebase credentials'),('alias(libs.plugins.firebase.crashlytics)','// no mapping uploads'))
# This build has no Firebase project. Do not resolve telemetry when creating ChatVM.
root=Path('app/src/main/java/me/rerere/rikkahub')
vm=root/'ui/pages/chat/ChatVM.kt'
sub(vm,('private val analytics: FirebaseAnalytics,','private val analytics: FirebaseAnalytics?,'))
if not vm.read_text().count('analytics.logEvent('): raise RuntimeError('Review analytics integration')
vm.write_text(vm.read_text().replace('analytics.logEvent(', 'analytics?.logEvent('))
sub(root/'di/ViewModelModule.kt',('analytics = get(),','analytics = null,'))
