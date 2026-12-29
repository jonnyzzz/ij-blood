package com.jonnyzzz.blood

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.jonnyzzz.blood.tool.BloodSettings
import com.jonnyzzz.blood.tool.Checks
import com.jonnyzzz.blood.tool.Finding
import java.nio.file.Files
import java.nio.file.Path

/** The warnings of `blood lint` in the editor, with a script in place of `blood`. */
class LintTest : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    override fun setUp() {
        super.setUp()
        (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
        myFixture.addFileToProject("package.blood", "Package { name: \"p\" }")
        BloodSettings.instance.state.isCheckedWhileTyping = false
    }

    override fun tearDown() {
        try {
            BloodSettings.instance.state.command = null
            BloodSettings.instance.state.isCheckedWhileTyping = true
            BloodSettings.instance.state.isLinted = true
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun finding(rule: String, message: String, definition: String, span: String = "", isAdvice: Boolean = false) =
        """{"rule":"$rule","severity":"${if (isAdvice) "advice" else "warning"}","def_name":"$definition",$span"message":"$message","suggestion":"do it","fixable":false}"""

    private fun span(line: Int, column: Int, code: String) = """"span":{"file":"a.blood","line":$line,"col":$column,"snippet":"$code"},"""

    /** The answer is in a file, since a shell would change its quotes. */
    private fun open(code: String, vararg findings: String, check: String = "exit 0") {
        val folder = Path.of(myFixture.tempDirPath)
        Files.writeString(folder.resolve("answer.json"), """{"schema_version":1,"findings":[${findings.joinToString()}]}""")
        val command = folder.resolve("blood-stub")
        Files.writeString(command, "#!/bin/sh\n[ \"\$1\" = check ] && { $check; }\n[ \"\$*\" = \"lint --json a.blood\" ] && cat '$folder/answer.json'; exit 1\n")
        command.toFile().setExecutable(true)
        BloodSettings.instance.state.command = command.toString()
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("a.blood", code).virtualFile)
        val end = System.nanoTime() + 20_000_000_000
        while (project.service<Checks>().isBusy && System.nanoTime() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(20)
        }
    }

    private fun shown() = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).filter { it.description?.endsWith("]") == true }.map { "${it.severity.name} ${it.text} ${it.description}" }

    private fun fix(name: String, expected: String) {
        val warnings = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).filter { it.description?.endsWith("]") == true }
        warnings.first {
            myFixture.editor.caretModel.moveToOffset(it.startOffset)
            myFixture.filterAvailableIntentions(name).isNotEmpty()
        }
        myFixture.launchAction(myFixture.findSingleIntention(name))
        assertEquals(expected, myFixture.editor.document.text)
    }

    fun testUnusedVariable() {
        if (SystemInfo.isWindows) return
        // The place is that of the rest of the block, and a column is a character
        open("namespace p\nfn f() { \"😀\"; let mut q = 1u8\n }\n", finding("unused_local", "local binding `q` is never read", "p.f", span(2, 15, "let mut q = 1u8\\n ")))
        assertEquals(listOf("WARNING q local binding `q` is never read: do it [unused_local]"), shown())
        fix("Rename to '_q'", "namespace p\nfn f() { \"😀\"; let mut _q = 1u8\n }\n")
        assertEmpty(myFixture.filterAvailableIntentions("Rename to '_"))
    }

    /** There is nothing new from `blood lint` while the code has errors. */
    fun testUsedByNow() {
        if (SystemInfo.isWindows) return
        open("namespace p\nfn f() { let q = 1u8\n }\n", finding("unused_local", "local binding `q` is never read", "p.f", span(2, 10, "let q = 1u8\\n ")))
        assertSize(1, shown())
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.run { insertString(text.indexOf("\n }"), "\n g(q)") } }
        shown()
        assertEmpty(myFixture.filterAvailableIntentions("Rename to '_"))
    }

    /** Another name for a field needs `x: _x`. */
    fun testUnusedField() {
        if (SystemInfo.isWindows) return
        open("namespace p\nfn f(p: P) { let P { x } = p\n }\n", finding("unused_local", "local binding `x` is never read", "p.f", span(2, 14, "let P { x } = p\\n ")))
        assertEquals(listOf("WARNING x local binding `x` is never read: do it [unused_local]"), shown())
        assertEmpty(myFixture.filterAvailableIntentions("Rename to '_"))
    }

    /** Before 0.0.26, `blood` tells only the function. */
    fun testUnusedClause() {
        if (SystemInfo.isWindows) return
        val message = "`needs { std.sys.Stdio }` is never used"
        val code = "namespace p\nfn f() needs { std.sys.Fs, std.sys.Stdio } fails { E } { g() }\n"
        for (place in listOf("", span(2, 1, "fn f"))) {
            open(code, finding("unused_needs", message, "p.f", place, true))
            assertEquals(listOf("WEAK WARNING Stdio $message: do it [unused_needs]"), shown())
            fix("Remove 'Stdio' from 'needs'", "namespace p\nfn f() needs { std.sys.Fs } fails { E } { g() }\n")
            WriteCommandAction.runWriteCommandAction(project) { myFixture.file.delete() }
        }
        open("namespace p\nfn f() needs { std.sys.Stdio } fails { E } { g() }\n", finding("unused_fails", "`fails { p.E }` is never raised", "p.f"), finding("unused_needs", message, "p.f"))
        fix("Remove 'E' from 'fails'", "namespace p\nfn f() needs { std.sys.Stdio } { g() }\n")
        assertSize(1, shown())
        fix("Remove 'Stdio' from 'needs'", "namespace p\nfn f() { g() }\n")
    }

    fun testFirstOfClause() {
        if (SystemInfo.isWindows) return
        open("namespace p\nfn f() fails { a.E, D, } {}\n", finding("unused_fails", "`fails { p.a.E }` is never raised", "p.f"))
        fix("Remove 'E' from 'fails'", "namespace p\nfn f() fails { D, } {}\n")
    }

    fun testCopy() {
        if (SystemInfo.isWindows) return
        val copies = finding("unmarked_copy", "`struct` holds only values that copy", "p.S", span(3, 1, "pub struct S"), true)
        open("namespace p\n/// One.\npub struct S { a: u8 }\n", copies)
        assertEquals(listOf("WEAK WARNING S `struct` holds only values that copy: do it [unmarked_copy]"), shown())
        fix("Add '@derive(Copy)'", "namespace p\n/// One.\n@derive(Copy)\npub struct S { a: u8 }\n")
    }

    fun testCopyWithOthers() {
        if (SystemInfo.isWindows) return
        open("namespace p\n@derive(Eq, Json)\nstruct S { a: u8 }\n", finding("unmarked_copy", "`struct` holds only values that copy", "p.S"))
        fix("Add '@derive(Copy)'", "namespace p\n@derive(Eq, Json, Copy)\nstruct S { a: u8 }\n")
    }

    fun testClone() {
        if (SystemInfo.isWindows) return
        open("namespace p\nfn f(a: u64) -> u64 { let b = a.clone()\n b }\n", finding("redundant_self_copy", "redundant copy of `u64`", "p.f", span(2, 31, "a.clone()")))
        assertEquals(listOf("WARNING a.clone() redundant copy of `u64`: do it [redundant_self_copy]"), shown())
        fix("Remove '.clone()'", "namespace p\nfn f(a: u64) -> u64 { let b = a\n b }\n")
    }

    fun testNotWithErrors() {
        if (SystemInfo.isWindows) return
        open("namespace p\nstruct S { a: u8 }\n", finding("unmarked_copy", "copies", "p.S"), check = "exit 1")
        assertEmpty(shown())
    }

    fun testTurnedOff() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isLinted = false
        open("namespace p\nstruct S { a: u8 }\n", finding("unmarked_copy", "copies", "p.S"))
        assertEmpty(shown())
    }

    fun testOddOutput() {
        for (output in listOf("", "{", "[]", "null", "{\"findings\":1}", "{\"diagnostics\":[]}")) assertNull(output, Finding.parse(output))
        assertEmpty(Finding.parse("""{"findings":[1, null, {}, {"rule":[],"message":"a"}, {"rule":"a"}]}""")!!)
        val odd = Finding.parse("""{"findings":[{"rule":"unused_local","message":"","span":{"line":99999999999,"col":-5}},{"rule":"unused_needs","message":"`","span":{"line":900,"col":1}},{"rule":"x","message":"y","span":{"line":1,"col":900,"snippet":"zz"}}]}""")!!
        myFixture.configureByText("b.blood", "namespace p")
        for (finding in odd) finding.range(myFixture.file as BloodFile, myFixture.editor.document)?.let { assertTrue(it.endOffset <= myFixture.file.textLength) }
    }
}
