package app.mystery0.ims.tensor.ai

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.EOFException
import java.io.InputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext

internal interface LlmTransport {
    suspend fun <T> exchange(
        provider: AiProviderConfig,
        body: ByteArray?,
        receive: (Int, String, InputStream) -> T,
    ): T
}

internal class UrlTransport(private val checkPermission: (AiEndpoint) -> Unit) : LlmTransport {
    constructor(context: Context) : this({ endpoint ->
        if (Build.VERSION.SDK_INT >= 37 && endpoint.requiresLocalNetworkPermission(Build.VERSION.SDK_INT)) {
            check(context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED)
        }
    })
    override suspend fun <T> exchange(
        provider: AiProviderConfig,
        body: ByteArray?,
        receive: (Int, String, InputStream) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val endpoint = AiEndpointValidator.validateAndNormalize(provider.baseUrl)
        require(endpoint == provider.endpoint)
        checkPermission(endpoint)
        val connection = AtomicReference<HttpURLConnection>()
        val stream = AtomicReference<InputStream>()
        fun close() {
            val socket = connection.getAndSet(null)
            val input = stream.getAndSet(null)
            try {
                socket?.disconnect()
            } finally {
                input?.close()
            }
        }
        // 取消回调不能在主线程等待读阻塞结束。独立 IO 调度同时覆盖等待首包的情形。
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { close() } }
        }
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            val result = runCatching {
                val path = if (body == null) "/models" else "/chat/completions"
                val http = URL(endpoint.baseUrl + path).openConnection() as HttpURLConnection
                connection.set(http)
                try {
                    http.instanceFollowRedirects = false
                    http.useCaches = false
                    http.connectTimeout = 15_000
                    http.readTimeout = 60_000
                    http.requestMethod = if (body == null) "GET" else "POST"
                    if (provider.hasKey) http.setRequestProperty("Authorization", "Bearer ${provider.apiKey}")
                    if (body != null) {
                        http.doOutput = true
                        http.setFixedLengthStreamingMode(body.size)
                        http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        check(continuation.isActive)
                        http.outputStream.use { it.write(body) }
                    }
                    check(continuation.isActive)
                    val status = http.responseCode
                    if (status in 300..399) throw IOException("Redirect rejected")
                    if (status !in 200..299 && status !in listOf(400, 422)) throw IOException("HTTP $status")
                    val input = if (status in 200..299) http.inputStream else http.errorStream
                    stream.set(input)
                    check(continuation.isActive)
                    receive(status, http.contentType.orEmpty(), input ?: throw IOException("HTTP $status"))
                } finally {
                    runCatching { close() }
                }
            }
            continuation.resumeWith(result)
        }
    }
}

internal const val MAX_REQUEST_BYTES = 16 * 1024 * 1024

// 单次对话请求与整轮检索共用超时策略，无限制时仍传播调用方取消。
internal suspend fun <T> AiLookupLimits.withLookupTimeout(block: suspend CoroutineScope.() -> T): T =
    if (isUnlimited) coroutineScope(block) else withTimeout(600_000, block)

internal class ChatCompletionClient(
    private val transport: LlmTransport,
    private val maxRequestBytes: Int = MAX_REQUEST_BYTES,
) {
    private class UnsupportedStream : IOException()

    private fun readBody(input: InputStream): String {
        val bytes = input.readNBytes(MAX_RESPONSE + 1)
        require(bytes.size <= MAX_RESPONSE)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    suspend fun fetchModels(provider: AiProviderConfig): List<String> = withTimeout(180_000) {
        transport.exchange(provider, null) { status, _, input ->
            if (status !in 200..299) throw IOException("HTTP $status")
            wire.decodeFromString<ModelList>(readBody(input)).data.map { it.id }.distinct()
        }
    }

    suspend fun streamChat(
        provider: AiProviderConfig,
        messages: List<ChatMessage>,
        tools: List<kotlinx.serialization.json.JsonObject>?,
        allowFallback: Boolean,
        streamEnabled: Boolean = provider.stream,
        beforeRequest: () -> Unit,
        onText: (String) -> Unit,
    ): ChatMessage = provider.lookupLimits.withLookupTimeout {
        suspend fun send(stream: Boolean): ChatMessage {
            val body = wire.encodeToString(ChatRequest(provider.modelId, messages, stream, tools)).toByteArray()
            require(body.size <= maxRequestBytes) { "Request payload too large" }
            beforeRequest()
            return transport.exchange(provider, body) { status, type, input ->
                if (status !in 200..299) {
                    if (stream && status in listOf(400, 422)) {
                        val error = runCatching { wire.decodeFromString<ResponseFrame>(readBody(input)).error }.getOrNull()
                        if (error != null && explicitlyUnsupported(error)) throw UnsupportedStream()
                    }
                    throw IOException("HTTP $status")
                }
                val text = StringBuilder()
                val reasoning = StringBuilder()
                var hasReasoning = false
                var received = false
                val assembler = ToolCallAssembler()
                var finish: String? = null
                val sse = stream && !type.contains("application/json", ignoreCase = true)
                fun consume(raw: String) {
                    val frame = wire.decodeFromString<ResponseFrame>(raw)
                    frame.error?.let {
                        if (stream && !received && explicitlyUnsupported(it)) throw UnsupportedStream()
                        throw IOException("Provider error")
                    }
                    if (frame.choices.isEmpty()) return
                    val choice = frame.choices.single()
                    val delta = requireNotNull(if (sse) choice.delta else choice.message)
                    val hasPayload = !delta.content.isNullOrEmpty() || delta.reasoning != null || !delta.calls.isNullOrEmpty()
                    if (finish != null) {
                        // 部分兼容网关在 finish_reason 之后会补发仅带 usage 的空 delta 收尾帧。
                        require(!hasPayload && (choice.finish == null || choice.finish == finish))
                        return
                    }
                    delta.content?.takeIf { it.isNotEmpty() }?.let {
                        received = true
                        text.append(it)
                        onText(it)
                    }
                    delta.reasoning?.let {
                        received = true
                        hasReasoning = true
                        reasoning.append(it)
                    }
                    delta.calls?.let {
                        received = true
                        assembler.append(it, sse)
                    }
                    if (choice.finish != null) finish = choice.finish
                }
                if (sse) SseEventParser().parse(input, ::consume) else consume(readBody(input))
                require(finish == null || finish in setOf("stop", "tool_calls", "length"))
                // 输出达到 max_tokens 截断时绝不执行半截工具调用，保留已输出的文本并按不完整处理。
                if (finish == "length") throw EOFException("Truncated by length")
                val calls = assembler.finish()
                require(calls.isNotEmpty() || text.isNotEmpty())
                require(finish != "tool_calls" || calls.isNotEmpty())
                ChatMessage("assistant", text.toString().ifEmpty { null }, calls.ifEmpty { null },
                    reasoningContent = if (hasReasoning) reasoning.toString() else null)
            }
        }
        try {
            send(streamEnabled)
        } catch (unsupported: UnsupportedStream) {
            if (!allowFallback || !streamEnabled) throw unsupported
            send(false)
        }
    }

    private fun explicitlyUnsupported(error: ApiError): Boolean {
        if (error.param == "stream" && error.code in setOf("unsupported_parameter", "unsupported_value")) return true
        return Regex("""(?i)\bstream(?:ing)?\b.{0,24}(?:unsupported|not supported)|(?:does not support|unsupported|unknown parameter).{0,24}\bstream(?:ing)?\b""")
            .containsMatchIn(error.message)
    }
}
