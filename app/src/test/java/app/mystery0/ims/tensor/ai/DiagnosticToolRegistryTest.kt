package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

class DiagnosticToolRegistryTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private var text = "IMS\n403\nims 403\n"
    private val card = sampleCard()
    private val config = card.config!!
    private val snap by lazy { snapshot(temp.newFolder(), text, card) }
    private val registry by lazy { DiagnosticToolRegistry(snap, null, "session", null) }
    private fun compare(now: CapturedSim, before: CapturedSim = card) = runBlocking {
        DiagnosticToolRegistry(snapshot(temp.newFolder(), text, now), snapshot(temp.newFolder(), text, before),
            "session", null).prepare(tool(COMPARE)).execute()
    }
    private fun execute(name: String, args: String) = runBlocking { registry.prepare(tool(name, args)).execute() }
    private fun search(words: List<String> = listOf("ims"), extra: String = "", source: String = "radio_logcat") =
        Json.parseToJsonElement(execute(SEARCH, """{"source":"$source","keywords":${Json.encodeToString(words)}$extra}""")).jsonObject
    private fun numbers(page: JsonObject) = page["matches"]!!.jsonArray.map { it.jsonObject["lineNumber"]!!.jsonPrimitive.int }

    @Test
    fun exposesExactlyFiveLocalTools() {
        val names = toolDefinitions.map { it["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(5, names.size)
        assertEquals(setOf("get_snapshot_overview", "inspect_sim_carrier_config", "compare_with_previous_snapshot",
            "search_diagnostic_stream", "propose_ims_config_draft"), names.toSet())
        val proposal = toolDefinitions.single { it["function"]!!.jsonObject["name"] == JsonPrimitive(PROPOSE) }
        val params = proposal["function"]!!.jsonObject["parameters"]!!.jsonObject
        val refs = params["properties"]!!.jsonObject["evidence_refs"]!!.jsonObject
        assertEquals(JsonPrimitive(12), refs["maxItems"])
        val fields = refs["items"]!!.jsonObject["properties"]!!.jsonObject
        val sources = listOf("carrier_config") + DiagnosticSource.entries.map { it.name.lowercase() }
        assertEquals(Json.encodeToJsonElement(sources), fields["source"]!!.jsonObject["enum"])
        assertEquals(JsonPrimitive(1), fields["lineNumber"]!!.jsonObject["minimum"])
    }

    @Test
    fun rejectsUnknownToolAndExtraFields() {
        assertThrows(IllegalStateException::class.java) { registry.prepare(tool("run_shell")) }
        assertThrows(kotlinx.serialization.SerializationException::class.java) { search(extra = ""","command":"id"""") }
    }

    @Test
    fun rejectsPathTraversalSources() {
        for (source in listOf("../radio_logcat", "/tmp/log", "manifest.json", "other")) {
            assertThrows(NoSuchElementException::class.java) { search(source = source) }
        }
    }

    @Test
    fun matchesKeywordsWithAllAndAny() {
        assertEquals(listOf(3), numbers(search(listOf("IMS", "403"), ""","match_mode":"ALL"""")))
        assertEquals(listOf(3, 2, 1), numbers(search(listOf("IMS", "403"), ""","match_mode":"ANY"""")))
    }

    @Test
    fun usesLiteralKeywordsWithoutRegex() {
        text = "plain\naaa\nliteral .* (a+)+\n"
        for (term in listOf(".*", "(a+)+")) assertEquals(listOf(3), numbers(search(listOf(term))))
    }

    @Test
    fun limitsKeywordAndContextCounts() {
        for (size in listOf(0, 6)) assertThrows(IllegalArgumentException::class.java) { search(List(size) { "ims" }) }
        for (size in listOf(1, 5)) assertEquals(2, numbers(search(List(size) { "ims" })).size)
        for (context in listOf(-1, 4)) assertThrows(IllegalArgumentException::class.java) { search(extra = ""","context_lines":$context""") }
        for (context in listOf(0, 3)) assertEquals(2, numbers(search(extra = ""","context_lines":$context""")).size)
        assertThrows(IllegalArgumentException::class.java) { search(listOf(" ")) }
    }

    @Test
    fun defaultsToTailAndCaseInsensitiveSearch() {
        assertEquals(listOf(3, 1), numbers(search()))
    }

    @Test
    fun paginatesWithoutRepeatingBoundaryLine() {
        text = "IMS\n".repeat(58)
        for (tail in listOf(true, false)) {
            var args = ""","from_tail":$tail"""
            val seen = mutableListOf<Int>()
            do {
                val page = search(extra = args)
                val batch = numbers(page)
                assertTrue(batch.size in 1..40)
                seen += batch
                assertTrue(seen.size <= 58)
                if (!page["hasMore"]!!.jsonPrimitive.boolean) break
                args = ""","from_tail":$tail,"cursor_line":${page["nextCursorLine"]}"""
            } while (true)
            assertEquals(if (tail) (58 downTo 1).toList() else (1..58).toList(), seen)
        }
    }

    @Test
    fun limitsSerializedSearchResultToEightKiB() {
        text = "before\nIMS " + "中\"\\".repeat(3000) + "\nafter\n"
        val page = search(extra = ""","context_lines":3""")
        assertTrue(page.toString().toByteArray().size <= 8192)
        val entry = page["matches"]!!.jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(true), entry["clipped"])
        assertTrue(entry["contextBefore"]!!.jsonArray.isEmpty())
        assertTrue(entry["contextAfter"]!!.jsonArray.isEmpty())
    }

    @Test
    fun clipsContextAtFileBoundaries() {
        val page = search(extra = ""","context_lines":3""")["matches"]!!.jsonArray
        assertEquals(listOf("IMS", "403"), page.first().jsonObject["contextBefore"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(page.first().jsonObject["contextAfter"]!!.jsonArray.isEmpty())
        assertTrue(page.last().jsonObject["contextBefore"]!!.jsonArray.isEmpty())
        assertEquals(2, page.last().jsonObject["contextAfter"]!!.jsonArray.size)
    }

    @Test
    fun inspectNeverLeaksStringOverrides() {
        val raw = execute(INSPECT, """{"sim_alias":"SIM_1","key_filter":"carrier"}""")
        assertTrue("dumpNote" in raw && "isOverridden" in raw)
        assertFalse("CustomCarrier" in raw || "SecretUA" in raw)
    }

    @Test
    fun comparesUsingIdentityInsteadOfSlot() {
        val result = compare(sampleCard(42, 1).copy(capability = ImsCapabilityStatus(isRegistered = true)))
        assertTrue("isRegistered" in result)
        assertFalse("IDENTITY_NOT_COMPARABLE" in result)
    }

    @Test
    fun rejectsComparisonAfterSimReplacement() {
        assertTrue("IDENTITY_NOT_COMPARABLE" in compare(sampleCard(digest = "different")))
    }

    @Test
    fun comparesNrAsUnorderedSet() {
        fun mode(vararg nr: Int) = card.copy(config = config.copy(values = config.values + (FIVE_G_NR_MODE to fv(TargetConfigMapper.nrModeOf(nr)))))
        assertFalse("FIVE_G_NR_MODE" in compare(mode(2, 1), mode(1, 2)))
        assertTrue("FIVE_G_NR_MODE" in compare(mode(2), mode(1, 2)))
    }

    @Test
    fun marksUnavailableValuesWithoutFalseDefaults() {
        val result = compare(card.copy(capability = null, config = config.copy(values = config.values - VOLTE)))
        val sim = Json.parseToJsonElement(result).jsonObject["SIM_1"]!!.jsonObject
        assertEquals(JsonPrimitive("UNAVAILABLE"), sim["capability"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), sim["config"]!!.jsonObject["VOLTE"])
    }

    @Test
    fun allowsOnlyOneSuggestionPerTurn() {
        assertTrue("DRAFT_ONLY" in execute(PROPOSE, proposalArgs(snap)))
        val first = registry.suggestion
        assertNotNull(first)
        assertEquals("DRAFT_LIMIT", assertThrows(IllegalStateException::class.java) {
            execute(PROPOSE, proposalArgs(snap).replace("VOLTE", "VT"))
        }.message)
        assertSame(first, registry.suggestion)
    }
}

internal fun tool(name: String, args: String = "{}") = ToolCall("id", FunctionCall(name, args))
internal fun proposalArgs(snap: DiagnosticSnapshot, hint: String = "NONE") =
    """{"sim_alias":"SIM_1","changes":{"VOLTE":true},"summary":"why","navigation_hint":"$hint","evidence_refs":[{"snapshotId":"${snap.id}","source":"carrier_config","feature":"VOLTE"}]}"""
internal fun snapshot(root: File, logs: String, card: CapturedSim = sampleCard()) = runBlocking {
    snapshotStore(root.resolve("snapshots")) { dir ->
        dir.resolve("radio_logcat.txt").writeText(logs)
        dir.resolve("dumpsys_carrier_config.txt").writeText("carrier_name_string=CustomCarrier ims.ims_user_agent_string=SecretUA\n")
        sampleCapture(listOf(card))
    }.capture()
}
