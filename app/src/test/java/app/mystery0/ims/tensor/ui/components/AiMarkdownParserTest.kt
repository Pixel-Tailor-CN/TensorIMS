package app.mystery0.ims.tensor.ui.components

import app.mystery0.ims.tensor.ui.components.AiMarkdownBlock.CodeFence
import app.mystery0.ims.tensor.ui.components.AiMarkdownBlock.Heading
import app.mystery0.ims.tensor.ui.components.AiMarkdownBlock.Paragraph
import app.mystery0.ims.tensor.ui.components.AiMarkdownBlock.Quote
import app.mystery0.ims.tensor.ui.components.AiMarkdownBlock.Table
import app.mystery0.ims.tensor.ui.components.TableAlignment.*
import org.junit.Assert.*
import org.junit.Test

class AiMarkdownParserTest {
    @Test
    fun parsesGfmTableAlignmentAndInlineCells() {
        val text = """
            | 功能 | 现状 | 建议 | 备注 |
            --- | :--- | :---: | ---:
            VoLTE | **开** | `a|b` | 语音\|视频
            | NR | 关 | 开 | 双模 |
        """.trimIndent()
        assertEquals(Table(
            listOf("功能", "现状", "建议", "备注"),
            listOf(START, START, CENTER, END),
            listOf(listOf("VoLTE", "**开**", "`a|b`", "语音|视频"), listOf("NR", "关", "开", "双模")),
        ), parseAiMarkdown(text).single())
    }

    @Test
    fun padsShortRowsAndPreservesNonTableLines() {
        assertEquals(listOf(
            Heading(4, "四级标题"), Heading(6, "六级标题"),
            Paragraph("####### 非标题"), Quote("说明：引用"),
        ), parseAiMarkdown("#### 四级标题\n###### 六级标题\n####### 非标题\n> 说明：引用"))
        assertTrue(parseAiMarkdown(">").isEmpty())
        assertTrue(parseAiMarkdown("> ").isEmpty())

        val input = "A|B|C\n---|---|---\n1|2\na | b | c | d\n尾段"
        assertEquals(listOf(
            Table(listOf("A", "B", "C"), List(3) { START }, listOf(listOf("1", "2", ""))),
            Paragraph("a | b | c | d"), Paragraph("尾段"),
        ), parseAiMarkdown(input))
        for (text in listOf("A|B|C\n---|---\n1|2", "VoLTE | VoWiFi")) {
            assertEquals(text.lines().map(::Paragraph), parseAiMarkdown(text))
        }
    }

    @Test
    fun keepsPipeLinesInsideCodeFencesLiteral() {
        val source = "A|B\n---|---\n1|2"
        val code = CodeFence("text", source)
        val open = "   ```text\n$source"
        assertEquals(listOf(code), parseAiMarkdown(open))
        val table = Table(listOf("A", "B"), listOf(START, START), listOf(listOf("1", "2")))
        assertEquals(listOf(code, table), parseAiMarkdown("$open\n```\n$source"))
    }

    @Test
    fun handlesStreamingPartialTableWithoutDataLoss() {
        val header = "引导段落\n项目|值|说明\n---|:---:|---:"
        val full = "$header\nVoLTE|开|已注册\nNR|关\n尾段\n#### 核对结果\n> 说明：引用"
        for (len in 1..full.length) {
            val prefix = full.take(len)
            val blocks = parseAiMarkdown(prefix)
            val visible = buildString {
                for (block in blocks) when (block) {
                    is Paragraph -> append(block.text)
                    is Heading -> append(block.text)
                    is Quote -> append(block.text)
                    is Table -> {
                        append(block.headers.joinToString(""))
                        for (row in block.rows) {
                            assertEquals(3, row.size)
                            append(row.joinToString(""))
                        }
                    }
                    else -> fail("意外的块类型 $block")
                }
            }
            assertEquals("前缀长度 $len", prefix.filter { it.isLetterOrDigit() },
                visible.filter { it.isLetterOrDigit() })
            val table = blocks.filterIsInstance<Table>()
            // 末列的三个短横线已经组成合法分隔行，随后冒号只改变对齐。
            if (len < header.length - 1) {
                assertEquals(prefix.lines().filter { it.isNotEmpty() }.map(::Paragraph), blocks)
            } else {
                assertEquals(listOf("项目", "值", "说明"), table.single().headers)
                assertEquals(if (len < header.length) START else END, table.single().alignments.last())
                if (prefix.endsWith("VoLTE|")) {
                    assertEquals(listOf("VoLTE", "", ""), table.single().rows.single())
                }
            }
        }
        assertEquals(listOf(
            Paragraph("引导段落"),
            Table(listOf("项目", "值", "说明"), listOf(START, CENTER, END),
                listOf(listOf("VoLTE", "开", "已注册"), listOf("NR", "关", ""))),
            Paragraph("尾段"), Heading(4, "核对结果"), Quote("说明：引用"),
        ), parseAiMarkdown(full))
    }

    @Test
    fun fallsBackToPlainTextWhenTableExceedsSafetyBounds() {
        fun table(columns: Int, rows: Int) = buildList {
            add(List(columns) { "列$it" }.joinToString("|"))
            add(List(columns) { "---" }.joinToString("|"))
            repeat(rows) { row -> add(List(columns) { "$row-$it" }.joinToString("|")) }
        }.joinToString("\n")
        assertEquals(50, (parseAiMarkdown(table(8, 50)).single() as Table).rows.size)
        for (text in listOf(table(9, 1), table(2, 51))) {
            assertEquals(text.lines().map(::Paragraph), parseAiMarkdown(text))
        }
    }
}
