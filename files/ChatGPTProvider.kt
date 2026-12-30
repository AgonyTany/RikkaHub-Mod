package me.rerere.ai.provider.providers.chatgpt

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.AccountCredentialProvider
import me.rerere.ai.provider.ChatGPTLoginMethod
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderQuota
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.UsageWindow
import me.rerere.ai.provider.providers.configureAccountAuth
import me.rerere.ai.provider.providers.openai.ResponseAPI
import me.rerere.ai.provider.providers.openai.ResponseProviderCapabilities
import me.rerere.ai.provider.providers.openai.ResponsesEndpoint
import me.rerere.ai.provider.providers.withAccountAuthenticator
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.fetchBody
import me.rerere.ai.util.json
import me.rerere.common.http.jsonPrimitiveOrNull
import me.rerere.common.http.stringOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.time.Instant

// RikkaHub Mod: 官方登录走 api.openai.com/v1；旧版 Codex CLI 登录走 chatgpt.com 的 Codex 后端
private const val OPENAI_BASE_URL = "https://api.openai.com/v1"
internal const val CODEX_BASE_URL = "https://chatgpt.com/backend-api/codex"
private const val CODEX_ORIGINATOR = "codex_cli_rs"
private const val CODEX_USAGE_URL = "https://chatgpt.com/backend-api/wham/usage"
private const val CODEX_CLIENT_VERSION = "0.177.4"

/**
 * 用套餐额度调用 Responses API 时对请求体的限制（官方登录）：
 *
 * - 不接受 system 消息，system 提示以 developer 消息放在 `input` 里
 * - 不接受 `max_output_tokens`、`temperature`、`top_p`
 * - 顶层 `tools` 不接受函数工具，要放进 `additional_tools`
 * - 不支持 `image_generation` 工具
 * - `store` 必须为 false，多轮推理要靠加密的推理内容接上
 */
internal val CHATGPT_CAPABILITIES = ResponseProviderCapabilities(
    systemMessageRole = "developer",
    supportsSamplingParams = false,
    alwaysIncludeEncryptedContent = true,
    allowPlainReasoning = false,
    functionToolsInInput = true,
    supportsImageGenerationTool = false,
)

/**
 * Codex 后端对请求体的要求（旧版 Codex CLI 登录），Codex CLI 也是这样发的：
 *
 * - system 提示以 developer 消息放在 `input` 开头，不使用 `instructions` 字段
 * - 不接受 `max_output_tokens`、`temperature`、`top_p`
 * - `store` 必须为 false，多轮推理要靠加密的推理内容接上
 */
internal val CODEX_CAPABILITIES = ResponseProviderCapabilities(
    systemMessageRole = "developer",
    supportsSamplingParams = false,
    alwaysIncludeEncryptedContent = true,
    allowPlainReasoning = false,
)

/**
 * ChatGPT 订阅提供商。按 [ProviderSetting.ChatGPT.loginMethod] 分流：
 *
 * - OFFICIAL：Sign in with ChatGPT 官方登录，走 api.openai.com/v1
 * - CODEX：旧版 Codex CLI 登录，走 chatgpt.com/backend-api/codex，额外带 `ChatGPT-Account-ID` 和 `originator`
 */
class ChatGPTProvider(
    client: OkHttpClient,
    private val credentials: AccountCredentialProvider,
) : Provider<ProviderSetting.ChatGPT> {
    private val client = client.withAccountAuthenticator(credentials)
    private val responseAPI = ResponseAPI(this.client)

    override suspend fun listModels(providerSetting: ProviderSetting.ChatGPT): List<Model> {
        if (providerSetting.loginMethod == ChatGPTLoginMethod.CODEX) {
            val request = Request.Builder()
                .url("$CODEX_BASE_URL/models?client_version=$CODEX_CLIENT_VERSION")
                .apply { configureAuth(providerSetting) }
                .get()
                .build()
            return parseCodexModels(client.fetchBody(request))
        }
        val request = Request.Builder()
            .url("$OPENAI_BASE_URL/models")
            .apply { configureAuth(providerSetting) }
            .get()
            .build()
        return parseChatGPTModels(client.fetchBody(request))
    }

    override suspend fun getQuota(providerSetting: ProviderSetting.ChatGPT): ProviderQuota {
        check(providerSetting.loginMethod == ChatGPTLoginMethod.CODEX) { "官方登录不提供用量接口" }
        val request = Request.Builder()
            .url(CODEX_USAGE_URL)
            .apply { configureAuth(providerSetting) }
            .get()
            .build()
        return parseCodexUsage(client.fetchBody(request))
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.ChatGPT,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<StreamChunk> {
        if (providerSetting.loginMethod == ChatGPTLoginMethod.CODEX) {
            return responseAPI.streamText(
                endpoint = ResponsesEndpoint(
                    url = "$CODEX_BASE_URL/responses",
                    capabilities = CODEX_CAPABILITIES,
                    configureRequest = {
                        configureAuth(providerSetting, params.customHeaders)
                        params.sessionId?.let { header("session-id", it) }
                    },
                ),
                messages = messages,
                params = params,
            )
        }
        return responseAPI.streamText(
            endpoint = ResponsesEndpoint(
                url = "$OPENAI_BASE_URL/responses",
                capabilities = CHATGPT_CAPABILITIES,
                configureRequest = {
                    configureAuth(providerSetting, params.customHeaders)
                    configureSession(params.sessionId)
                },
            ),
            messages = messages,
            params = params,
        )
    }

    override suspend fun generateText(
        providerSetting: ProviderSetting.ChatGPT,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): TextGenerationResult {
        val handler = StreamChunkHandler(params.model)
        var result = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = params.model.id))
        var finish: StreamChunk.Finish? = null
        streamText(providerSetting, messages, params).collect { chunk ->
            if (chunk is StreamChunk.Finish) finish = chunk
            result = handler.handle(result, chunk)
        }
        val message = result.last()
        return TextGenerationResult(
            id = finish?.responseId.orEmpty(),
            model = finish?.model ?: params.model.modelId,
            message = message,
            finishReason = finish?.finishReason,
            usage = message.usage,
        )
    }

    private suspend fun Request.Builder.configureAuth(
        setting: ProviderSetting.ChatGPT,
        customHeaders: List<CustomHeader> = emptyList(),
    ) = configureAccountAuth(credentials, setting, customHeaders) { credential ->
        if (setting.loginMethod == ChatGPTLoginMethod.CODEX) {
            credential.accountId?.let { header("ChatGPT-Account-ID", it) }
            header("originator", CODEX_ORIGINATOR)
        }
    }
}

/**
 * 和 Codex CLI 一致的会话头。套餐路由靠它们把同一会话送到有缓存的机器，只带 `prompt_cache_key` 几乎命中不了。
 * 官方文档没有写，参照 https://github.com/anomalyco/opencode/issues/53765
 */
internal fun Request.Builder.configureSession(sessionId: String?): Request.Builder = apply {
    if (sessionId == null) return@apply
    header("session-id", sessionId)
    header("thread-id", sessionId)
    header("x-client-request-id", sessionId)
}

/** 解析 `GET /models` 的结果，只保留可以在模型选择器里展示的模型 */
internal fun parseChatGPTModels(body: String): List<Model> {
    val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty()
        .map { it.jsonObject }
    val visible = models.filter { it.stringOrNull("visibility") == "list" }.ifEmpty { models }
    return visible.mapNotNull { model ->
        val slug = model.stringOrNull("slug") ?: return@mapNotNull null
        val inputModalities = model["input_modalities"]?.jsonArray
            ?.mapNotNull { modality ->
                when (modality.jsonPrimitiveOrNull?.contentOrNull) {
                    "text" -> Modality.TEXT
                    "image" -> Modality.IMAGE
                    else -> null
                }
            }
            ?.ifEmpty { null }
            ?: listOf(Modality.TEXT, Modality.IMAGE)
        val reasoning = model["supported_reasoning_levels"]?.jsonArray?.isNotEmpty() == true
        Model(
            modelId = slug,
            displayName = model.stringOrNull("display_name") ?: slug,
            inputModalities = inputModalities,
            abilities = if (reasoning) listOf(ModelAbility.TOOL, ModelAbility.REASONING) else listOf(ModelAbility.TOOL),
            contextLength = model["context_window"]?.jsonPrimitiveOrNull?.intOrNull ?: Model().contextLength,
        )
    }
}

/** 解析 Codex 的 `GET /models` 结果，只保留 Codex 选择器里可见的模型 */
internal fun parseCodexModels(body: String): List<Model> {
    val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty()
        .map { it.jsonObject }
    val visible = models.filter { it.stringOrNull("visibility") == "list" }.ifEmpty { models }
    return visible.mapNotNull { model ->
        val slug = model.stringOrNull("slug") ?: return@mapNotNull null
        val inputModalities = model["input_modalities"]?.jsonArray
            ?.mapNotNull { modality ->
                when (modality.jsonPrimitiveOrNull?.contentOrNull) {
                    "text" -> Modality.TEXT
                    "image" -> Modality.IMAGE
                    else -> null
                }
            }
            ?.ifEmpty { null }
            ?: listOf(Modality.TEXT, Modality.IMAGE)
        val reasoning = model["supported_reasoning_levels"]?.jsonArray?.isNotEmpty() == true
        Model(
            modelId = slug,
            displayName = model.stringOrNull("display_name") ?: slug,
            inputModalities = inputModalities,
            abilities = if (reasoning) listOf(ModelAbility.TOOL, ModelAbility.REASONING) else listOf(ModelAbility.TOOL),
            contextLength = model["context_window"]?.jsonPrimitiveOrNull?.intOrNull ?: Model().contextLength,
        )
    }
}

/** 解析 `GET /wham/usage`，取 `rate_limit` 下的两个窗口（通常是 5 小时和一周） */
internal fun parseCodexUsage(body: String): ProviderQuota.UsageLimits {
    val rateLimit = json.parseToJsonElement(body).jsonObject["rate_limit"] as? JsonObject
    val windows = listOf("primary_window", "secondary_window").mapNotNull { key ->
        val window = rateLimit?.get(key) as? JsonObject ?: return@mapNotNull null
        val usedPercent = window["used_percent"]?.jsonPrimitiveOrNull?.doubleOrNull ?: return@mapNotNull null
        val seconds = window["limit_window_seconds"]?.jsonPrimitiveOrNull?.longOrNull
        val resetAt = window["reset_at"]?.jsonPrimitiveOrNull?.longOrNull
        UsageWindow(
            usedPercent = usedPercent,
            windowMinutes = seconds?.takeIf { it > 0 }?.let { ((it + 59) / 60).toInt() },
            resetsAt = resetAt?.takeIf { it > 0 }?.let { Instant.fromEpochSeconds(it) },
        )
    }
    return ProviderQuota.UsageLimits(
        windows = windows,
        limitReached = rateLimit?.get("limit_reached")?.jsonPrimitiveOrNull?.booleanOrNull == true,
    )
}
