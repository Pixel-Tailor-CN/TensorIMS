package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

class AiSessionManagerTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val base = "https://example.org"
    private val transport = ScriptTransport()
    private val fixture = lazy { sessionFixture(temp.root, transport) }
    private val manager by fixture
    @org.junit.After fun close() {
        if (fixture.isInitialized()) runBlocking { manager.clear() }
    }
    private fun send() = runBlocking { manager.send("q") }
    private fun messages() = transport.requests.last()["messages"]!!.jsonArray.map { it.jsonObject }
    private fun replies() = messages().filter { it["role"] == JsonPrimitive("tool") }
    private fun round(vararg calls: Pair<String, String>) {
        transport.respond = { if (it == 1) toolFrame(calls.toList()) else Frame() }
        send()
        assertEquals(2, transport.requests.size)
    }
    private fun loop(batch: Int, large: Boolean = false) {
        transport.respond = { index ->
            if ("tools" !in transport.requests.last()) Frame() else toolFrame(List(batch) { i ->
                val n = index * batch + i
                val word = if (large) "large$n!" else "missing$n"
                SEARCH to """{"source":"radio_logcat","keywords":["$word"]}"""
            })
        }
        send()
        assertFalse("tools" in transport.requests.last())
        assertEquals("ok", manager.state.value.turns.single().answer)
    }

    @Test
    fun preservesReasoningContentAcrossToolRound() {
        round(OVERVIEW to "{}")
        val assistant = messages().single { it["role"] == JsonPrimitive("assistant") }
        assertEquals("opaque\n思考", assistant["reasoning_content"]!!.jsonPrimitive.content)
        assertEquals("ok", manager.state.value.turns.single().answer)

        // 工具调用前可能已有正文。界面补段落分隔，发回模型的消息仍保留原文。
        val call = ToolCall("intro", FunctionCall(OVERVIEW, "{}"))
        for (suffix in listOf("", "\n")) {
            val intro = "Reading the snapshot." + suffix
            val first = ChatMessage("assistant", intro, listOf(call), reasoningContent = "private")
            val start = transport.requests.size
            transport.respond = { index ->
                if (index == start + 1) Frame("""{"choices":[{"message":${wire.encodeToString(first)}}]}""")
                else Frame(delta("") + delta("## 1. ") + delta("Facts") + "data: [DONE]\n\n", sse = true)
            }
            send()
            assertEquals(intro + (if (suffix.isEmpty()) "\n\n" else "") + "## 1. Facts",
                manager.state.value.turns.last().answer)
            val previous = messages().last { it["role"] == JsonPrimitive("assistant") }
            assertEquals(JsonPrimitive(intro), previous["content"])
            assertEquals(JsonPrimitive("private"), previous["reasoning_content"])
        }
    }

    @Test
    fun pairsEveryToolReplyWithCallId() {
        round(OVERVIEW to "{}", COMPARE to "{}")
        val replies = replies()
        assertEquals(listOf("id0", "id1"), replies.map { it["tool_call_id"]!!.jsonPrimitive.content })
        assertTrue(replies.all { it["content"]!!.jsonPrimitive.content.isNotBlank() })
    }

    @Test
    fun doesNotConnectBeforeConfigurationAndConsent() {
        val empty = sessionFixture(temp.newFolder(), transport, configured = false)
        try {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { empty.send("q") } }
            runBlocking { empty.saveProvider(empty.providers.prepare(base, "model")) }
            assertThrows(IllegalStateException::class.java) { runBlocking { empty.send("q") } }
            assertTrue(transport.requests.isEmpty())
        } finally { runBlocking { empty.clear() } }
    }

    @Test
    fun resetsHistoryWhenProviderChanges() {
        runBlocking {
            for ((address, model, token) in listOf(Triple("https://other.org", "model", ""),
                Triple("https://other.org", "other", ""), Triple("https://other.org", "other", "changed"))) {
                manager.send("old-private")
                manager.send("older")
                val id = manager.state.value.sessionId
                val next = manager.providers.prepare(address, model, token)
                manager.saveProvider(next)
                assertNotEquals(id, manager.state.value.sessionId)
                assertTrue(manager.state.value.turns.isEmpty())
                assertNull(manager.state.value.snapshot)
                manager.providers.confirm(next.providerSessionFingerprint)
                manager.capture()
                manager.send("fresh")
                assertFalse("old-private" in transport.requests.last().toString())
                assertEquals(listOf("system", "user"), messages().map { it["role"]!!.jsonPrimitive.content })
            }
        }
    }

    @Test
    fun keepsSessionOnStreamToggle() {
        runBlocking {
            manager.send("previous")
            val before = manager.state.value
            manager.saveProvider(manager.providers.prepare(base, "model", stream = false))
            assertEquals(before, manager.state.value)
            manager.send("next")
            assertTrue("previous" in messages().toString())
            assertEquals(JsonPrimitive(false), transport.requests.last()["stream"])
        }
    }

    @Test
    fun pinsSnapshotDuringToolLoop() {
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val id = manager.state.value.snapshot!!.snapshotId
            transport.respond = { if (it == 1) toolFrame(listOf(OVERVIEW to "{}")) else {
                started.complete(Unit)
                release.await()
                Frame()
            } }
            val job = launch { manager.send("q") }
            started.await()
            try {
                assertThrows(IllegalStateException::class.java) { runBlocking { manager.capture() } }
                val before = manager.state.value
                assertTrue(before.busy)
                manager.focus(7)
                assertEquals(before, manager.state.value)
            } finally {
                release.complete(Unit)
            }
            job.join()
            assertTrue(id in replies().single().toString())
            assertEquals(id, manager.state.value.snapshot!!.snapshotId)
            assertNull(manager.evidence(EvidenceRef(id, "unknown_stream", lineNumber = 1), null))
            manager.focus(7)
            assertEquals(7, manager.state.value.lockedSubId)
        }
    }

    @Test
    fun limitsModelRequestsToTwelve() {
        loop(1)
        assertEquals(12, transport.requests.size)
        assertEquals(11, replies().size)
        assertTrue(manager.state.value.turns.single().limited)
    }

    @Test
    fun limitsToolsToSixteen() {
        loop(4)
        assertEquals(16, replies().size)
        assertEquals(5, transport.requests.size)
        assertTrue(manager.state.value.turns.single().limited)
    }

    @Test
    fun rejectsFiveCallsInSingleReply() {
        transport.respond = { toolFrame(List(5) { OVERVIEW to "{}" }) }
        assertThrows(IllegalArgumentException::class.java) { send() }
        assertTrue(manager.state.value.turns.single().traces.isEmpty())
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun limitsTotalToolOutputToNinetySixKiB() {
        loop(2, large = true)
        val bodies = replies().map { it["content"]!!.jsonPrimitive.content }
        assertTrue(bodies.sumOf { it.toByteArray().size } in 80000..98304)
        assertTrue("LIMIT" in bodies)
        assertTrue(bodies.size < 16)
        assertTrue(manager.state.value.turns.single().limited)
    }

    @Test
    fun deduplicatesEquivalentArguments() {
        round(SEARCH to """{"source":"radio_logcat","keywords":["ims"]}""",
            SEARCH to """{"keywords":["ims"],"ignore_case":true,"source":"radio_logcat"}""")
        assertTrue("matches" in replies().first().toString())
        assertEquals("CACHED: see previous result", replies().last()["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun stopsRepeatedToolLoop() {
        transport.respond = { if (it < 4) toolFrame(listOf(OVERVIEW to "{}")) else Frame() }
        send()
        assertEquals(4, transport.requests.size)
        assertFalse("tools" in transport.requests.last())
        assertEquals(2, replies().count { "CACHED" in it.toString() })
    }

    @Test
    fun clearsSessionAndCancelsInFlightRequest() {
        runBlocking {
            val started = CompletableDeferred<Unit>()
            transport.respond = { started.complete(Unit); awaitCancellation() }
            val id = manager.state.value.sessionId
            val job = launch { manager.send("q") }
            started.await()
            manager.clear()
            job.join()
            assertTrue(job.isCancelled)
            assertNotEquals(id, manager.state.value.sessionId)
            assertTrue(manager.state.value.turns.isEmpty())
            assertNull(manager.state.value.snapshot)
            assertFalse(temp.root.resolve("snapshots").exists())
        }
    }

    @Test
    fun keepsIncompleteAnswerOutOfProtocolHistory() {
        transport.respond = { if (it == 1) Frame(delta("broken-answer") +
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"unfinished\"}]}}]}\n\n", sse = true) else Frame() }
        assertThrows(java.io.EOFException::class.java) { send() }
        assertTrue(manager.state.value.turns.single().incomplete)
        assertEquals("broken-answer", manager.state.value.turns.single().answer)
        runBlocking { manager.send("fresh") }
        assertEquals(listOf("system", "user"), messages().map { it["role"]!!.jsonPrimitive.content })
        assertFalse("broken-answer" in messages().toString())
        assertFalse("unfinished" in messages().toString())
    }
}

internal fun sessionFixture(root: File, transport: ScriptTransport, configured: Boolean = true): AiSessionManager {
    val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val repo = AiProviderRepository(DiskCredentials(root.resolve("credentials")), "app.mystery0.ims.tensor") { key }
    val manager = AiSessionManager(repo, ChatCompletionClient(transport), { 1000L }) {
        snapshotStore(root.resolve("snapshots")) { dir ->
            dir.resolve("radio_logcat.txt").writeText("IMS\n" + (1..24).joinToString("") { "large$it!" + "x".repeat(7400) + "\n" })
            sampleCapture()
        }
    }
    runBlocking {
        if (configured) {
            val config = repo.prepare("https://example.org", "model")
            manager.saveProvider(config)
            repo.confirm(config.providerSessionFingerprint)
        }
        manager.capture()
    }
    return manager
}
