package app.mystery0.ims.tensor.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal val wire = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

@Serializable
internal data class ChatMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
)

@Serializable
internal data class ToolCall(val id: String, val function: FunctionCall, val type: String = "function")

@Serializable
internal data class FunctionCall(val name: String, val arguments: String)

@Serializable
internal class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val stream: Boolean,
    val tools: List<JsonObject>?,
    val n: Int = 1,
)

@Serializable
internal class ResponseFrame(val choices: List<Choice> = emptyList(), val error: ApiError? = null)

@Serializable
internal class ApiError(val message: String = "", val param: String? = null, val code: String? = null)

@Serializable
internal class Choice(
    val delta: Delta? = null,
    val message: Delta? = null,
    @SerialName("finish_reason") val finish: String? = null,
)

@Serializable
internal class Delta(
    val content: String? = null,
    @SerialName("reasoning_content") val reasoning: String? = null,
    @SerialName("tool_calls") val calls: List<CallFragment>? = null,
)

@Serializable
internal class CallFragment(
    val index: Int? = null,
    val id: String? = null,
    val type: String? = null,
    val function: FunctionFragment? = null,
)

@Serializable
internal class FunctionFragment(val name: String? = null, val arguments: String? = null)

@Serializable
internal class ModelList(val data: List<ModelId>)

@Serializable
internal class ModelId(val id: String)
