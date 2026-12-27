package app.mystery0.ims.tensor.diagnostics

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback

class ShellDiagnosticCollectorTest {

    @Test
    fun rejectsInvalidTargetId() {
        val completed = mutableListOf<Triple<Boolean, Int, String?>>()
        ShellDiagnosticCollector.collect(-987, object : IDiagnosticStreamCallback {
            override fun asBinder(): android.os.IBinder? = null
            override fun onChunk(data: ByteArray?) = fail("Unexpected data")
            override fun onComplete(truncated: Boolean, exitCode: Int, error: String?) {
                completed.add(Triple(truncated, exitCode, error))
            }
        })
        assertEquals(listOf(Triple(false, -1, "INVALID_TARGET")), completed)
    }

    @Test
    fun capsRadioStreamAtTwentyFourMiB() {
        val limit = 24 * 1024 * 1024
        assertEquals(limit, ShellDiagnosticCollector.RADIO_HARD_LIMIT)
        val stream = java.io.ByteArrayInputStream(ByteArray(limit + 512))
        var received = 0
        val truncated = ShellDiagnosticCollector.readBounded(DiagnosticStreamTarget.RADIO_LOGCAT, stream) {
            assertTrue(it.size in 1..65536)
            received += it.size
        }
        assertTrue(truncated)
        assertEquals(limit, received)
        assertEquals(511, stream.available())
    }
}
