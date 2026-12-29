package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.tool.AddEffect

/** The messages are those of Blood 0.0.23. `|` is the place that they are for. */
class EffectFixesTest : BasePlatformTestCase() {
    private val library = "namespace shop\nstruct Bad { code: u64 }\nenum Worse { A }\nfn may(n: u64) -> u64 fails { Bad } { n }\n"

    private fun needs(name: String) = "service_wiring: this call needs `$name`, which the enclosing definition does not hold — write `needs { $name }` on it, or provide it at the root"
    private fun fails(name: String) = "unhandled_failure: `$name` is not handled here — add `$name` to this function's `fails { ... }` clause (`fails { $name }` where it has none), or handle it with `try { ... } catch { $name { .. } => ... }`"
    private fun raises(call: String, vararg names: String) = "unhandled_failure: `$call` raises ${names.joinToString { "`$it`" }}, which ${if (names.size == 1) "is" else "are"} not handled here — write `try ...`, or handle them with `catch`"

    private fun fix(message: String, code: String): String? {
        val text = library + code
        val offset = text.indexOf('|')
        myFixture.configureByText("a.blood", text.removeRange(offset, offset + 1))
        val fix = AddEffect.of(message, myFixture.file) { offset } ?: return null
        if (!fix.isAvailable(project, myFixture.editor, myFixture.file)) return null
        WriteCommandAction.runWriteCommandAction(project) { fix.invoke(project, myFixture.editor, myFixture.file) }
        return myFixture.editor.document.text.removePrefix(library)
    }

    private fun check(message: String, before: String, after: String?) = assertEquals(before, after, fix(message, before))

    fun testNeeds() {
        check(needs("std.sys.Fs"), "fn f(p: str) -> str { |read(p) }", "fn f(p: str) -> str needs { std.sys.Fs } { read(p) }")
        check(needs("std.sys.Fs"), "fn f() {\n    |read()\n}", "fn f() needs { std.sys.Fs } {\n    read()\n}")
        check(needs("std.sys.Fs"), "fn f() fails { Bad } { |read() }", "fn f() needs { std.sys.Fs } fails { Bad } { read() }")
        check(needs("std.sys.Fs"), "fn f() needs { std.sys.Net } fails { Bad } { |read() }", "fn f() needs { std.sys.Net, std.sys.Fs } fails { Bad } { read() }")
        check(needs("std.sys.Fs"), "fn f() needs {\n    std.sys.Net,\n} { |read() }", "fn f() needs {\n    std.sys.Net, std.sys.Fs\n} { read() }")
    }

    fun testFails() {
        check(fails("shop.Bad"), "fn f() -> u64 { |may(1)? }", "fn f() -> u64 fails { Bad } { may(1)? }")
        check(fails("shop.Worse"), "fn f() -> u64 fails { Bad } { |fail Worse.A }", "fn f() -> u64 fails { Bad, Worse } { fail Worse.A }")
        check(fails("other.Bad"), "fn f() -> u64 fails { } { |go()? }", "fn f() -> u64 fails { other.Bad } { go()? }")
        check(fails("shop.Bad"), "fn f(n: u64) requires n > 1 { |may(n)? }", "fn f(n: u64) fails { Bad } requires n > 1 { may(n)? }")
    }

    /** Each error has a fix for only that. The compiler only tells of the first. */
    fun testOthers() {
        fun fixes(message: String, code: String): List<String> {
            val text = library + "service Net { fn get() -> u64 fails { Worse } }\nservice Audit { fn note(n: u64) }\nfn both() needs { Net } fails { Bad } {}\n" + code
            val offset = text.indexOf('|')
            fun open() = myFixture.configureByText("a.blood", text.removeRange(offset, offset + 1))
            fun all() = AddEffect.of(message, open()) { offset }!!.let { first -> listOf(null to first) + AddEffect.others(first, myFixture.file).map { it.range.substring(myFixture.file.text) to it.fix } }
            return all().indices.map { index ->
                val (place, fix) = all()[index]
                assertTrue(fix.isAvailable(project, myFixture.editor, myFixture.file))
                WriteCommandAction.runWriteCommandAction(project) { fix.invoke(project, myFixture.editor, myFixture.file) }
                (if (place == null) "" else "$place: ") + fix.text + ":" + myFixture.editor.document.text.substringAfterLast("fn f()").substringBefore(" {\n")
            }
        }
        assertEquals(
            listOf("Add 'Net' to 'needs': needs { Net }", "get: Add 'Worse' to 'fails': fails { Worse }", "Audit: Add 'Audit' to 'needs': needs { Audit }", "may: Add 'Bad' to 'fails': fails { Bad }"),
            fixes(needs("shop.Net"), "fn f() {\n    |Net.get()?\n    Audit.note(1)\n    may(1)?\n    Net.get()?\n}"),
        )
        // One after the other in the same chain, and what the signature has already
        assertEquals(listOf("Add 'Bad' to 'fails': needs { Net } fails { Bad }", "Worse: Add 'Worse' to 'fails': needs { Net } fails { Worse }"), fixes(fails("shop.Bad"), "fn f() needs { Net } {\n    |may(1)?\n    fail Worse.A\n}"))
        // Handled, provided, or not passed on
        assertEquals(1, fixes(fails("shop.Bad"), "fn f() {\n    |may(1)?\n    try { may(2)? } catch { _ => 1 }\n    provide { Audit } { Audit.note(1) }\n    fork { fail Worse.A }\n    quote { Audit.note(1); fail Worse.A }\n}").size)
    }

    /** Not the package that the path starts with. */
    fun testRange() {
        fun shown(message: String, code: String): String? {
            val text = library + code
            val offset = text.indexOf('|')
            myFixture.configureByText("a.blood", text.removeRange(offset, offset + 1))
            return AddEffect.of(message, myFixture.file) { offset }!!.range(myFixture.file)?.substring(myFixture.file.text)
        }
        assertEquals("Fs", shown(needs("std.sys.Fs"), "fn f() { |std.sys.Fs.read(1) }"))
        assertEquals("helper", shown(needs("std.sys.Fs"), "fn f() { |shop.helper(1) }"))
        assertEquals("Bad", shown(fails("shop.Bad"), "fn f() { |fail shop.Bad { code: 1 } }"))
        assertEquals("Worse", shown(fails("shop.Worse"), "fn f() { |fail Worse.A }"))
        assertEquals("may", shown(fails("shop.Bad"), "fn f() { |shop.may(1)? }"))
        assertEquals("may", shown(raises("shop.may", "shop.Bad"), "fn f() { |shop.may(1) }"))
        assertNull(shown(needs("std.sys.Fs"), "fn f() { |a.b().c() }"))
        val calls = "\nstruct P { n: u64 }\nfn P.go(p: P) -> P fails { Bad } { p }\nfn P.on(p: P) -> P needs { S } fails { Worse } { p }\nfn P.fine(p: P) -> P { p }"
        assertEquals("go", shown(fails("shop.Bad"), "fn f(p: P) { |p.go()?.on()? }$calls"))
        assertEquals("on", shown(fails("shop.Worse"), "fn f(p: P) { |p.go()?.on()? }$calls"))
        assertEquals("on", shown(needs("shop.S"), "fn f(p: P) { |p.fine().on()? }$calls"))
        assertEquals("on", shown(raises("shop.P.on", "shop.Worse"), "fn f(p: P) { |p.fine().on() }$calls"))
        assertEquals("e", shown(fails("shop.Bad"), "fn f(e: Bad) { |fail e }"))
    }

    fun testOtherVariant() = check(
        "unsupported_type: `.A` is not a variant of any type in this function's `fails` row (`shop.Bad`): write the full type, as `Type.A`, or add the error type to the function's `fails` row",
        "fn f() -> u64 fails { Bad } { |fail .A }", "fn f() -> u64 fails { Bad, Worse } { fail .A }",
    )

    fun testOtherNamespace() {
        myFixture.addFileToProject("b.blood", "namespace shop\nstruct Far { n: u64 }")
        myFixture.configureByText("c.blood", "namespace shop.more\nfn f() { go()? }")
        val fix = AddEffect.of(fails("shop.Far"), myFixture.file) { myFixture.file.text.indexOf("go") }!!
        WriteCommandAction.runWriteCommandAction(project) { fix.invoke(project, myFixture.editor, myFixture.file) }
        assertEquals("namespace shop.more\nfn f() fails { shop.Far } { go()? }", myFixture.editor.document.text)
    }

    fun testVariant() = check(
        "unsupported_type: `.A` has no error type to name: this function's `fails` row is empty, so write the full type, as `MyErr.A`, or add the error type to the function's `fails` row",
        "fn f() -> u64 { |fail .A }", "fn f() -> u64 fails { Worse } { fail .A }",
    )

    fun testCall() {
        check(raises("shop.may", "shop.Bad"), "fn f() -> u64 { 1 + |may(1) }", "fn f() -> u64 fails { Bad } { 1 + may(1)? }")
        check(raises("shop.may", "shop.Bad", "shop.Worse"), "fn f() -> u64 fails { Bad } { |may(may(1)?) }", "fn f() -> u64 fails { Bad, Worse } { may(may(1)?)? }")
        check(raises("shop.may", "shop.Bad"), "fn f() -> u64 fails { Bad } { |may(1) }", "fn f() -> u64 fails { Bad } { may(1)? }")
    }

    /** The signature is that of the trait, a test has none, and the text may have changed. */
    fun testNone() {
        check(needs("std.sys.Fs"), "impl T for P { fn f() { |read() } }", null)
        check(needs("std.sys.Fs"), "test \"a\" { |read() }", null)
        check(raises("shop.may", "shop.Bad"), "fn f() { |other(1) }", null)
        check("dot_call: no method `may` on `u64`", "fn f() { |may(1) }", null)
    }
}
