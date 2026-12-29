package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.tool.UnknownNames
import com.jonnyzzz.blood.tool.UseName

/** The messages are those of Blood 0.0.26. `|` is the place that they are for. */
class UnknownNamesTest : BasePlatformTestCase() {
    private fun open(code: String): Int {
        val offset = code.indexOf('|')
        myFixture.configureByText("a.blood", code.removeRange(offset, offset + 1))
        return offset
    }

    private fun shown(message: String, code: String): String? = open(code).let { UnknownNames.range(message, myFixture.file, it) }?.substring(myFixture.file.text)

    fun testRange() {
        assertEquals("std.sys.read_file", shown("unbound_name: std.sys.read_file is not bound; did you mean std.os.read_file?", "fn f() { |std.sys.read_file(1).a }"))
        assertEquals("Strr", shown("unbound_name: Strr", "fn f() -> |Strr {}"))
        assertEquals("lenn", shown("unknown_field: no `lenn` field on std.Vec: it has `items`", "fn f() { |v.v.lenn }"))
        assertEquals("pushh", shown("dot_call: no method `.pushh` on `std.Vec<u8>`", "fn f() { |a.b(1)?.pushh(1) }"))
        assertNull(shown("unbound_name: other", "fn f() { |a }"))
        assertNull(shown("type_mismatch: expected `u64`, found `str`", "fn f() { |a }"))
    }

    fun testFix() {
        val message = "unbound_name: helpr is not bound; did you mean cli.help or li.helper?"
        assertEquals(listOf("cli.help", "li.helper"), UnknownNames.suggested(message))
        assertEquals(emptyList<String>(), UnknownNames.suggested("unbound_name: Strr"))
        for ((name, expected) in mapOf("cli.help" to "cli.help()", "li.helper" to "helper()")) {
            val offset = open("namespace li\nfn f() { |helpr() }")
            val fix = UseName(message, name) { offset }
            assertTrue(fix.isAvailable(project, myFixture.editor, myFixture.file))
            WriteCommandAction.runWriteCommandAction(project) { fix.invoke(project, myFixture.editor, myFixture.file) }
            assertEquals("namespace li\nfn f() { $expected }", myFixture.editor.document.text)
            assertFalse(fix.isAvailable(project, myFixture.editor, myFixture.file))
        }
    }
}
