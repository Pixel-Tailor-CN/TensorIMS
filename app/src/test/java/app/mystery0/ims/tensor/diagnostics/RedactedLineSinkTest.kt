package app.mystery0.ims.tensor.diagnostics

import org.junit.Assert.*
import org.junit.Test


class RedactedLineSinkTest {

    private fun splitAt64K(text: String) = runSink(text.toByteArray(), split = 65536)

    private fun runSink(bytes: ByteArray, limit: Int = 100000, tail: Boolean = false,
        complete: Boolean = true, split: Int = bytes.size): Pair<String, RedactedLineSink> {
        val out = java.io.ByteArrayOutputStream()
        val sink = RedactedLineSink(out, limit, true, tail)
        sink.write(bytes, split)
        sink.write(bytes.copyOfRange(split, bytes.size))
        sink.finish(complete)
        return out.toByteArray().decodeToString() to sink
    }

    @Test
    fun decodesChineseAcrossChunkBoundary() {
        for (symbol in listOf("中", "🌏")) for (split in 1 until symbol.toByteArray().size) {
            val text = "a".repeat(8191).plus("\n").repeat(7) + "b".repeat(8192 - split) + symbol + "\nend\n"
            val (result, sink) = splitAt64K(text)
            assertEquals(text, result)
            assertFalse('�' in result)
            assertEquals(9, sink.lines)
        }
    }

    @Test
    fun redactsSecretsSplitAcrossChunks() {
        for (secret in listOf("imsi=460001234567890", "iccid=89860012345678901234", "Bearer credentialXYZ", "13800138000")) {
            val prefix = ("x".repeat(8191) + "\n").repeat(7) + " ".repeat(8184)
            val result = splitAt64K(prefix + secret + "\n").first
            assertFalse(secret in result)
            assertFalse(Regex("""\d{9}|credentialXYZ""").containsMatchIn(result))
            if (secret.startsWith("iccid")) assertTrue("<REDACTED_ICCID>" in result)
        }
    }

    @Test
    fun acceptsExactLineLimit() {
        val line = "a".repeat(16384) + "\n"
        val (result, sink) = runSink(line.toByteArray())
        assertEquals(line, result)
        assertFalse(sink.truncated)
    }

    @Test
    fun discardsOversizedSensitiveLine() {
        for (size in listOf(16385, 1024 * 1024)) {
            val text = ("x".repeat(16380) + "Bearer secret012345678901234567890123456789").padEnd(size, 'z').take(size)
            val (result, sink) = runSink("$text\nnormal\n".toByteArray())
            assertEquals("<REDACTED_LONG_LINE>\nnormal\n", result)
            assertTrue(sink.truncated)
        }
    }

    @Test
    fun dropsIncompleteTailOnTimeout() {
        val (text, sink) = runSink("ok\nBearer broken".toByteArray(), complete = false)
        assertEquals("ok\n", text)
        assertTrue(sink.truncated)
    }

    @Test
    fun flushesCompleteFinalLineWithoutNewline() {
        val (text, sink) = runSink("Bearer secret".toByteArray())
        assertEquals("<REDACTED_AUTH>\n", text)
        assertEquals(1, sink.lines)
    }

    @Test
    fun keepsNewestCompleteLinesWithinTailBudget() {
        val (text, sink) = runSink("aa\nbb\ncc\n".toByteArray(), 8, true)
        assertEquals("bb\ncc\n", text)
        assertEquals(2, sink.lines)
        assertTrue(sink.truncated)
    }

    @Test
    fun limitsRadioToFourMiB() {
        val limit = 4194304
        val rows = (0..1100).map { "row-$it " + "a".repeat(4000) + "\n" }
        val (text, sink) = runSink(rows.joinToString("").toByteArray(), limit, true)
        assertTrue(text.toByteArray().size <= limit)
        assertTrue(sink.truncated)
        assertTrue(text.endsWith(rows.last()))
        assertFalse(rows.first() in text)
        assertEquals(rows.takeLast(sink.lines).joinToString(""), text)
    }

    @Test
    fun forwardLimitDoesNotSplitUtf8() {
        val (text, sink) = runSink("好\n世界\n".toByteArray(), 8)
        assertEquals("好\n", text)
        assertTrue(sink.truncated)
    }

    @Test
    fun malformedUtf8DoesNotAbortFollowingLines() {
        val (text, sink) = runSink(byteArrayOf(0xc3.toByte(), 10) + "IMS 403\n".toByteArray())
        assertEquals("�\nIMS 403\n", text)
        assertEquals(2, sink.lines)
    }
}
