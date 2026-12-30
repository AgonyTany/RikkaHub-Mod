package me.rerere.rikkahub.data.ai.account

import kotlinx.serialization.json.JsonObject
import me.rerere.ai.provider.OAuthCredential
import me.rerere.oauth.OAuthHttpClient

/**
 * RikkaHub Mod: 旧版 Codex CLI 登录。
 *
 * 协议参数与 openai/codex（codex-rs/login）保持一致，请求走 chatgpt.com 的 Codex 后端。
 * 只在用户主动选择「Codex CLI 登录（旧版）」时使用，官方的 Sign in with ChatGPT 保持不变。
 */
internal object CodexAuth {
    private const val ISSUER = "https://auth.openai.com"
    const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
    const val TOKEN_ENDPOINT = "$ISSUER/oauth/token"
    const val CALLBACK_PORT = 1455
    const val CALLBACK_PATH = "/auth/callback"
    const val CALLBACK_HOST = "127.0.0.1"

    fun authorizationRequest(
        pkce: OAuthHttpClient.Pkce,
        state: String,
        redirectUri: String,
    ) = OAuthHttpClient.AuthorizationRequest(
        authorizationEndpoint = "$ISSUER/oauth/authorize",
        clientId = CLIENT_ID,
        redirectUri = redirectUri,
        pkce = pkce,
        state = state,
        scope = "openid profile email offline_access",
        additionalParameters = mapOf(
            "id_token_add_organizations" to "true",
            "codex_cli_simplified_flow" to "true",
            "originator" to "codex_cli_rs",
        ),
    )

    /** ChatGPT 的刷新接口只接受 JSON 请求体 */
    fun refreshRequest(refreshToken: String) = OAuthHttpClient.RefreshTokenRequest(
        tokenEndpoint = TOKEN_ENDPOINT,
        clientId = CLIENT_ID,
        refreshToken = refreshToken,
        encoding = OAuthHttpClient.TokenEncoding.JSON,
    )

    /** 把令牌响应转成凭据。刷新响应可能不带 id_token 或 refresh_token，此时沿用 [previous] 里的值。 */
    fun toCredential(
        token: OAuthHttpClient.TokenResponse,
        previous: OAuthCredential?,
        now: Long = System.currentTimeMillis(),
    ): OAuthCredential {
        val idClaims = token.idToken?.let(::decodeJwtPayload)
        val accessClaims = decodeJwtPayload(token.accessToken)
        val authClaims = (idClaims ?: accessClaims)?.get(AUTH_CLAIM) as? JsonObject
        return OAuthCredential(
            accessToken = token.accessToken,
            refreshToken = token.refreshToken ?: previous?.refreshToken,
            expiresAt = token.expiresAtMillis(accessClaims, now),
            accountId = authClaims?.claimString("chatgpt_account_id") ?: previous?.accountId,
            email = idClaims?.claimString("email")
                ?: (idClaims?.get(PROFILE_CLAIM) as? JsonObject)?.claimString("email")
                ?: previous?.email,
        )
    }

    private const val AUTH_CLAIM = "https://api.openai.com/auth"
    private const val PROFILE_CLAIM = "https://api.openai.com/profile"
}
