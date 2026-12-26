package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.tool.AddEffect

/** The messages are those of Blood 0.0.23. `|` is the place that they are for. */
class EffectFixesTest : BasePlatformTestCase() {
    private val library = "namespace shop\nstruct Bad { code: u64 }\nenum Worse { A }\nfn may(n: u64) -> u64 fails { Bad } { n }\n"

    private fun needs(name: String) = "this call needs `$name`, which the enclosing definition does not hold — write `needs { $name }` on it, or provide it at the root"
    private fun fails(name: String) = "`$name` is not handled here — add `$name` to this function's `fails { ... }` clause (`fails { $name }` where it has none), or handle it with `try { ... } catch { $name { .. } => ... }`"
    private fun raises(call: String, vararg names: String) = "`$call` raises ${names.joinToString { "`$it`" }}, which ${if (names.size == 1) "is" else "are"} not handled here — write `try ...`, or handle them with `catch`"

    private fun fix(message: String, code: String): String? {
        val text = library + code
        val offset = text.indexOf('|')
        myFixture.configureByText("a.blood", text.removeRange(offset, offset + 1))
        val fix = AddEffect.of(message) { offset } ?: return null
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
        check(fails("other.Bad"), "fn f() -> u64 fails { } { |go()? }", "fn f() -> u64 fails { other.Bad } { go()? }".replace("{ other.Bad }", "{ other.Bad  }"))
        check(fails("shop.Bad"), "fn f(n: u64) requires n > 1 { |may(n)? }", "fn f(n: u64) fails { Bad } requires n > 1 { may(n)? }")
    }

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
        check("no method `may` on `u64`", "fn f() { |may(1) }", null)
    }
}
