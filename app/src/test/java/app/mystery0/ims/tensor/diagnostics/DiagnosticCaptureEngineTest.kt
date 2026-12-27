package app.mystery0.ims.tensor.diagnostics

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.privilege.*
import app.mystery0.ims.tensor.model.*
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException

class DiagnosticCaptureEngineTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val calls = mutableListOf<String>()
    private var backend = BackendStatus(BackendMode.EMBEDDED, ConnectionState.READY)
    private var interrupt = false
    private var running = 0
    private var peak = 0

    private suspend fun mark(name: String) {
        calls += name
        peak = maxOf(peak, ++running)
        yield()
        running--
    }

    private val source = object : DiagnosticSources {
        override val backend get() = this@DiagnosticCaptureEngineTest.backend
        override suspend fun session(strictAiMode: Boolean, collectStreams: suspend (StreamReader) -> Unit,
            collectSnapshots: suspend () -> Unit): DiagnosticItemStatus? {
            if (!backend.isReady) return if (backend.connection == ConnectionState.RECOVERY_REQUIRED)
                DiagnosticItemStatus.SKIPPED_RECOVERY_REQUIRED else DiagnosticItemStatus.SKIPPED_BACKEND_NOT_READY
            collectStreams { target, _ ->
                mark(target.name)
                DiagnosticStreamOutcome(DiagnosticItemStatus.OK)
            }
            mark("release")
            collectSnapshots()
            return null
        }
        override suspend fun sims(): SimReadResult<SimSelection> {
            mark("sims")
            return SimReadResult(listOf(SimSelection(42, "", "", 1), SimSelection(17, "", "", 0)))
        }
        override suspend fun capability(subId: Int): ImsCapabilityStatus {
            mark("cap$subId")
            if (interrupt) this@DiagnosticCaptureEngineTest.backend = backend.copy(connection = ConnectionState.RECOVERY_REQUIRED)
            return ImsCapabilityStatus(isRegistered = true)
        }
        override suspend fun config(subId: Int): TargetConfigSnapshot {
            mark("config$subId")
            return TargetConfigSnapshot(subId, "card$subId")
        }
        override fun local(workDir: File, strict: Boolean) = localRecord("state")
        override fun logs(workDir: File, strict: Boolean) = localRecord("log")
        private fun localRecord(name: String): DiagnosticItemRecord {
            calls += name
            return DiagnosticItemRecord(name, DiagnosticItemStatus.OK)
        }
    }

    private fun capture() = runBlocking { DiagnosticCaptureEngine(source) { 0L }.capture(temp.root, true) }

    @Test
    fun capturesRadioBeforeOtherSources() {
        capture()
        assertEquals(listOf("RADIO_LOGCAT", "DUMPSYS_CARRIER_CONFIG", "DUMPSYS_PHONE", "DUMPSYS_ISUB", "DUMPSYS_TELEPHONY_REGISTRY"), calls.take(5))
    }

    @Test
    fun readsDualSimInStrictOrder() {
        capture()
        assertEquals(listOf("release", "sims", "cap17", "cap42", "config17", "config42", "state", "log"), calls.drop(5))
        assertEquals(1, peak)
    }

    @Test
    fun stopsPrivilegeReadsOnRecovery() {
        interrupt = true
        val result = capture()
        assertEquals(listOf("cap17", "state", "log"), calls.takeLast(3))
        assertTrue(result.sims.first().capability!!.isRegistered)
        assertEquals(DiagnosticItemStatus.SKIPPED_RECOVERY_REQUIRED, result.sims.last().capabilityStatus)
        assertTrue(result.sims.all { it.config == null })
    }

    @Test
    fun skipsPrivilegeWhenBackendUnavailable() {
        for (connection in listOf(ConnectionState.DISCONNECTED, ConnectionState.RECOVERY_REQUIRED, ConnectionState.BLOCKED)) {
            calls.clear()
            backend = BackendStatus(connection = connection)
            val result = capture()
            assertEquals(listOf("state", "log"), calls)
            val reason = if (connection == ConnectionState.RECOVERY_REQUIRED) DiagnosticItemStatus.SKIPPED_RECOVERY_REQUIRED
                else DiagnosticItemStatus.SKIPPED_BACKEND_NOT_READY
            assertEquals(reason, result.items.first().status)
        }
    }

    @Test
    fun rejectsConcurrentExportAndCapture() {
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val export = launch(start = CoroutineStart.UNDISPATCHED) { DiagnosticCaptureEngine.exclusive { gate.await() } }
            assertTrue(DiagnosticCaptureEngine.busy.value)
            try {
                assertThrows(IllegalStateException::class.java) { runBlocking { DiagnosticCaptureEngine.exclusive { capture() } } }
                assertTrue(calls.isEmpty())
            } finally { gate.complete(Unit) }
            export.join()
            assertFalse(DiagnosticCaptureEngine.busy.value)
        }
    }

    @Test
    fun releasesGateOnFailureAndCancellation() {
        assertThrows(IOException::class.java) { runBlocking { DiagnosticCaptureEngine.exclusive { throw IOException() } } }
        assertFalse(DiagnosticCaptureEngine.busy.value)
        runBlocking {
            val job = launch(start = CoroutineStart.UNDISPATCHED) { DiagnosticCaptureEngine.exclusive { awaitCancellation() } }
            job.cancelAndJoin()
            assertFalse(DiagnosticCaptureEngine.busy.value)
            assertEquals(17, DiagnosticCaptureEngine.exclusive { 17 })
        }
    }
}
