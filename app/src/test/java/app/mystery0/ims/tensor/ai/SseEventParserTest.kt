package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException

class SseEventParserTest {

    private fun events(input: String) = mutableListOf<String>().also { list ->
        SseEventParser().parse(input.byteInputStream(), list::add)
    }

    @Test
    fun parsesLfCrLfAndCrEvents() {
        for (sep in listOf("\n", "\r\n", "\r")) assertEquals(listOf("hello"),
            events("data: hello$sep${sep}data: [DONE]$sep$sep"))
    }

    @Test
    fun joinsMultilineDataAndIgnoresComments() {
        assertEquals(listOf("a\n x\n\nb"), events("\uFEFF: hi\ndata:a\ndata:  x\ndata\ndata:b\n\ndata: [DONE]\n\n"))
    }

    @Test
    fun stopsAtDone() {
        assertEquals(listOf("ok"), events("data:ok\n\ndata: [DONE]\n\ndata:unsafe\n\n"))
    }

    @Test
    fun rejectsEofWithoutDone() {
        assertThrows(EOFException::class.java) { events("data:ok\n\n") }
    }

    @Test
    fun rejectsUndispatchedFinalEvent() {
        val received = mutableListOf<String>()
        assertThrows(EOFException::class.java) { SseEventParser().parse("data:partial\n".byteInputStream(), received::add) }
        assertTrue(received.isEmpty())
    }

    @Test
    fun enforcesLineEventAndTotalLimits() {
        val input = "data:a\ndata:b\n\ndata:[DONE]\n\n"
        for (parser in listOf(SseEventParser(lineLimit = 5), SseEventParser(eventLimit = 14),
            SseEventParser(totalLimit = input.length - 1))) {
            assertThrows(IllegalArgumentException::class.java) { parser.parse(input.byteInputStream()) {} }
        }
        val bytes = "data:".toByteArray() + byteArrayOf(0xc3.toByte(), 40, 10, 10)
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { SseEventParser().parse(bytes.inputStream()) {} }
    }

    @Test
    fun allowsReasoningStreamBeyondTwoMiBWithinSseLimit() {
        assertEquals(2 * 1024 * 1024, MAX_RESPONSE)
        assertEquals(16 * 1024 * 1024, MAX_SSE_RESPONSE)
        val chunk = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"" + "a".repeat(200) + "\"}}]}\n\n"
        val count = (MAX_RESPONSE / chunk.length) + 1000
        val payload = buildString(count * chunk.length + 16) {
            repeat(count) { append(chunk) }
            append("data: [DONE]\n\n")
        }
        assertTrue(payload.length > MAX_RESPONSE)
        var seen = 0
        SseEventParser().parse(payload.byteInputStream()) { seen++ }
        assertEquals(count, seen)
    }
}
