package app.mystery0.ims.tensor.ai

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

internal const val MAX_RESPONSE = 2 * 1024 * 1024

// 推理模型 SSE 按单 token 封装 JSON chunk，总传输字节远大于纯文本内容；单独放宽流式总上限，仍保留单行与单事件限制。
internal const val MAX_SSE_RESPONSE = 16 * 1024 * 1024

/** 只有带空行的 DONE 事件才正常返回。EOF 不能补齐一个尚未分发的事件。 */
internal class SseEventParser(
    private val lineLimit: Int = 64 * 1024,
    private val eventLimit: Int = 256 * 1024,
    private val totalLimit: Int = MAX_SSE_RESPONSE,
) {
    fun parse(input: InputStream, onEvent: (String) -> Unit) {
        val source = input.buffered()
        val line = ByteArrayOutputStream()
        val data = StringBuilder()
        var total = 0
        var eventBytes = 0
        var cr = false
        var first = true
        while (true) {
            val byte = source.read()
            if (byte < 0) throw EOFException()
            require(++total <= totalLimit)
            if (cr && byte == 10) {
                cr = false
                continue
            }
            cr = byte == 13
            if (!cr && byte != 10) {
                require(line.size() < lineLimit)
                line.write(byte)
                continue
            }
            eventBytes += line.size() + 1
            require(eventBytes <= eventLimit)
            val raw = line.toByteArray().decodeToString(throwOnInvalidSequence = true)
            line.reset()
            val value = if (first) raw.removePrefix("\uFEFF") else raw
            first = false
            when {
                value.isEmpty() -> {
                    eventBytes = 0
                    if (data.isEmpty()) continue
                    val event = data.dropLast(1).toString()
                    data.clear()
                    if (event.trim() == "[DONE]") return
                    onEvent(event)
                }
                value == "data" -> data.append('\n')
                value.startsWith("data:") -> data.append(value.substring(5).removePrefix(" ")).append('\n')
            }
        }
    }
}
