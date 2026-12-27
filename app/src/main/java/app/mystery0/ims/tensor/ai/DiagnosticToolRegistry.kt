package app.mystery0.ims.tensor.ai

import app.mystery0.ims.tensor.model.Feature
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext

internal enum class DiagnosticSource {
    RADIO_LOGCAT, DUMPSYS_CARRIER_CONFIG, DUMPSYS_PHONE, DUMPSYS_ISUB, DUMPSYS_TELEPHONY_REGISTRY, APP_LOGCAT;
    val fileName get() = name.lowercase() + ".txt"
    companion object {
        fun parseOrNull(raw: String) = entries.singleOrNull { it.name.lowercase() == raw }
        fun parse(raw: String) = parseOrNull(raw) ?: throw NoSuchElementException("Unknown diagnostic source")
    }
}

@Serializable
private class Inspect(@SerialName("sim_alias") val alias: String, @SerialName("key_filter") val filter: String? = null)

@Serializable
private class Compare(@SerialName("sim_alias") val alias: String? = null)

@Serializable
private class Search(
    val source: String,
    val keywords: List<String>,
    @SerialName("match_mode") val mode: String = "ANY",
    @SerialName("ignore_case") val ignoreCase: Boolean = true,
    @SerialName("context_lines") val context: Int = 0,
    @SerialName("from_tail") val tail: Boolean = true,
    @SerialName("cursor_line") val cursor: Int? = null,
)

@Serializable
private class Proposal(
    @SerialName("sim_alias") val alias: String,
    val changes: JsonObject,
    val summary: String,
    @SerialName("evidence_refs") val evidence: List<EvidenceRef>,
    @SerialName("navigation_hint") val hint: NavigationHint = NavigationHint.NONE,
)

internal const val OVERVIEW = "get_snapshot_overview"
internal const val INSPECT = "inspect_sim_carrier_config"
internal const val SEARCH = "search_diagnostic_stream"
internal const val COMPARE = "compare_with_previous_snapshot"
internal const val PROPOSE = "propose_ims_config_draft"

internal val toolDefinitions = buildList {
    fun define(name: String, description: String, fields: String = "", vararg required: String) {
        add(buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", name)
                put("description", description)
                putJsonObject("parameters") {
                    put("type", "object")
                    put("additionalProperties", false)
                    put("properties", Json.parseToJsonElement("{$fields}"))
                    put("required", Json.encodeToJsonElement(required.toList()))
                }
            }
        })
    }
    val alias = """"sim_alias":{"type":"string"}"""
    define(OVERVIEW, "读取当前快照概览、采集完整性和各卡能力")
    define(INSPECT, "读取单卡配置，选填 dump 键子串", """$alias,"key_filter":{"type":"string"}""", "sim_alias")
    define(COMPARE, "按卡身份对比上一份快照", alias)
    val logSources = DiagnosticSource.entries.map { it.name.lowercase() }
    define(SEARCH, "按字面量检索，默认从最新行向前", """
        "source":{"type":"string","enum":${Json.encodeToString(logSources)}},
        "keywords":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":5},
        "match_mode":{"type":"string","enum":["ALL","ANY"]},"ignore_case":{"type":"boolean"},
        "context_lines":{"type":"integer","minimum":0,"maximum":3},"from_tail":{"type":"boolean"},
        "cursor_line":{"type":"integer","minimum":1}
    """, "source", "keywords")
    val features = AiDraftPolicy.allowed.joinToString(",") {
        val type = when (it) {
            Feature.USSD_METHOD -> """{"type":"integer","enum":[0,1,2,3]}"""
            Feature.FIVE_G_NR_MODE -> """{"type":"integer","enum":[0,1,2]}"""
            else -> """{"type":"boolean"}"""
        }
        "\"${it.name}\":$type"
    }
    val evidenceSources = listOf("carrier_config") + logSources
    val evidenceRule = "source=carrier_config 时必填 feature 并省略 lineNumber，" +
        "其余六类日志源必填该源 1..lines 范围内的 lineNumber 并省略 feature。"
    define(PROPOSE, "仅构造单卡建议。证据使用当前 snapshotId。$evidenceRule", """
        $alias,"changes":{"type":"object","properties":{$features},"additionalProperties":false,"minProperties":1,"maxProperties":6},
        "summary":{"type":"string"},"evidence_refs":{"type":"array","description":"$evidenceRule",
        "minItems":1,"maxItems":12,"items":{
        "type":"object","additionalProperties":false,"required":["snapshotId","source"],"properties":{
        "snapshotId":{"type":"string"},"source":{"type":"string","enum":${Json.encodeToString(evidenceSources)}},
        "lineNumber":{"type":"integer","minimum":1,"description":"仅日志源必填，取值 1..lines"},
        "feature":{"type":"string","description":"仅 carrier_config 必填，使用配置项枚举名"}}}},
        "navigation_hint":{"type":"string","enum":${Json.encodeToString(NavigationHint.entries.map { it.name })}}
    """, "sim_alias", "changes", "summary", "evidence_refs")
}

internal class LocalTool(val key: String, val execute: suspend () -> String)

/** 每轮新建，只接收冻结代际，不持有 Context、特权连接或写入接口。 */
internal class DiagnosticToolRegistry(
    private val current: DiagnosticSnapshot,
    private val previous: DiagnosticSnapshot?,
    private val sessionId: String,
    private val lockedSubId: Int?,
) {
    var suggestion: DraftSuggestion? = null
        private set

    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }

    private fun safe(value: JsonElement): String =
        current.policy.filter(previous?.policy?.filter(value) ?: value).toString()

    /** 整批先严格解析工具参数和未知字段，再按顺序运行，拒绝半批执行。 */
    fun prepare(call: ToolCall): LocalTool {
        val args = Json.parseToJsonElement(call.function.arguments).jsonObject
        fun tool(normalized: JsonElement, execute: suspend () -> String) =
            LocalTool("${current.id}/${call.function.name}/${canonical(normalized)}", execute)
        return when (call.function.name) {
            OVERVIEW -> {
                require(args.isEmpty())
                tool(args) { safe(Json.encodeToJsonElement(current.overview)) }
            }
            INSPECT -> {
                val request = Json.decodeFromJsonElement<Inspect>(args)
                tool(wire.encodeToJsonElement(request)) { inspect(request) }
            }
            SEARCH -> {
                val request = Json.decodeFromJsonElement<Search>(args)
                tool(wire.encodeToJsonElement(request)) { search(request) }
            }
            COMPARE -> {
                val request = Json.decodeFromJsonElement<Compare>(args)
                tool(wire.encodeToJsonElement(request)) { compare(request.alias) }
            }
            PROPOSE -> {
                val request = Json.decodeFromJsonElement<Proposal>(args)
                tool(wire.encodeToJsonElement(request)) {
                    check(suggestion == null) { "DRAFT_LIMIT" }
                    suggestion = AiDraftPolicy.propose(current, sessionId, lockedSubId, request.alias,
                        request.changes, request.summary, request.evidence, request.hint)
                    """{"status":"DRAFT_ONLY"}"""
                }
            }
            else -> error("UNKNOWN_TOOL")
        }
    }

    private suspend fun inspect(request: Inspect): String {
        val values = current.manifest.configs.getValue(request.alias)
        val base = buildJsonObject {
            put("snapshotId", current.id)
            put("simAlias", request.alias)
            put("carrier_config", values)
        }
        val key = request.filter ?: return safe(base)
        return search(Search("dumpsys_carrier_config", listOf(key)), base)
    }

    private suspend fun search(request: Search, base: JsonObject? = null): String {
        val source = DiagnosticSource.parse(request.source)
        val words = request.keywords
        require(words.size in 1..5 && words.all { it.isNotBlank() && it.length <= 128 })
        require(request.context in 0..3 && request.mode in listOf("ANY", "ALL"))
        val info = current.overview.sources.getValue(request.source)
        val file = current.directory.resolve(source.fileName)
        require(file.isFile && file.length() <= 4L * 1024 * 1024)
        val cursor = request.cursor ?: if (request.tail) info.lines else 1
        if (request.cursor != null) require(cursor in 1..info.lines)
        val matches = mutableListOf<JsonElement>()
        fun result(next: Int?) = safe(buildJsonObject {
            if (base != null) {
                base.forEach { (key, value) -> put(key, value) }
                put("dumpNote", "仅供辅助核对，非单卡最终合并值")
            }
            put("status", info.status)
            put("matches", JsonArray(matches))
            put("hasMore", next != null)
            if (next != null) put("nextCursorLine", next)
        })
        // 文件均有硬上限。只记录换行偏移，避免大量短行产生无界对象集合。
        val data = file.readBytes()
        val starts = IntArray(info.lines + 1)
        var count = 0
        for (i in data.indices) if (data[i] == 10.toByte()) starts[++count] = i + 1
        require(count == info.lines)
        fun line(number: Int) = data.decodeToString(starts[number - 1], starts[number] - 1)
        val range = if (request.tail) cursor downTo 1 else cursor..count
        for (number in range) {
            coroutineContext.ensureActive()
            val text = line(number)
            fun hit(word: String) = text.contains(word, request.ignoreCase)
            if (!(if (request.mode == "ALL") words.all(::hit) else words.any(::hit))) continue
            if (matches.size == 40) return result(number)
            val masked = current.policy.maskLiterals(text)
            fun entry(context: Int, length: Int) = buildJsonObject {
                put("snapshotId", current.id)
                put("source", request.source)
                put("lineNumber", number)
                put("matchedLine", masked.take(length))
                if (length < masked.length) put("clipped", true)
                put("contextBefore", JsonArray((maxOf(1, number - context) until number).map { JsonPrimitive(line(it)) }))
                put("contextAfter", JsonArray((number + 1..minOf(count, number + context)).map { JsonPrimitive(line(it)) }))
            }
            var length = masked.length
            var context = request.context
            while (true) {
                matches += entry(context, length)
                if (result(Int.MAX_VALUE).toByteArray().size <= 8192) break
                matches.removeAt(matches.lastIndex)
                if (matches.isNotEmpty()) return result(number)
                if (context > 0) context-- else {
                    require(length > 1)
                    length /= 2
                }
            }
        }
        return result(null)
    }

    private fun compare(alias: String?): String {
        val old = previous ?: return """{"error":"NO_PREVIOUS"}"""
        val cards = current.policy.cards
        if (alias != null) require(alias in cards)
        return safe(buildJsonObject {
            put("snapshotId", current.id)
            put("previousSnapshotId", old.id)
            for ((name, card) in cards) {
                if (alias != null && name != alias) continue
                val identity = card.config?.identity
                val prior = old.policy.cards.entries.singleOrNull {
                    !identity.isNullOrBlank() && it.value.config?.identity == identity
                }
                if (prior == null) {
                    put(name, "IDENTITY_NOT_COMPARABLE")
                    continue
                }
                putJsonObject(name) {
                    val before = old.policy.overview(prior.key, prior.value).capability
                    val after = current.policy.overview(name, card).capability
                    if (before == null || after == null) put("capability", "UNAVAILABLE")
                    else put("capability", diff(before, after))
                    // 读取时 TargetConfigMapper.nrModeOf 已归一化无序数组，未知模式也保留编码。
                    put("config", diff(old.policy.config(prior.value), current.policy.config(card)))
                }
            }
        })
    }

    private fun diff(before: JsonObject, after: JsonObject) = buildJsonObject {
        for (key in before.keys + after.keys) {
            val a = before[key]
            val b = after[key]
            if (a == null || b == null || listOf(a, b).any { it is JsonObject && it["supported"] == JsonPrimitive(false) }) {
                put(key, "UNAVAILABLE")
            } else if (a != b) putJsonObject(key) {
                put("before", a)
                put("after", b)
            }
        }
    }
}
