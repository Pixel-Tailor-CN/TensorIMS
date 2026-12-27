package app.mystery0.ims.tensor.ai

import java.security.MessageDigest

/** 不提供 copy 或含明文的 toString。编辑时由仓库按新地址重新绑定凭据。 */
class AiProviderConfig internal constructor(
    val endpoint: AiEndpoint,
    val modelId: String,
    internal val apiKey: String,
    val stream: Boolean,
    // 仅表单明确提供新值（含空串）时允许重建损坏的凭据，不持久化此授权。
    internal val explicitKey: Boolean = false,
    val lookupLimits: AiLookupLimits = AiLookupLimits.RECOMMENDED,
) {
    val baseUrl get() = endpoint.baseUrl
    val hasKey get() = apiKey.isNotEmpty()
    init {
        require(apiKey.length <= 4096 && apiKey.all { it.code in 33..126 })
        require(modelId.length <= 256 && modelId.none { it.isISOControl() })
    }

    val providerSessionFingerprint: String = MessageDigest.getInstance("SHA-256")
        .digest("$baseUrl\u0000$modelId\u0000$apiKey".toByteArray())
        .joinToString("") { "%02x".format(it) }
}
