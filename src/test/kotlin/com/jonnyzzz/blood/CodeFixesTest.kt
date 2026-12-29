package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.tool.CodeFixes

/** The messages are those of Blood 0.0.26. `|` is the place that they are for, and in what comes out, the caret, if the fix moves it. */
class CodeFixesTest : BasePlatformTestCase() {
    private val library = "namespace shop\nstruct Bad { code: u64 }\nenum Worse { A, B { n: u64 } }\nstruct Q { a: u64, b: str, c: Vec<u8>, d: Bad }\nfn may(n: u64) -> u64 fails { Bad, Worse } { n }\n"

    private fun fixes(message: String, code: String): List<String> {
        val text = library + code
        val offset = text.indexOf('|')
        return CodeFixes.of(message) { offset }.indices.mapNotNull { index ->
            myFixture.configureByText("a.blood", text.removeRange(offset, offset + 1))
            myFixture.editor.caretModel.moveToOffset(0)
            val fix = CodeFixes.of(message) { offset }[index]
            if (!fix.isAvailable(project, myFixture.editor, myFixture.file)) return@mapNotNull null
            WriteCommandAction.runWriteCommandAction(project) { fix.invoke(project, myFixture.editor, myFixture.file) }
            val caret = myFixture.caretOffset
            fix.text + ": " + StringBuilder(myFixture.editor.document.text).apply { if (caret > 0) insert(caret, "|") }.toString().removePrefix(library)
        }
    }

    private fun check(message: String, code: String, vararg expected: String) = assertEquals(expected.toList(), fixes(message, code))

    fun testArms() {
        fun missing(names: String) = "non_exhaustive_match: no arm matches $names; add an arm for each, or a `_ =>` arm"
        check(missing("`B`"), "fn f(w: Worse) -> u64 { |match w { .A => 1 } }", "Add an arm for 'B': fn f(w: Worse) -> u64 { match w { .A => 1, .B { n } => {|} } }")
        check(missing("`false`"), "fn f(w: bool) -> u64 { |match w { true => 1, } }", "Add an arm for 'false': fn f(w: bool) -> u64 { match w { true => 1, false => {|} } }")
        check(
            missing("`A`, `B`"), "fn f(w: Option<Worse>) {\n    |match may2() {\n        .C => 1,\n    }\n}",
            "Add the 2 missing arms: fn f(w: Option<Worse>) {\n    match may2() {\n        .C => 1,\n        .A { .. } => {|},\n        .B { .. } => {},\n    }\n}",
        )
    }

    fun testFields() {
        check("missing_struct_field: b", "fn f() { |Q { a: 1 } }", "Add the field 'b': fn f() { Q { a: 1, b: |\"\" } }")
        check("missing_struct_field: a", "fn f() { |Q { } }", "Add the field 'a': fn f() { Q { a: |0 } }")
        check("missing_struct_field: a", "fn f() { |shop.Q {} }", "Add the field 'a': fn f() { shop.Q { a: |0 } }")
        check("missing_struct_field: c", "fn f() {\n    |Q {\n        a: 1,\n        b: \"\",\n    }\n}", "Add the field 'c': fn f() {\n    Q {\n        a: 1,\n        b: \"\",\n        c: |Vec.new(),\n    }\n}")
        check("missing_struct_field: d", "fn f() { |Q { a: 1, } }", "Add the field 'd': fn f() { Q { a: 1, d: |() } }")
    }

    fun testConversions() {
        val message = "type_mismatch: expected `u64`, found `u32`: convert it with `.to_u64()`"
        check(message, "fn f(a: u32) -> u64 { |a + 1 }", "Convert with '.to_u64()': fn f(a: u32) -> u64 { a.to_u64() + 1 }")
        check(message, "fn f(a: Q) -> u64 { g(|a.b.len(), 2) }", "Convert with '.to_u64()': fn f(a: Q) -> u64 { g(a.b.len().to_u64(), 2) }")
        check(message, "fn f(a: u32) -> u64 { |(a + 1) }", "Convert with '.to_u64()': fn f(a: u32) -> u64 { (a + 1).to_u64() }")
        check(message, "fn f(a: u32) -> u64 { |if a > 1 { a } else { a } }")
        check("type_mismatch: expected `str`, found `u64`", "fn f(a: u32) -> str { |a }")
    }

    fun testMoves() {
        val read = "moved_read_param: cannot move out of read parameter `s`; parameter 1 is a read borrow; its value is moved into an owned result here — write `move` on that parameter, or `.clone()` it"
        check(read, "fn f(s: str) -> str { |s }", "Add '.clone()': fn f(s: str) -> str { s.clone() }", "Take 's' by 'move': fn f(move s: str) -> str { s }")
        check(read, "fn f(mut s: str) -> str { |s.b }", "Add '.clone()': fn f(mut s: str) -> str { s.b.clone() }")
        val given = "convention_mismatch: `shop.g` takes argument 1 by `move`, but this argument is `view`; the callee keeps this argument: write `move` on it, or `.clone()` it"
        check(given, "fn f(s: str) { g(|s, 1) }", "Add 'move': fn f(s: str) { g(move s, 1) }", "Add '.clone()': fn f(s: str) { g(s.clone(), 1) }")
    }

    fun testHandled() {
        val passed = "unhandled_failure: `shop.Bad` is not handled here — add `shop.Bad` to this function's `fails { ... }` clause (`fails { shop.Bad }` where it has none), or handle it with `try { ... } catch { shop.Bad { .. } => ... }`"
        check(passed, "fn f() { let a = |may(1)? + 1 }", "Handle with 'try' and 'catch': fn f() { let a = try { may(1)? } catch { Bad { .. } => {|} } + 1 }")
        val raised = "unhandled_failure: `shop.may` raises `shop.Bad`, `shop.Worse`, which are not handled here — write `try ...`, or handle them with `catch`"
        check(raised, "fn f() { |may(1) }", "Handle with 'try' and 'catch': fn f() { try { may(1)? } catch { Bad { .. } => {|}, Worse.A => {}, Worse.B { .. } => {} } }")
        check(raised, "fn f() { |may(1).to_u32() }", "Handle with 'try' and 'catch': fn f() { try { may(1)?.to_u32() } catch { Bad { .. } => {|}, Worse.A => {}, Worse.B { .. } => {} } }")
    }

    fun testOtherErrors() = assertEmpty(CodeFixes.of("syntax_error: expected a match arm") { 0 })
}
