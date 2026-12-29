package com.jonnyzzz.blood

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.utils.parameterInfo.MockCreateParameterInfoContext
import com.intellij.testFramework.utils.parameterInfo.MockParameterInfoUIContext
import com.intellij.testFramework.utils.parameterInfo.MockUpdateParameterInfoContext
import com.jonnyzzz.blood.features.ParameterInfo

class ParameterInfoTest : BasePlatformTestCase() {
    private val declarations = """
        namespace a
        struct P { x: u8 }
        struct V<T> { v: T }
        fn P.new(x: u8, y: u8 = 1) -> P {}
        fn P.add(mut p: P, by: Map<str, Vec<u8>>, then: |u8, mut P| -> bool) {}
        impl P { fn sum(self, a: u8, b: u8) -> u8 {} }
        fn V.of<T>(a: T, b: T) -> V<T> {}
        fn none() {}
        fn flags(a: u32 = A | B, f: |P| -> bool = |a, b| a, c: u8) {}
        fn long(
            a: u8,
            // About b
            @x b: u8,
        ) {}

    """.trimIndent()

    /** What is shown at `^`, with the current parameter in `[]`, or `null`. */
    private fun shown(call: String): String? {
        val text = declarations + "fn f(p: P) {\n    ${call.replace("^", "<caret>")}\n}\n"
        myFixture.configureByText("a.blood", text)
        val handler = ParameterInfo()
        val creating = MockCreateParameterInfoContext(myFixture.editor, myFixture.file)
        val owner = handler.findElementForParameterInfo(creating) ?: return null
        handler.showParameterInfo(owner, creating)
        val updating = MockUpdateParameterInfoContext(myFixture.editor, myFixture.file)
        val updated = handler.findElementForUpdatingParameterInfo(updating)!!
        updating.parameterOwner = updated
        handler.updateParameterInfo(updated, updating)
        return creating.itemsToShow!!.joinToString("; ") { item ->
            val drawing = MockParameterInfoUIContext(owner)
            drawing.currentParameterIndex = updating.currentParameter
            handler.updateUI(item as ParameterInfo.Signature, drawing)
            if (drawing.highlightStart < 0) drawing.text else StringBuilder(drawing.text).insert(drawing.highlightEnd, "]").insert(drawing.highlightStart, "[").toString()
        }
    }

    fun testCalls() {
        for ((call, expected) in listOf(
            "P.new(^)" to "[x: u8], y: u8 = 1",
            "P.new(1, ^2)" to "x: u8, [y: u8 = 1]",
            "P.new(1, 2, ^)" to "x: u8, y: u8 = 1",
            "none(^)" to "No parameters",
            // The value in front of the dot is the first argument
            "p.add(^)" to "[by: Map<str, Vec<u8>>], then: |u8, mut P| -> bool",
            "P.add(p, ^)" to "mut p: P, [by: Map<str, Vec<u8>>], then: |u8, mut P| -> bool",
            "p.sum(1,^ 2)" to "a: u8, [b: u8]",
            "V<u8>.of(1, ^)" to "a: T, [b: T]",
            "V.of<u8>(^1)" to "[a: T], b: T",
            "flags(1, ^)" to "a: u32 = A | B, [f: |P| -> bool = |a, b| a], c: u8",
            "long(1, ^)" to "a: u8, [b: u8]",
            // Commas that divide no arguments
            "flags(1, |a, b| a, ^)" to "a: u32 = A | B, f: |P| -> bool = |a, b| a, [c: u8]",
            "P.new(g<A, B>(1), ^)" to "x: u8, [y: u8 = 1]",
            "P.new((1, 2), ^[3, 4])" to "x: u8, [y: u8 = 1]",
            // The innermost call
            "P.new(1, p.sum(^))" to "[a: u8], b: u8",
            "P.new(1, p.sum(1, 2)^)" to "x: u8, [y: u8 = 1]",
        )) assertEquals(call, expected, shown(call))
    }

    fun testNoCall() {
        for (call in listOf("^P.new(1)", "P.new(1)^", "(1, ^2)", "unknown(^)", "P { x: ^1 }", "p.add(1, |a, b| { ^ })", "if (^p) { }")) assertNull(call, shown(call))
    }

    /** Without the end of the call, as it is while one types. */
    fun testUnfinished() {
        assertEquals("[x: u8], y: u8 = 1", shown("P.new(^"))
        assertEquals("x: u8, [y: u8 = 1]", shown("P.new(1, ^"))
        assertEquals("[a: u8], b: u8", shown("P.new(1, p.sum(^"))
    }
}
