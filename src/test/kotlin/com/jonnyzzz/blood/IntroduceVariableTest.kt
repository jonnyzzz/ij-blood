package com.jonnyzzz.blood

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.IntroduceVariable
import com.jonnyzzz.blood.psi.Expressions

/** The expression is between `[[` and `]]`. */
class IntroduceVariableTest : BasePlatformTestCase() {
    private val library = "struct P { name: str, n: u64 }\nfn inc(n: u64) -> u64 { n + 1 }\nfn may(n: u64) -> u64 fails { Bad } { n }\n" +
        "fn P.size(p: P) -> u64 { p.n }\nfn P.grow(mut p: P) {}\nstruct Bad { code: u64 }\n"

    private fun problemOrResult(code: String): String {
        val text = library + code
        val start = text.indexOf("[[")
        val end = text.lastIndexOf("]]") - 2
        myFixture.configureByText("a.blood", text.removeRange(end + 2, end + 4).removeRange(start, start + 2))
        val expression = Expressions.around(myFixture.file, TextRange(start, end)).firstOrNull { it.range == TextRange(start, end) } ?: return "no expression"
        expression.problem?.let { return it }
        val (place, problem) = Expressions.place(expression)
        if (place == null) return problem!!
        val name = IntroduceVariable.names(expression).first()
        WriteCommandAction.runWriteCommandAction(project) { IntroduceVariable.insert(myFixture.editor.document, expression, place, name) }
        return myFixture.editor.document.text.removePrefix(library)
    }

    private fun check(before: String, after: String) = assertEquals(before, after, problemOrResult(before))

    fun testStatement() {
        check("fn f(a: u64) -> u64 {\n    2 * [[inc(a)]]\n}", "fn f(a: u64) -> u64 {\n    let value = inc(a)\n    2 * value\n}")
        check("fn f(p: P) {\n    let b = inc([[p.n]])\n}", "fn f(p: P) {\n    let n = p.n\n    let b = inc(n)\n}")
        check("fn f(p: P) -> u64 { inc([[p.size()]]) }", "fn f(p: P) -> u64 { let size = p.size(); inc(size) }")
        check("fn f(p: P) {\n    [[p.size()]]\n    inc(1)\n}", "fn f(p: P) {\n    let size = p.size()\n    inc(1)\n}")
    }

    fun testBlocks() {
        check("fn f(a: u64) -> u64 {\n    match a {\n        1 => 2 + [[inc(a)]],\n        _ => 0,\n    }\n}", "fn f(a: u64) -> u64 {\n    match a {\n        1 => {\n            let value = inc(a)\n            2 + value\n        },\n        _ => 0,\n    }\n}")
        check("fn f(p: P) -> str {\n    \"a \${[[p.size()]]}\"\n}", "fn f(p: P) -> str {\n    let size = p.size()\n    \"a \${size}\"\n}")
        check("fn f(xs: Vec<P>) { xs.map { x => inc([[x.size()]]) } }", "fn f(xs: Vec<P>) { xs.map { x => let size = x.size(); inc(size) } }")
        check("fn f(a: u64) {\n    if [[inc(a)]] > 3 {\n    }\n}", "fn f(a: u64) {\n    let value = inc(a)\n    if value > 3 {\n    }\n}")
    }

    /** A selection has to be what the compiler takes together. */
    fun testLevels() {
        assertEquals("no expression", problemOrResult("fn f(a: u64, b: u64) { a * [[b + a]] }"))
        assertEquals("no expression", problemOrResult("fn f(a: u64, b: u64) { a - [[b - a]] }"))
        assertEquals("no expression", problemOrResult("fn f(p: P) { inc(p[[.n]]) }"))
        check("fn f(a: u64, b: u64) { [[a * b]] + a }", "fn f(a: u64, b: u64) { let value = a * b; value + a }")
    }

    /** Found by a review: these would run code that was skipped, or not compile. */
    fun testHeaders() {
        assertEquals("It is evaluated only if what is on its left doesn't decide", problemOrResult("fn f(ok: bool, n: u64) -> bool { ok && n<[[10u64 / n]] }"))
        assertEquals("It is evaluated when the closure is called", problemOrResult("fn f(n: u64) -> u64 { skip(|| [[10u64 / n]]) }"))
        assertEquals("It is evaluated when the closure is called", problemOrResult("fn f() -> u64 { apply(|x, y| [[x * y]]) }"))
        assertEquals("It is evaluated when the closure is called", problemOrResult("fn f() -> u64 { apply(1, |x: u64, y: Vec<u64>| [[x * 2]]) }"))
        assertEquals("no expression", problemOrResult("fn f() -> u64 { pick<u64, [[u64>(1u64, 2u64)]] }"))
        check("fn f() -> u64 { 1 + [[pick<u64, Vec<u64>>(1u64, 2u64)]] }", "fn f() -> u64 { let value = pick<u64, Vec<u64>>(1u64, 2u64); 1 + value }")
        check("fn f(a: u64, b: u64) { g(a | b, [[a * b]] | b) }", "fn f(a: u64, b: u64) { let value = a * b; g(a | b, value | b) }")
        check("fn f(a: u64, b: u64) { g(a < b, [[a * b]] > b) }", "fn f(a: u64, b: u64) { let value = a * b; g(a < b, value > b) }")
    }

    fun testFailsBefore() {
        val first = "Code before it in the statement has to run first"
        assertEquals(first, problemOrResult("fn f(n: u64) -> u64 fails { Bad } { may(1)? + [[10u64 / n]] }"))
        check("fn f(p: P) -> u64 fails { Bad } { may(1)? + [[p.n]] }", "fn f(p: P) -> u64 fails { Bad } { let n = p.n; may(1)? + n }")
        assertEquals(first, problemOrResult("fn a() -> u64 needs { S } { 1 }\nfn f() -> u64 needs { S } { a() + [[a()]] }"))
        check("fn f() -> u64 { inc(1) + [[inc(2)]] }", "fn f() -> u64 { let value = inc(2); inc(1) + value }")
    }

    fun testRefusals() {
        val decides = "It is evaluated only if what is on its left doesn't decide"
        assertEquals(decides, problemOrResult("fn f(a: u64) { a > 1 && [[inc(a)]] > 2 }"))
        assertEquals(decides, problemOrResult("fn f(a: Option<u64>) { a ?? [[inc(1)]] }"))
        assertEquals("It is evaluated in each round of the loop", problemOrResult("fn f(a: u64) { while [[inc(a)]] > 2 { } }"))
        assertEquals("It is evaluated only if the condition before it is false", problemOrResult("fn f(a: u64) { if a > 1 { } else if [[inc(a)]] > 2 { } }"))
        assertEquals("It is evaluated only if the pattern matches", problemOrResult("fn f(a: u64) { match a { x if [[inc(x)]] > 1 => 1, _ => 2 } }"))
        assertEquals("It is evaluated when the closure is called", problemOrResult("fn f(xs: Vec<P>) { xs.map(|x| inc([[x.size()]])) }"))
        assertEquals("The length of an array has to be written out", problemOrResult("fn f() { let a = [0u8; [[16]] ] }"))
        assertEquals("It is evaluated at the end of the block", problemOrResult("fn f(a: u64) { defer inc([[inc(a)]]) }"))
        assertEquals("It may fail, so its '?' or 'catch' has to come with it", problemOrResult("fn f(a: u64) { [[may(a)]]? + 1 }"))
        assertEquals("It is changed or moved here", problemOrResult("fn f(mut p: P) { [[p.n]] = 3 }"))
        assertEquals("Blood can't tell its type without the code around it", problemOrResult("fn f() { g([[1 == 2]]) }"))
        assertEquals("It has no value of its own", problemOrResult("fn f(p: P) { [[p.size]]() }"))
    }

    /** A `let` without a type has no place for these. */
    fun testUntyped() {
        val untyped = "Blood can't tell its type without the code around it"
        for (code in listOf(
            "g([[.None]])", "g([[.Some(1u64)]])", "g([[[]]])", "g([[if a > 1 { .None } else { .Some(a) }]])", "g([[match a { 1 => .None, _ => .Some(a) }]])", "g([[(.None, a)]])",
            "for i in [[0]]..a { }", "g([['a']])", "g([[Make.make(1)]])",
        )) assertEquals(code, untyped, problemOrResult("trait Make { fn make(n: u64) -> Self }\nfn f(a: u64) { $code }"))
        assertEquals("It may fail, so its '?' or 'catch' has to come with it", problemOrResult("fn f(a: u64) { let b = [[may(a)]] ?? return 1 }"))
        check("fn f(a: u64) { g([[if a == 1 { 2u64 } else { a }]]) }", "fn f(a: u64) { let value = if a == 1 { 2u64 } else { a }; g(value) }")
        check("fn f(a: u64) { g([[5]]) }", "fn f(a: u64) { let value = 5; g(value) }")
    }

    /** What is computed first may depend on it. */
    fun testOrder() {
        val order = "Code before it in the statement has to run first"
        assertEquals(order, problemOrResult("fn take(mut p: P) -> u64 { 1 }\nfn f(mut p: P) { inc(take(mut p) + [[p.n]]) }"))
        assertEquals(order, problemOrResult("fn P.next(mut p: P) -> u64 { 1 }\nfn f(mut p: P) { inc(p.next() + [[p.n]]) }"))
        assertEquals(order, problemOrResult("fn P.next(mut p: P) -> u64 { 1 }\nfn f(mut p: P) { inc(p.n + [[p.next()]]) }"))
        check("fn P.add(mut p: P, n: u64) { }\nfn f(mut p: P) { p.add([[p.size()]]) }", "fn P.add(mut p: P, n: u64) { }\nfn f(mut p: P) { let size = p.size(); p.add(size) }")
    }

    fun testAfterCondition() = check(
        "fn f(d: u8, q: u8) {\n    let a = if d > q { d } else { q }\n    let b = if [[a > 13u8]] { a } else { 13u8 }\n}",
        "fn f(d: u8, q: u8) {\n    let a = if d > q { d } else { q }\n    let value = a > 13u8\n    let b = if value { a } else { 13u8 }\n}",
    )

    fun testNames() {
        check("fn f(p: P, size: u64) { inc([[p.size()]]) }", "fn f(p: P, size: u64) { let value = p.size(); inc(value) }")
        check("fn f(p: P, size: u64, value: u64) { inc([[p.size()]]) }", "fn f(p: P, size: u64, value: u64) { let size2 = p.size(); inc(size2) }")
    }

    /** With no selection, there is a choice, and a single one is taken at once. */
    fun testInEditor() {
        myFixture.configureByText("a.blood", library + "fn f(p: P) {\n    inc(<selection>p.size() </selection>)\n}")
        IntroduceVariable().invoke(project, myFixture.editor, myFixture.file, null)
        assertEquals("fn f(p: P) {\n    let size = p.size()\n    inc(size)\n}", myFixture.editor.document.text.removePrefix(library).replace("size )", "size)"))
    }

    /** The name is put where `N` stands. */
    private fun problemOf(name: String, code: String): String? {
        val declared = code.indexOf('N')
        val used = code.indexOf('N', declared + 1).takeIf { it >= 0 }?.let { it + name.length - 1 }
        return IntroduceVariable.problem(myFixture.configureByText("a.blood", code.replace("N", name)), declared, used, name)
    }

    fun testTakenNames() {
        val taken = { name: String -> "'$name' is taken, and code below would mean the new variable" }
        assertEquals(taken("n"), problemOf("n", "fn f(n: u64) -> u64 { let N = 1u64\n N + n }"))
        assertEquals(taken("n"), problemOf("n", "fn f(n: u64) -> str { let N = 1u64\n g(N)\n \"a \$n\" }"))
        assertEquals(taken("inc"), problemOf("inc", "fn inc(n: u64) -> u64 { n }\nfn f() -> u64 { let N = 1u64\n inc(N) }"))
        assertNull(problemOf("m", "fn f(n: u64) -> u64 { let N = 1u64\n N + n }"))
        // Nothing below means the other one
        assertNull(problemOf("n", "fn f(n: u64) -> u64 { let N = n\n N + 1 }"))
        assertNull(problemOf("n", "fn f(p: P) -> u64 { let N = p.n\n N + p.n }"))
        assertNull(problemOf("n", "fn f(p: P) -> u64 { let N = p.n\n { let n = 1\n n } }"))
        for (name in listOf("if", "", "1a")) assertNotNull(name, problemOf(name, "fn f() { let N = 1\n g(N) }"))
    }

    /** Types [typed] over the suggested name, and answers the question about it. */
    private fun rename(typed: String, answer: Int): Pair<String, String?> {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("a.blood", "fn f(n: u64) -> u64 {\n    <selection>1u64</selection> + n\n}")
        var question: String? = null
        TestDialogManager.setTestDialog({ question = it; answer }, testRootDisposable)
        IntroduceVariable().invoke(project, myFixture.editor, myFixture.file, null)
        myFixture.type(typed)
        TemplateManagerImpl.getTemplateState(myFixture.editor)!!.gotoEnd(false)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val isAsking = TemplateManagerImpl.getTemplateState(myFixture.editor) != null
        assertEquals(question != null && answer == Messages.NO, isAsking)
        return myFixture.editor.document.text to question
    }

    fun testTypedName() {
        assertEquals("fn f(n: u64) -> u64 {\n    let one = 1u64\n    one + n\n}" to null, rename("one", Messages.YES))
        assertEquals("fn f(n: u64) -> u64 {\n    let n = 1u64\n    n + n\n}" to "'n' is taken, and code below would mean the new variable.", rename("n", Messages.YES))
        assertEquals("fn f(n: u64) -> u64 {\n    let value = 1u64\n    value + n\n}" to "'n' is taken, and code below would mean the new variable.", rename("n", Messages.NO))
    }

    /** Code that isn't finished, and long code. */
    fun testStrange() {
        for (code in listOf("fn f() { [[a.]] }", "fn f() { a + [[(]] }", "fn f( { [[x]] ", "[[x]]", "fn f() { [[a ?? ]] }")) problemOrResult(code)
        assertEquals("no expression", problemOrResult("fn f(a: P) { [[a${".b".repeat(3000)}]] }"))
        assertEquals("The statement is too long", problemOrResult("fn f(a: P) { a${".b".repeat(3000)}([[inc(1)]]) }"))
        val sum = (1..20_000).joinToString(" + ") { "a" }
        val start = System.nanoTime()
        problemOrResult("fn f(a: u64) { $sum + [[inc(a)]] }")
        problemOrResult("fn f(a: u64) { ${"(".repeat(3000)}[[inc(a)]]${")".repeat(3000)} }")
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 10_000_000_000)
    }
}
