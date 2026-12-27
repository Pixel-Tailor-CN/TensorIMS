package app.mystery0.ims.tensor.ui.components

internal enum class TableAlignment { START, CENTER, END }

internal sealed interface AiMarkdownBlock {
    data class CodeFence(val language: String, val code: String) : AiMarkdownBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<TableAlignment>,
        val rows: List<List<String>>,
    ) : AiMarkdownBlock
    data class Heading(val level: Int, val text: String) : AiMarkdownBlock
    data class Quote(val text: String) : AiMarkdownBlock
    data class ListItem(val marker: String, val text: String) : AiMarkdownBlock
    data class Paragraph(val text: String) : AiMarkdownBlock
}

private const val MAX_TABLE_COLUMNS = 8
private const val MAX_TABLE_ROWS = 50
private val delimiter = Regex("""^:?-{3,}:?$""")
private val quote = Regex("""^ {0,3}>\s?(.*)""")
private val bullet = Regex("""^([-*+]|\d+[.)])\s+(.+)""")
private val fence = Regex("""^ {0,3}(```+)(.*)""")

/** 仅按代码片段外的竖线切列。首尾边框不占列，连续竖线之间的空格子要保留。 */
private fun cells(line: String): List<String>? {
    if ('|' !in line) return null
    val text = line.trim()
    val result = mutableListOf<String>()
    val cell = StringBuilder()
    var i = 0
    var split = false
    var trailingBorder = false
    while (i < text.length) {
        val ch = text[i++]
        trailingBorder = false
        when {
            ch == '\\' && text.getOrNull(i) == '|' -> {
                cell.append('|')
                i++
            }
            ch == '`' -> {
                val end = text.indexOf('`', i)
                if (end < 0) cell.append(ch) else {
                    cell.append(text, i - 1, end + 1)
                    i = end + 1
                }
            }
            ch == '|' -> {
                split = true
                if (i > 1) result += cell.toString().trim()
                cell.clear()
                trailingBorder = true
            }
            else -> cell.append(ch)
        }
    }
    if (!split) return null
    if (!trailingBorder || result.isEmpty()) result += cell.toString().trim()
    return result
}

private fun plainBlock(line: String): AiMarkdownBlock? {
    val level = line.takeWhile { it == '#' }.length
    if (level in 1..6 && line.getOrNull(level) == ' ') {
        return AiMarkdownBlock.Heading(level, line.drop(level + 1))
    }
    quote.matchEntire(line)?.let { match ->
        val text = match.groupValues[1]
        return if (text.isBlank()) null else AiMarkdownBlock.Quote(text)
    }
    val item = bullet.matchEntire(line)
    return if (item != null) AiMarkdownBlock.ListItem(item.groupValues[1], item.groupValues[2])
    else AiMarkdownBlock.Paragraph(line)
}

internal fun parseAiMarkdown(text: String): List<AiMarkdownBlock> = buildList {
    val lines = text.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i++]
        if (line.isBlank()) continue
        val opening = fence.matchEntire(line)
        if (opening != null) {
            val start = i
            while (i < lines.size) {
                val closing = fence.matchEntire(lines[i])
                if (closing != null && closing.groupValues[1].length >= opening.groupValues[1].length &&
                    closing.groupValues[2].isBlank()) break
                i++
            }
            add(AiMarkdownBlock.CodeFence(opening.groupValues[2].trim(), lines.subList(start, i).joinToString("\n")))
            if (i < lines.size) i++
            continue
        }

        val headers = cells(line)
        val separators = if (headers != null && headers.size >= 2) lines.getOrNull(i)?.let(::cells) else null
        if (headers == null || separators == null || separators.size != headers.size ||
            !separators.all { delimiter.matches(it) }) {
            plainBlock(line)?.let { add(it) }
            continue
        }

        val start = i - 1
        i++
        val rows = mutableListOf<List<String>>()
        var overflow = headers.size > MAX_TABLE_COLUMNS
        while (i < lines.size && !fence.matches(lines[i])) {
            val row = cells(lines[i]) ?: break
            if (row.size > headers.size) break
            i++
            // 超限后继续找表尾，整段按原文回退，避免将其中的行误认成另一张表。
            if (rows.size >= MAX_TABLE_ROWS) overflow = true
            if (!overflow) rows += row + List(headers.size - row.size) { "" }
        }
        if (overflow) {
            for (index in start until i) add(AiMarkdownBlock.Paragraph(lines[index]))
        } else {
            val alignments = separators.map {
                when {
                    !it.endsWith(':') -> TableAlignment.START
                    it.startsWith(':') -> TableAlignment.CENTER
                    else -> TableAlignment.END
                }
            }
            add(AiMarkdownBlock.Table(headers, alignments, rows))
        }
    }
}
