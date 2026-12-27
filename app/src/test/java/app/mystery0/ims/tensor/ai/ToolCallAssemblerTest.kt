package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test


class ToolCallAssemblerTest {

    private val assembler = ToolCallAssembler()
    private fun add(index: Int?, id: String = "id", name: String = "tool", args: String = "{}") =
        assembler.append(listOf(CallFragment(index, id, function = FunctionFragment(name, args))))
    private fun reject(part: CallFragment) {
        assertThrows(IllegalArgumentException::class.java) {
            val parser = ToolCallAssembler()
            parser.append(listOf(part))
            parser.finish()
        }
    }

    @Test
    fun assemblesInterleavedCallsByIndex() {
        add(1, "c", "foo", "{\"a\":")
        add(0, "d", "bar", "{\"b\":")
        add(1, "1", "_1", "1}")
        add(0, "0", "_0", "2}")
        assertEquals(listOf(ToolCall("d0", FunctionCall("bar_0", "{\"b\":2}")),
            ToolCall("c1", FunctionCall("foo_1", "{\"a\":1}"))), assembler.finish())
    }

    @Test
    fun acceptsMissingIndexForSingleTool() {
        add(null, "a", "foo", "{")
        add(null, "", "", "}")
        assertEquals("{}", assembler.finish().single().function.arguments)
    }

    @Test
    fun rejectsAmbiguousMissingIndex() {
        add(1)
        assertThrows(IllegalArgumentException::class.java) { add(null) }
    }

    @Test
    fun normalizesEmptyArguments() {
        add(0, args = "")
        assertEquals("{}", assembler.finish().single().function.arguments)
    }

    @Test
    fun rejectsBrokenOrNonObjectArguments() {
        for (value in listOf("{", "[]", "\"s\"", "null")) reject(CallFragment(0, "id", function = FunctionFragment("tool", value)))
    }

    @Test
    fun rejectsDuplicateIdsAndSparseIndexes() {
        for (index in listOf(-1, 1, 16)) reject(CallFragment(index, "id", function = FunctionFragment("x", "{}")))
        reject(CallFragment(0, " ", function = FunctionFragment("x", "{}")))
        reject(CallFragment(0, "id", function = FunctionFragment(" ", "{}")))
        reject(CallFragment(0, "id", "code_interpreter", FunctionFragment("x", "{}")))
        val fragments = List(17) { CallFragment(it, "id$it", function = FunctionFragment("x", "{}")) }
        assertThrows(IllegalArgumentException::class.java) { ToolCallAssembler().append(fragments) }
        assertThrows(IllegalArgumentException::class.java) { ToolCallAssembler().append(fragments.takeLast(1)) }
        val valid = ToolCallAssembler()
        valid.append(fragments.take(16))
        assertEquals(List(16) { ToolCall("id$it", FunctionCall("x", "{}")) }, valid.finish())
        add(0)
        add(1)
        assertThrows(IllegalArgumentException::class.java) { assembler.finish() }
    }

    @Test
    fun rejectsOversizedFragments() {
        assertThrows(IllegalArgumentException::class.java) { add(0, id = "i".repeat(257)) }
        assertThrows(IllegalArgumentException::class.java) { ToolCallAssembler().append(listOf(CallFragment(0, "id", function = FunctionFragment("n".repeat(97))))) }
        assertThrows(IllegalArgumentException::class.java) { ToolCallAssembler().append(listOf(CallFragment(0, "id", function = FunctionFragment("n", " ".repeat(16385))))) }
    }
}
