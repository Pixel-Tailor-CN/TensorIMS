package app.mystery0.ims.tensor.diagnostics

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** UTF-8 的换行符不可能出现在多字节编码内部。先拼完整字节行再解码，跨块不丢字符。 */
internal class RedactedLineSink(
    private val output: OutputStream,
    private val limit: Int,
    private val strictAiMode: Boolean,
    tail: Boolean = false,
) {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val line = ByteArray(16 * 1024)
    private var length = 0
    private var dropping = false
    private val ring = if (tail) ByteArray(limit) else null
    private var head = 0
    private var used = 0
    private var full = false
    var lines = 0
        private set
    var replacements = 0
        private set
    var truncated = false
        private set

    fun write(bytes: ByteArray, size: Int = bytes.size) {
        for (index in 0 until size) {
            if (full) return
            val byte = bytes[index]
            when {
                byte == 10.toByte() -> emit()
                dropping -> continue
                length == line.size -> dropping = true
                else -> line[length++] = byte
            }
        }
    }

    private fun emit() {
        // 超长行不能切段后单独放行后缀，否则跨段凭据可能裸露。
        val result = if (dropping) {
            truncated = true
            DiagnosticRedactor.Result("<REDACTED_LONG_LINE>", 1)
        } else {
            val raw = decoder.decode(ByteBuffer.wrap(line, 0, length)).toString().trimEnd('\r')
            DiagnosticRedactor.redactLine(raw.replace('\r', ' '), strictAiMode)
        }
        length = 0
        dropping = false
        replacements += result.replacements
        val bytes = (result.text + "\n").toByteArray()
        if (ring == null) {
            if (used + bytes.size > limit) {
                full = true
                truncated = true
                return
            }
            output.write(bytes)
        } else {
            while (used > 0 && used + bytes.size > limit) {
                truncated = true
                do {
                    val last = ring[head]
                    head = (head + 1) % limit
                    used--
                } while (last != 10.toByte())
                lines--
            }
            if (bytes.size > limit) {
                truncated = true
                return
            }
            val start = (head + used) % limit
            val first = minOf(bytes.size, limit - start)
            bytes.copyInto(ring, start, 0, first)
            bytes.copyInto(ring, 0, first)
        }
        used += bytes.size
        lines++
    }

    fun finish(complete: Boolean) {
        if (length != 0) {
            if (complete) emit() else truncated = true
        }
        if (ring != null) {
            val first = minOf(used, limit - head)
            output.write(ring, head, first)
            output.write(ring, 0, used - first)
        }
        output.flush()
    }
}
