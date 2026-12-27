package app.mystery0.ims.tensor.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

internal const val MAX_TOOL_CALLS_PER_REPLY = 16

/** 仅由完整 JSON 或已见 DONE 的 SSE 解析器调用 finish。 */
internal class ToolCallAssembler {
    private class Parts {
        val id = StringBuilder()
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    private var implicit = false
    private val parts = sortedMapOf<Int, Parts>()

    fun append(calls: List<CallFragment>, streaming: Boolean = true) {
        require(calls.size <= MAX_TOOL_CALLS_PER_REPLY)
        for ((position, call) in calls.withIndex()) {
            require(call.type == null || call.type == "function")
            if (streaming && call.index == null) {
                require(calls.size == 1 && parts.keys.all { it == 0 })
                implicit = true
            }
            val index = call.index ?: position
            require(index in 0 until MAX_TOOL_CALLS_PER_REPLY && (!implicit || index == 0))
            if (!streaming) require(index == position)
            val item = parts.getOrPut(index) { Parts() }
            item.id.append(call.id.orEmpty())
            item.name.append(call.function?.name.orEmpty())
            item.arguments.append(call.function?.arguments.orEmpty())
            require(item.id.length <= 256 && item.name.length <= 96 && item.arguments.length <= 16384)
        }
    }

    fun finish(): List<ToolCall> {
        require(parts.keys.toList() == (0 until parts.size).toList())
        val ids = mutableSetOf<String>()
        return parts.values.map {
            val id = it.id.toString()
            val name = it.name.toString()
            require(id.isNotBlank() && ids.add(id) && name.isNotBlank())
            val args = it.arguments.toString().ifEmpty { "{}" }
            Json.parseToJsonElement(args).jsonObject
            ToolCall(id, FunctionCall(name, args))
        }
    }
}
