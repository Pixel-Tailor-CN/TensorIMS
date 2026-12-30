package app.mystery0.ims.tensor.ai

import app.mystery0.ims.tensor.diagnostics.CaptureResult
import app.mystery0.ims.tensor.diagnostics.CapturedSim
import app.mystery0.ims.tensor.diagnostics.DiagnosticRedactor
import app.mystery0.ims.tensor.model.Feature
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class SourceInfo(val status: String, val lines: Int, val truncation: String)

@Serializable
data class SimOverview(
    val simAlias: String,
    val slot: Int,
    val capabilityStatus: String,
    val configStatus: String,
    val capability: JsonObject?,
)

@Serializable
data class SnapshotOverview(
    val snapshotId: String,
    val startedAt: Long,
    val endedAt: Long,
    val durationMs: Long,
    val mode: String,
    val device: Map<String, String>,
    val sources: Map<String, SourceInfo>,
    val sims: List<SimOverview>,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault val simListStatus: String = "OK",
)

@Serializable
internal class SnapshotManifest(
    val overview: SnapshotOverview,
    val epoch: Long,
    val configs: Map<String, JsonObject>,
)

/** 卡身份与私有字面量不会进入协议 DTO。结构化输出仅过滤字符串值，避免破坏 JSON 语法。 */
internal class AiDataPolicy(capture: CaptureResult, fingerprint: String) {
    private companion object {
        // 避免将常见电信协议词、标准 APN 名称或通用卡标签加入全局字面量脱敏，防止误伤日志与提问。
        val SAFE_TECHNICAL_LITERALS = setOf(
            "ims", "volte", "vowifi", "vonr", "vt", "ut", "lte", "nr", "sa", "nsa",
            "5g", "4g", "3g", "2g", "gsm", "wcdma", "cdma", "sim", "esim", "apn",
            "default", "mms", "supl", "dun", "hipri", "fota", "cbs", "ia", "xcap",
            "emergency", "mcx", "ipv4", "ipv6", "ipv4v6", "sip", "sips", "tel",
            "true", "false", "null", "none", "unknown", "ok", "error",
        )
        val GENERIC_SIM_LABEL = Regex("""(?i)^e?sim[\s_-]?\d{1,2}$""")

        fun shouldMaskLiteral(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase()
            if (lower in SAFE_TECHNICAL_LITERALS || GENERIC_SIM_LABEL.matches(trimmed)) return false
            if (trimmed.all { it.isDigit() } && trimmed.length < 4) return false
            if (trimmed.length == 1 && trimmed[0].code < 128) return false
            return true
        }
    }

    val cards = capture.sims.sortedBy { it.sim.simSlotIndex }
        .mapIndexed { i, card -> "SIM_${i + 1}" to card }.toMap()

    private val secrets = buildSet {
        fun addCustom(value: String) {
            if (shouldMaskLiteral(value)) add(value)
        }
        add(fingerprint)
        for (card in cards.values) {
            addCustom(card.sim.displayName)
            addCustom(card.sim.carrierName)
            for (label in card.capability?.modifiedApnNames.orEmpty()) {
                // 能力读取器同时有名称与接入点时会合并为“名称 (接入点)”。
                if (label.endsWith(')') && " (" in label) {
                    val name = label.substringBeforeLast(" (")
                    val apn = label.substringAfterLast(" (").dropLast(1)
                    if (shouldMaskLiteral(name) || shouldMaskLiteral(apn)) add(label)
                    addCustom(name)
                    addCustom(apn)
                } else {
                    addCustom(label)
                }
            }
            card.config?.let {
                add(it.identity)
                it.values.values.forEach { value -> (value.data as? String)?.let(::addCustom) }
            }
        }
    }.filter { it.isNotBlank() }.sortedByDescending { it.length }

    private val privateLiterals = secrets.map { secret ->
        val literal = Regex.escape(secret)
        Regex(if (secret.length < 4) "(?<![a-zA-Z0-9_])" + literal + "(?![a-zA-Z0-9_])" else literal)
    }

    fun maskLiterals(text: String) = privateLiterals.fold(text) { value, pattern ->
        pattern.replace(value, "<PRIVATE>")
    }

    fun outbound(text: String): String = maskLiterals(text).lineSequence().joinToString("\n") { line ->
        DiagnosticRedactor.redactLine(line, strictAiMode = true).text
    }

    // 生成摘要和出站二次过滤时保留字段语义，仍对基带版本做私有字面量检查。
    fun outboundField(key: String, value: String): String =
        if (key == "baseband" && DiagnosticRedactor.numericBaseband.matches(value)) maskLiterals(value)
        else outbound(value)

    fun filter(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.mapValues { (key, item) ->
            if (item is JsonPrimitive && item.isString) JsonPrimitive(outboundField(key, item.content))
            else filter(item)
        })
        is JsonArray -> JsonArray(value.map(::filter))
        is JsonPrimitive -> if (value.isString) JsonPrimitive(outbound(value.content)) else value
    }

    fun overview(alias: String, card: CapturedSim): SimOverview {
        val capability = card.capability?.let { c ->
            buildJsonObject {
                put("isRegistered", c.isRegistered)
                put("isRegistering", c.isRegistering)
                put("registrationTech", c.registrationTech.name)
                c.unregisteredReasonCode?.let { put("unregisteredReasonCode", it) }
                c.unregisteredExtraCode?.let { put("unregisteredExtraCode", it) }
                put("isVolteAvailable", c.isVolteAvailable)
                put("isVoWifiAvailable", c.isVoWifiAvailable)
                put("isVoNrAvailable", c.isVoNrAvailable)
                put("isVtAvailable", c.isVtAvailable)
                put("isNrNsaAvailable", c.isNrNsaAvailable)
                put("isNrSaAvailable", c.isNrSaAvailable)
                put("apnState", c.apnState.name)
                put("modifiedApnCount", c.modifiedApnCount)
            }
        }
        return SimOverview(alias, card.sim.simSlotIndex, card.capabilityStatus.name, card.configStatus.name, capability)
    }

    fun config(card: CapturedSim): JsonObject = buildJsonObject {
        val config = card.config ?: return@buildJsonObject
        put("wfcNameFormatConsistent", config.wfcNameFormatConsistent)
        for (feature in Feature.entries) putJsonObject(feature.name) {
            put("supported", feature in config.values)
            config.recovery[feature]?.let { put("recovery", it.name) }
            when (val value = config.values[feature]?.data) {
                is Boolean -> put("value", value)
                is Int -> put("value", value)
                is String -> put("isOverridden", value.isNotBlank())
            }
        }
    }
}
