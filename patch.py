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
sub(a+'openai/ResponseAPI.kt',('internal data class ResponseProviderCapabilities(', 'internal data class ResponseProviderCapabilities(\n    val allowPlainReasoning: Boolean = true,'),('buildMessages(messages).forEach','buildMessages(messages, capabilities.allowPlainReasoning).forEach'),('fun buildMessages(messages: List<UIMessage>)','fun buildMessages(messages: List<UIMessage>, allowPlain: Boolean = true)'),('addAssistantItems(message)','addAssistantItems(message, allowPlain)'),('addAssistantItems(message: UIMessage)','addAssistantItems(message: UIMessage, allowPlain: Boolean)'),('add(buildJsonObject {\n                                    put("type", "reasoning")','''if (!allowPlain && reasoningMetadata?.encryptedContent.isNullOrBlank() &&
                                    reasoningParts.none { it.reasoningType == ReasoningType.SUMMARY_TEXT && it.reasoning.isNotBlank() }) return@forEach
                                add(buildJsonObject {
                                    put("type", "reasoning")'''),('if (encryptedContent == null && content.isNotEmpty())','if (allowPlain && encryptedContent == null && content.isNotEmpty())'))
sub('app/src/main/java/me/rerere/rikkahub/utils/UpdateChecker.kt',('https://updates.rikka-ai.com/',f'https://github.com/{repo}/releases/latest/download/original.json'),('json.decodeFromString<UpdateInfo>(response.body.string())','''json.decodeFromString<UpdateInfo>(response.body.string()).also { info ->
                            val file = "RikkaHub-Mod-${info.version}-arm64-v8a.apk"
                            require(info.version.matches(Regex("[0-9]+([.][0-9]+){3}")))
                            require(info.downloads.single().name == file && info.downloads.single().url ==
                                "https://github.com/REPO/releases/download/v${info.version}/$file")
                        }'''.replace('REPO',repo)))
g=Path('app/build.gradle.kts');code=int(re.search(r'versionCode = (\d+)',g.read_text())[1]);sub(g,(f'versionName = "{v}"',f'versionName = "{v}.5"'),(f'versionCode = {code}',f'versionCode = {100*code+5}'),('signingConfig = signingConfigs.getByName("release")','signingConfig = null'),('alias(libs.plugins.google.services)','// no upstream Firebase credentials'),('alias(libs.plugins.firebase.crashlytics)','// no mapping uploads'))
# This build has no Firebase project. Do not resolve telemetry when creating ChatVM.
root=Path('app/src/main/java/me/rerere/rikkahub')
vm=root/'ui/pages/chat/ChatVM.kt'
sub(vm,('private val analytics: FirebaseAnalytics,','private val analytics: FirebaseAnalytics?,'))
if not vm.read_text().count('analytics.logEvent('): raise RuntimeError('Review analytics integration')
vm.write_text(vm.read_text().replace('analytics.logEvent(', 'analytics?.logEvent('))
sub(root/'di/ViewModelModule.kt',('analytics = get(),','analytics = null,'))

# ---- RikkaHub Mod: 保留官方登录，另加旧版 Codex CLI 登录方式 ----
files = Path(__file__).resolve().parent / 'files'
def write_from(path, src):
    p = Path(path); p.parent.mkdir(parents=True, exist_ok=True)
    s = (files / src).read_text()
    if p.suffix == '.kt': s = '// RikkaHub Mod: ' + str(datetime.date.today()) + ' — independent updates / ChatGPT compatibility\n' + s
    p.write_text(s)

write_from(a+'chatgpt/ChatGPTProvider.kt', 'ChatGPTProvider.kt')
write_from('app/src/main/java/me/rerere/rikkahub/data/ai/account/CodexAuth.kt', 'CodexAuth.kt')

sub('oauth/src/main/java/me/rerere/oauth/OAuthHttpClient.kt',
    ('import kotlinx.serialization.json.Json\n',
     'import kotlinx.serialization.json.Json\nimport kotlinx.serialization.json.buildJsonObject\nimport kotlinx.serialization.json.put\n'),
    ('    data class RefreshTokenRequest(',
     '    /** 令牌端点请求体的编码方式。标准 OAuth 用表单，部分厂商（如 ChatGPT 的刷新）只认 JSON。 */\n    enum class TokenEncoding { FORM, JSON }\n\n    data class RefreshTokenRequest('),
    ('        val resources: List<String> = emptyList(),\n        val additionalParameters: Map<String, String> = emptyMap(),\n    )\n\n    /** RFC 7009 令牌撤销请求。 */',
     '        val resources: List<String> = emptyList(),\n        val additionalParameters: Map<String, String> = emptyMap(),\n        val encoding: TokenEncoding = TokenEncoding.FORM,\n    )\n\n    /** RFC 7009 令牌撤销请求。 */'),
    ('''    suspend fun refreshToken(request: RefreshTokenRequest): TokenResponse =
        withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", request.refreshToken)
                .add("client_id", request.clientId)
                .apply {
                    if (!request.clientSecret.isNullOrBlank()) add("client_secret", request.clientSecret)
                    if (!request.scope.isNullOrBlank()) add("scope", request.scope)
                    request.resources.forEach { add("resource", it) }
                    request.additionalParameters.forEach { (name, value) -> add(name, value) }
                }
                .build()
            postToken(request.tokenEndpoint, form)
        }''',
     '''    suspend fun refreshToken(request: RefreshTokenRequest): TokenResponse =
        withContext(Dispatchers.IO) {
            val parameters = buildList {
                add("grant_type" to "refresh_token")
                add("refresh_token" to request.refreshToken)
                add("client_id" to request.clientId)
                if (!request.clientSecret.isNullOrBlank()) add("client_secret" to request.clientSecret)
                if (!request.scope.isNullOrBlank()) add("scope" to request.scope)
                request.resources.forEach { add("resource" to it) }
                request.additionalParameters.forEach { (name, value) -> add(name to value) }
            }
            val body = when (request.encoding) {
                TokenEncoding.FORM -> FormBody.Builder()
                    .apply { parameters.forEach { (name, value) -> add(name, value) } }
                    .build()

                // JSON 对象不能有重复键，多个 resource 只保留最后一个
                TokenEncoding.JSON -> buildJsonObject {
                    parameters.forEach { (name, value) -> put(name, value) }
                }.toString().toRequestBody(JSON_MEDIA_TYPE)
            }
            postToken(request.tokenEndpoint, body)
        }'''))

sub('ai/src/main/java/me/rerere/ai/provider/ProviderSetting.kt',
    ('    val planUsageGranted: Boolean = true,\n)\n\n@Serializable\nenum class ClaudePromptCacheTtl(val apiValue: String?) {',
     '    val planUsageGranted: Boolean = true,\n)\n\n/** RikkaHub Mod: ChatGPT 订阅的登录方式。旧版 Codex CLI 登录走 chatgpt.com 的 Codex 后端 */\n@Serializable\nenum class ChatGPTLoginMethod {\n    OFFICIAL,\n    CODEX,\n}\n\n@Serializable\nenum class ClaudePromptCacheTtl(val apiValue: String?) {'),
    ('        override val credential: OAuthCredential? = null,\n        val registration: ChatGPTRegistration? = null,\n    ) : Account() {',
     '        override val credential: OAuthCredential? = null,\n        val registration: ChatGPTRegistration? = null,\n        val loginMethod: ChatGPTLoginMethod = ChatGPTLoginMethod.OFFICIAL,\n    ) : Account() {'))

sub('ai/src/main/java/me/rerere/ai/provider/ProviderQuota.kt',
    ('        // OpenAI 没有开放用量接口，只能去 ChatGPT 设置里看\n        is ProviderSetting.ChatGPT -> false',
     '        // 官方登录没有开放用量接口；旧版 Codex CLI 登录可以查\n        is ProviderSetting.ChatGPT -> credential != null && loginMethod == ChatGPTLoginMethod.CODEX'))

sub('app/src/main/java/me/rerere/rikkahub/data/datastore/SettingsNormalization.kt',
    ('import me.rerere.ai.provider.ChatGPTRegistration\n',
     'import me.rerere.ai.provider.ChatGPTLoginMethod\nimport me.rerere.ai.provider.ChatGPTRegistration\n'),
    ('internal fun Settings.withoutLegacyChatGPTCredentials(): Settings =\n    mapChatGPTProviders { if (it.registration == null) it.copy(credential = null) else it }',
     'internal fun Settings.withoutLegacyChatGPTCredentials(): Settings =\n    mapChatGPTProviders {\n        if (it.registration == null && it.loginMethod != ChatGPTLoginMethod.CODEX) it.copy(credential = null) else it\n    }'))

pam = 'app/src/main/java/me/rerere/rikkahub/data/ai/account/ProviderAccountManager.kt'
sub(pam,
    ('import me.rerere.ai.provider.ChatGPTRegistration\n',
     'import me.rerere.ai.provider.ChatGPTLoginMethod\nimport me.rerere.ai.provider.ChatGPTRegistration\n'),
    ('''                    is ProviderSetting.ChatGPT -> {
                        val login = loginChatGPT(registration, context.applicationContext)
                        updateAccount(providerId) {
                            (it as ProviderSetting.ChatGPT)
                                .copy(credential = login.credential, registration = login.registration)
                        }''',
     '''                    is ProviderSetting.ChatGPT -> {
                        val login = loginChatGPT(registration, context.applicationContext)
                        updateAccount(providerId) {
                            (it as ProviderSetting.ChatGPT)
                                .copy(
                                    credential = login.credential,
                                    registration = login.registration,
                                    loginMethod = ChatGPTLoginMethod.OFFICIAL,
                                )
                        }'''),
    ('''    fun cancelLogin(providerId: Uuid) {
        loginJobs.remove(providerId)?.cancel()
        setStatus(providerId, null)
    }
''',
     '''    fun cancelLogin(providerId: Uuid) {
        loginJobs.remove(providerId)?.cancel()
        setStatus(providerId, null)
    }

    /** RikkaHub Mod: 旧版 Codex CLI 登录，走 chatgpt.com 的 Codex 后端 */
    fun startCodexLogin(providerId: Uuid, context: Context) {
        val provider = findAccount(providerId) as? ProviderSetting.ChatGPT ?: return
        loginJobs.remove(providerId)?.cancel()
        setStatus(providerId, AccountLoginStatus.Authorizing)
        val job = appScope.launch {
            try {
                val codexCredential = loginCodex(context.applicationContext)
                updateAccount(providerId) {
                    (it as ProviderSetting.ChatGPT).copy(
                        credential = codexCredential,
                        loginMethod = ChatGPTLoginMethod.CODEX,
                    )
                }
                setStatus(providerId, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Codex login failed for ${provider.name}", e)
                setStatus(providerId, AccountLoginStatus.Failed(e.message ?: e.javaClass.simpleName))
            }
        }
        loginJobs[providerId] = job
        job.invokeOnCompletion { loginJobs.remove(providerId, job) }
    }
'''),
    ('''        val chatGPT = account as? ProviderSetting.ChatGPT ?: return true
        val clientId = chatGPT.registration?.clientId ?: return true''',
     '''        val chatGPT = account as? ProviderSetting.ChatGPT ?: return true
        if (chatGPT.loginMethod == ChatGPTLoginMethod.CODEX) return true
        val clientId = chatGPT.registration?.clientId ?: return true'''),
    ('''                    is ProviderSetting.ChatGPT -> {
                        val registration = latest.registration ?: error("${latest.name}: not signed in")
                        ChatGPTAuth.toCredential(
                            token = oauthClient.refreshToken(
                                ChatGPTAuth.refreshRequest(registration.clientId, refreshToken)
                            ),
                            registration = registration,
                            previousRefreshToken = refreshToken,
                        )
                    }''',
     '''                    is ProviderSetting.ChatGPT -> if (latest.loginMethod == ChatGPTLoginMethod.CODEX) {
                        CodexAuth.toCredential(
                            token = oauthClient.refreshToken(CodexAuth.refreshRequest(refreshToken)),
                            previous = credential,
                        )
                    } else {
                        val registration = latest.registration ?: error("${latest.name}: not signed in")
                        ChatGPTAuth.toCredential(
                            token = oauthClient.refreshToken(
                                ChatGPTAuth.refreshRequest(registration.clientId, refreshToken)
                            ),
                            registration = registration,
                            previousRefreshToken = refreshToken,
                        )
                    }'''),
    ('    private suspend fun loginChatGPT(registration: ChatGPTRegistration?, context: Context): ChatGPTLogin =',
     '''    private suspend fun loginCodex(context: Context): OAuthCredential =
        withContext(Dispatchers.IO) {
            val pkce = oauthClient.generatePkce()
            val state = oauthClient.generateState()
            val session = chatGPTCallbackServer.openSession(context, state)
            try {
                val authorizationUrl = oauthClient.buildAuthorizationUrl(
                    CodexAuth.authorizationRequest(
                        pkce = pkce,
                        state = state,
                        redirectUri = session.redirectUri
                    )
                )
                withContext(Dispatchers.Main) {
                    CustomTabsOAuthAuthorizationLauncher.launch(context, authorizationUrl)
                }
                val callback =
                    session.awaitCallback(AUTHORIZATION_TIMEOUT) ?: error("Authorization timed out")
                callback.error?.let { code ->
                    error(listOfNotNull(code, callback.errorDescription).joinToString(": "))
                }
                val code = callback.code ?: error("No authorization code returned")
                val token = oauthClient.exchangeAuthorizationCode(
                    OAuthHttpClient.AuthorizationCodeTokenRequest(
                        tokenEndpoint = CodexAuth.TOKEN_ENDPOINT,
                        clientId = CodexAuth.CLIENT_ID,
                        code = code,
                        codeVerifier = pkce.verifier,
                        redirectUri = session.redirectUri,
                    )
                )
                CodexAuth.toCredential(token, previous = null)
            } finally {
                withContext(NonCancellable) { session.close() }
            }
        }

    private suspend fun loginChatGPT(registration: ChatGPTRegistration?, context: Context): ChatGPTLogin ='''),
    ('        copy(credential = latest.credential, registration = latest.registration)',
     '        copy(credential = latest.credential, registration = latest.registration, loginMethod = latest.loginMethod)'))

pc = 'app/src/main/java/me/rerere/rikkahub/ui/pages/setting/components/ProviderConfigure.kt'
sub(pc,
    ('import me.rerere.rikkahub.data.ai.account.ProviderAccountManager\n',
     'import me.rerere.ai.provider.ChatGPTLoginMethod\nimport me.rerere.rikkahub.data.ai.account.ProviderAccountManager\n'),
    ('''                headlineContent = { Text(stringResource(R.string.setting_provider_page_sign_out)) },
            )
        } else if (status is AccountLoginStatus.DeviceCode) {''',
     '''                headlineContent = { Text(stringResource(R.string.setting_provider_page_sign_out)) },
            )
            if (provider is ProviderSetting.ChatGPT) {
                val isCodex = provider.loginMethod == ChatGPTLoginMethod.CODEX
                item(
                    onClick = {
                        if (isCodex) {
                            accountManager.startLogin(provider.id, context, savedAccounts.firstOrNull())
                        } else {
                            accountManager.startCodexLogin(provider.id, context)
                        }
                    },
                    leadingContent = { CardGroupIcon(HugeIcons.Login03) },
                    supportingContent = { Text(if (isCodex) "当前：Codex CLI（旧版）" else "当前：ChatGPT 官方登录") },
                    trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    headlineContent = { Text(if (isCodex) "改用 ChatGPT 官方登录" else "改用 Codex CLI 登录（旧版）") },
                )
            }
        } else if (status is AccountLoginStatus.DeviceCode) {'''),
    ('''            if (lastAccount != null) {
                item(
                    onClick = { accountManager.startLogin(provider.id, context) },
                    leadingContent = { CardGroupIcon(HugeIcons.UserCircle) },
                    trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.setting_provider_page_chatgpt_other_account)) },
                )
            }
        }
    }''',
     '''            if (lastAccount != null) {
                item(
                    onClick = { accountManager.startLogin(provider.id, context) },
                    leadingContent = { CardGroupIcon(HugeIcons.UserCircle) },
                    trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.setting_provider_page_chatgpt_other_account)) },
                )
            }
            if (provider is ProviderSetting.ChatGPT) {
                item(
                    onClick = { accountManager.startCodexLogin(provider.id, context) },
                    leadingContent = { CardGroupIcon(HugeIcons.Login03) },
                    supportingContent = { Text("旧版 Codex 后端，可显示 5 小时和每周用量") },
                    trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    headlineContent = { Text("使用 Codex CLI 登录（旧版）") },
                )
            }
        }
    }'''))
print('Mod patches applied')
