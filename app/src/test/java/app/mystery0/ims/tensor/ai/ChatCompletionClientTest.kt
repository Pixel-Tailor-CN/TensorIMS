package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.*
import com.sun.net.httpserver.HttpServer

class ChatCompletionClientTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val transport = ScriptTransport()
    private val client = ChatCompletionClient(transport)
    private val done = "data: [DONE]\n\n"
    private val provider = AiProviderConfig(AiEndpointValidator.validateAndNormalize("https://example.org"), "model", "", true)
    private val unsupported = Frame("""{"error":{"param":"stream","code":"unsupported_parameter"}}""", 400)
    private fun chat(chunks: MutableList<String> = mutableListOf()) = runBlocking {
        client.streamChat(provider, listOf(ChatMessage("user", "q")), null, true, beforeRequest = {}) { chunks.add(it) }
    }

    @Test
    fun rejectsOversizedRequestPayload() {
        assertEquals(16 * 1024 * 1024, MAX_REQUEST_BYTES)
        val bounded = ChatCompletionClient(transport, maxRequestBytes = 1024)
        var attempted = false
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                bounded.streamChat(provider, listOf(ChatMessage("user", "x".repeat(1025))), null, true,
                    beforeRequest = { attempted = true }) {}
            }
        }
        assertFalse(attempted)
        assertTrue(transport.requests.isEmpty())
        assertEquals(0, transport.gets)
    }

    @Test
    fun streamsContentAndIgnoresUsageFrames() {
        val chunks = mutableListOf<String>()
        transport.respond = { Frame(delta("A") + "data: {\"choices\":[]}\n\n" + delta("B") + done, sse = true) }
        assertEquals("AB", chat(chunks).content)
        assertEquals(listOf("A", "B"), chunks)
    }

    @Test
    fun acceptsJsonWhenStreamIgnored() {
        assertEquals("ok", chat().content)
        assertEquals(1, transport.requests.size)
        assertTrue(transport.requests.single()["stream"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun fallsBackOnceForExplicitUnsupportedStream() {
        transport.respond = { if (it == 1) unsupported else Frame() }
        assertEquals("ok", chat().content)
        assertEquals(listOf(true, false), transport.requests.map { it["stream"]!!.jsonPrimitive.boolean })
    }

    @Test
    fun doesNotRetryUnknownFailures() {
        for (code in listOf(401, 429, 500, 0, -1)) {
            transport.requests.clear()
            transport.respond = {
                when (code) {
                    0 -> throw EOFException()
                    -1 -> throw java.net.SocketTimeoutException()
                    else -> Frame("{}", code)
                }
            }
            assertThrows(IOException::class.java) { chat() }
            assertEquals(1, transport.requests.size)
        }
    }

    @Test
    fun doesNotRetryAfterPartialContent() {
        for (tail in listOf("", "data: ${unsupported.text}\n\n")) {
            transport.requests.clear()
            val chunks = mutableListOf<String>()
            transport.respond = { Frame(delta("partial") + tail, sse = true) }
            assertThrows(IOException::class.java) { chat(chunks) }
            assertEquals(listOf("partial"), chunks)
            assertEquals(1, transport.requests.size)
        }
    }

    @Test
    fun neverExecutesTruncatedToolCall() {
        transport.respond = { Frame("data: " + toolFrame(listOf(OVERVIEW to "{}")).text.replace("\"message\"", "\"delta\"") + "\n\n", sse = true) }
        assertThrows(EOFException::class.java) { chat() }
        val session = sessionFixture(temp.root, transport)
        assertThrows(EOFException::class.java) { runBlocking { session.send("q") } }
        assertTrue(session.state.value.turns.single().traces.isEmpty())
        assertEquals(2, transport.requests.size)
        assertTrue("tools" in transport.requests.last())
        assertFalse(transport.requests.last().toString().contains("\"role\":\"tool\""))
        runBlocking { session.clear() }
    }

    @Test
    fun fetchesDistinctModelIds() {
        transport.respond = { Frame("""{"data":[{"id":"B"},{"id":"A"},{"id":"B"}]}""") }
        assertEquals(listOf("B", "A"), runBlocking { client.fetchModels(provider) })
        assertEquals(1, transport.gets)
    }

    @Test
    fun cancellationStopsPendingExchange() {
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            transport.respond = {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
            val job = launch { client.streamChat(provider, emptyList(), null, true, beforeRequest = {}) { fail() } }
            started.await()
            job.cancelAndJoin()
            assertTrue(stopped.isCompleted)
            assertEquals(1, transport.requests.size)
        }
    }

    @Test
    fun rejectsRedirectWithoutSecondRequest() {
        val redirected = java.util.concurrent.atomic.AtomicInteger()
        val headers = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
        val server = HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dest") { exchange ->
            redirected.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.createContext("/") { exchange ->
            headers.add(exchange.requestHeaders.containsKey("Authorization"))
            val code = exchange.requestURI.path.split('/')[1].toInt()
            exchange.responseHeaders.add("Location", "/dest")
            exchange.sendResponseHeaders(code, -1)
            exchange.close()
        }
        server.start()
        try {
            for (code in listOf(301, 302, 307, 308)) {
                val endpoint = AiEndpointValidator.validateAndNormalize("http://127.0.0.1:${server.address.port}/$code")
                val real = ChatCompletionClient(UrlTransport { require(!it.isLan) })
                assertThrows(IOException::class.java) {
                    runBlocking { real.fetchModels(AiProviderConfig(endpoint, "model", "", false)) }
                }
            }
            assertEquals(List(4) { false }, headers.toList())
            assertEquals(0, redirected.get())
        } finally { server.stop(0) }
    }

    @Test
    fun doesNotFallbackAgainAfterToolExecution() {
        transport.respond = { if (it == 1) toolFrame(listOf(OVERVIEW to "{}")) else unsupported }
        val session = sessionFixture(temp.root, transport)
        assertThrows(IOException::class.java) { runBlocking { session.send("q") } }
        assertEquals(2, transport.requests.size)
        assertEquals("tool", transport.requests.last()["messages"]!!.jsonArray.last().jsonObject["role"]!!.jsonPrimitive.content)
        runBlocking { session.clear() }
    }

    @Test
    fun ignoresEmptyTrailingDeltaAfterFinishReason() {
        val chunks = mutableListOf<String>()
        val stream = delta("Hello") +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":null}],\"usage\":{\"total_tokens\":10}}\n\n" +
            done
        transport.respond = { Frame(stream, sse = true) }
        assertEquals("Hello", chat(chunks).content)
        assertEquals(listOf("Hello"), chunks)

        // finish_reason 后夹带新正文仍必须拒绝。
        val bad = delta("Hello") +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            delta("Extra") + done
        transport.respond = { Frame(bad, sse = true) }
        assertThrows(IllegalArgumentException::class.java) { chat() }
    }

    @Test
    fun treatsLengthTruncationAsIncompleteWithoutExecutingTools() {
        val chunks = mutableListOf<String>()
        val stream = delta("partial answer") +
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c1\",\"function\":{\"name\":\"get_snapshot_overview\",\"arguments\":\"{}\"}}]},\"finish_reason\":\"length\"}]}\n\n" +
            done
        transport.respond = { Frame(stream, sse = true) }
        assertThrows(EOFException::class.java) { chat(chunks) }
        assertEquals(listOf("partial answer"), chunks)
    }

    @Test
    fun handlesNonJsonHttp400ErrorBodyWithoutSerializationCrash() {
        transport.respond = { Frame("<html>Bad Request</html>", status = 400) }
        val ex = assertThrows(IOException::class.java) { chat() }
        assertEquals("HTTP 400", ex.message)
    }
}

internal class Frame(val text: String = """{"choices":[{"message":{"content":"ok"}}]}""", val status: Int = 200, val sse: Boolean = false)
internal fun delta(value: String) = "data: {\"choices\":[{\"delta\":{\"content\":\"$value\"}}]}\n\n"

internal class ScriptTransport : LlmTransport {
    val requests = mutableListOf<JsonObject>()
    var gets = 0
    var respond: suspend (Int) -> Frame = { Frame() }
    override suspend fun <T> exchange(provider: AiProviderConfig, body: ByteArray?, receive: (Int, String, InputStream) -> T): T {
        if (body == null) gets++ else requests.add(Json.parseToJsonElement(body.decodeToString()).jsonObject)
        val frame = respond(requests.size)
        return receive(frame.status, if (frame.sse) "text/event-stream" else "application/json", frame.text.byteInputStream())
    }
}

internal fun toolFrame(calls: List<Pair<String, String>>): Frame {
    val list = calls.mapIndexed { i, pair -> ToolCall("id$i", FunctionCall(pair.first, pair.second)) }
    return Frame("""{"choices":[{"message":{"reasoning_content":"opaque\n思考","tool_calls":${wire.encodeToString(list)}}}]}""")
}
