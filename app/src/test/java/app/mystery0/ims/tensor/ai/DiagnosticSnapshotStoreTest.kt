package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

class DiagnosticSnapshotStoreTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val root get() = temp.root.resolve("session")
    private var failNext = false
    private val store by lazy {
        snapshotStore(root) { dir ->
            dir.resolve("radio_logcat.txt").writeText("IMS\n")
            if (failNext) throw java.io.IOException()
            sampleCapture()
        }
    }
    private fun capture() = runBlocking { store.capture() }

    @Test
    fun publishesOnlyCompleteManifest() {
        val current = capture()
        val manifest = Json.parseToJsonElement(current.directory.resolve("manifest.json").readText()).jsonObject
        assertEquals(JsonPrimitive(current.id), manifest["overview"]!!.jsonObject["snapshotId"])
        assertTrue(manifest.containsKey("configs"))
        assertEquals(listOf(current.id), root.list()!!.toList())

        val device = mapOf("baseband" to "1.0.0.0", "model" to "1.0.0.0")
        val withVersion = DiagnosticSnapshotStore(temp.newFolder(), { 1000L }, { 100L },
            { device }, "buildSecret") { sampleCapture() }
        val snapshot = runBlocking { withVersion.capture() }
        val expected = mapOf("baseband" to "1.0.0.0", "model" to "<REDACTED_IP>")
        assertEquals(expected, snapshot.overview.device)
        val outgoing = snapshot.policy.filter(Json.encodeToJsonElement(snapshot.overview))
        assertEquals(Json.encodeToJsonElement(expected), outgoing.jsonObject["device"])

        for (status in listOf(DiagnosticItemStatus.OK, DiagnosticItemStatus.FAILED)) {
            val capture = sampleCapture()
            val summary = DiagnosticItemRecord("ims_apn_summary.txt", status)
            val withSummary = snapshotStore(temp.newFolder()) {
                capture.copy(items = capture.items + summary, simListStatus = status)
            }
            val published = runBlocking { withSummary.capture() }
            assertEquals(status.name, published.overview.simListStatus)
            assertFalse("ims_apn_summary" in published.overview.sources)
            val disk = Json.parseToJsonElement(published.directory.resolve("manifest.json").readText())
            val overview = disk.jsonObject["overview"]!!.jsonObject
            assertEquals(JsonPrimitive(status.name), overview["simListStatus"])
            assertFalse("ims_apn_summary" in overview["sources"]!!.jsonObject)
        }
    }

    @Test
    fun retainsExactlyTwoGenerations() {
        val a = capture()
        val b = capture()
        val c = capture()
        assertSame(c, store.currentSnapshot)
        assertSame(b, store.previousSnapshot)
        assertFalse(a.directory.exists())
        assertEquals(setOf(c.id, b.id), root.list()!!.toSet())
    }

    @Test
    fun failedCaptureKeepsCurrentGeneration() {
        val a = capture()
        failNext = true
        assertThrows(java.io.IOException::class.java) { capture() }
        assertSame(a, store.currentSnapshot)
        assertEquals(listOf(a.id), root.list()!!.toList())
    }

    @Test
    fun cleansOrphansOnColdStart() {
        root.resolve("tmp_old").mkdirs()
        root.resolve("old").mkdirs()
        val fresh = store
        assertNull(fresh.currentSnapshot)
        assertNull(fresh.previousSnapshot)
        assertFalse(root.exists())
    }

    @Test
    fun expiresAtTwentyFourHours() {
        val a = capture()
        store.expire(1000L + 86400000L - 1)
        assertSame(a, store.currentSnapshot)
        assertTrue(a.directory.exists())
        store.expire(1000L + 86400000L)
        assertNull(store.currentSnapshot)
        assertFalse(a.directory.exists())
    }

    @Test
    fun manualClearInvalidatesBothSnapshots() {
        val dirs = listOf(capture().directory, capture().directory)
        store.clear()
        assertNull(store.currentSnapshot)
        assertNull(store.previousSnapshot)
        assertTrue(dirs.none { it.exists() })
    }
}

internal fun snapshotStore(dir: File, capture: suspend (File) -> CaptureResult) =
    DiagnosticSnapshotStore(dir, { 1000L }, { 100L }, { mapOf("model" to "Pixel") }, "buildSecret", capture)
