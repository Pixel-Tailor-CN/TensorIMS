package app.mystery0.ims.tensor.ai

enum class AiLookupLimitMode { RECOMMENDED, CUSTOM, UNLIMITED }

data class AiLookupLimits(
    val mode: AiLookupLimitMode = AiLookupLimitMode.RECOMMENDED,
    val maxRequests: Int = DEFAULT_MAX_REQUESTS,
    val maxTools: Int = DEFAULT_MAX_TOOLS,
    val maxOutputKiB: Int = DEFAULT_MAX_OUTPUT_KIB,
) {
    val isUnlimited: Boolean get() = mode == AiLookupLimitMode.UNLIMITED
    val maxOutputBytes: Long get() = maxOutputKiB.toLong() * 1024L

    init {
        when (mode) {
            AiLookupLimitMode.RECOMMENDED, AiLookupLimitMode.UNLIMITED -> {
                require(maxRequests == DEFAULT_MAX_REQUESTS)
                require(maxTools == DEFAULT_MAX_TOOLS)
                require(maxOutputKiB == DEFAULT_MAX_OUTPUT_KIB)
            }
            AiLookupLimitMode.CUSTOM -> {
                require(maxRequests in CUSTOM_REQUESTS_RANGE)
                require(maxTools in CUSTOM_TOOLS_RANGE)
                require(maxOutputKiB in CUSTOM_OUTPUT_KIB_RANGE)
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_REQUESTS = 50
        const val DEFAULT_MAX_TOOLS = 80
        const val DEFAULT_MAX_OUTPUT_KIB = 512
        val CUSTOM_REQUESTS_RANGE = 3..500
        val CUSTOM_TOOLS_RANGE = 1..2000
        val CUSTOM_OUTPUT_KIB_RANGE = 32..16384
        val RECOMMENDED = AiLookupLimits()
        val UNLIMITED = AiLookupLimits(AiLookupLimitMode.UNLIMITED)

        fun custom(maxRequests: Int, maxTools: Int, maxOutputKiB: Int) =
            AiLookupLimits(AiLookupLimitMode.CUSTOM, maxRequests, maxTools, maxOutputKiB)

        private fun parse(raw: String, range: IntRange): Int? =
            raw.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it in range }

        fun parseRequests(raw: String) = parse(raw, CUSTOM_REQUESTS_RANGE)
        fun parseTools(raw: String) = parse(raw, CUSTOM_TOOLS_RANGE)
        fun parseOutputKiB(raw: String) = parse(raw, CUSTOM_OUTPUT_KIB_RANGE)

        fun parseCustom(requestsRaw: String, toolsRaw: String, outputKiBRaw: String): AiLookupLimits? {
            return custom(
                parseRequests(requestsRaw) ?: return null,
                parseTools(toolsRaw) ?: return null,
                parseOutputKiB(outputKiBRaw) ?: return null,
            )
        }
    }
}
