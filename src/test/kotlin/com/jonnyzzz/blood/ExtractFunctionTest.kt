package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.Extraction

/** The code between `«` and `»` is selected. */
class ExtractFunctionTest : BasePlatformTestCase() {
    private fun extract(code: String): Pair<Extraction?, String?> {
        myFixture.configureByText("a.blood", code.replace("«", "<selection>").replace("»", "</selection>"))
        val selection = myFixture.editor.selectionModel
        return Extraction.of(myFixture.file as BloodFile, TextRange(selection.selectionStart, selection.selectionEnd))
    }

    private fun check(code: String, expected: String) {
        val (extraction, problem) = extract(code)
        assertNull(problem)
        val document = myFixture.editor.document
        val (called, declared) = WriteCommandAction.writeCommandAction(project).compute<Pair<Int, Int>, RuntimeException> { extraction!!.apply(document) }
        assertEquals(expected, document.text)
        for (at in listOf(called, declared)) assertTrue(document.text.startsWith(extraction!!.name, at))
    }

    private fun checkRefused(code: String, problem: String) {
        val (extraction, found) = extract(code)
        assertNull(code, extraction)
        assertEquals(code, problem, found)
    }

    fun testExpression() = check("fn f(a: u8, b: u8) -> u8 { a * «(a + b)» }\n", "fn f(a: u8, b: u8) -> u8 { a * extracted(a, b) }\n\nfn extracted(a: u8, b: u8) -> u8 {\n    (a + b)\n}\n")

    fun testStatements() = check(
        "fn f(a: u8) {\n    if a > 1 {\n        «let b = a\n\n        g(b,\n            a)\n»    }\n    h()\n}\n",
        "fn f(a: u8) {\n    if a > 1 {\n        extracted(a)\n    }\n    h()\n}\n\nfn extracted(a: u8) {\n    let b = a\n\n    g(b,\n        a)\n}\n",
    )

    fun testResults() {
        check("fn f(a: u8) -> u8 {\n    «let b = a + 1»\n    b\n}\n", "fn f(a: u8) -> u8 {\n    let b = extracted(a)\n    b\n}\n\nfn extracted(a: u8) -> u8 {\n    let b = a + 1\n    b\n}\n")
        check("fn f(a: u8) -> u8 {\n    «let b = a\n    let c: bool = b > 1\n    let d = c»\n    if c { b } else { 1 }\n}\n",
            "fn f(a: u8) -> u8 {\n    let (b, c) = extracted(a)\n    if c { b } else { 1 }\n}\n\nfn extracted(a: u8) -> (u8, bool) {\n    let b = a\n    let c: bool = b > 1\n    let d = c\n    (b, c)\n}\n")
    }

    fun testChanged() = check(
        "fn f(v: Vec<u8>) -> u64 {\n    let n: u64 = 0\n    let w: Vec<u8> = []\n    for x in v {\n        «n += 1\n        g(mut w)»\n    }\n    n\n}\n",
        "fn f(v: Vec<u8>) -> u64 {\n    let n: u64 = 0\n    let w: Vec<u8> = []\n    for x in v {\n        extracted(mut n, mut w)\n    }\n    n\n}\n\nfn extracted(mut n: u64, mut w: Vec<u8>) {\n    n += 1\n    g(mut w)\n}\n",
    )

    fun testTaken() = check(
        "struct P { v: Vec<u8>, n: u8 }\nfn f(move v: Vec<u8>, n: u8) -> P { «P { v, n: n }» }\n",
        "struct P { v: Vec<u8>, n: u8 }\nfn f(move v: Vec<u8>, n: u8) -> P { extracted(move v, n) }\n\nfn extracted(move v: Vec<u8>, n: u8) -> P {\n    P { v, n: n }\n}\n",
    )

    /** The function gets only a view of a parameter without `move`. */
    fun testBorrowed() = assertTrue(extract("struct S { v: u8 }\nfn f(s: S) { «g(.Some(s))»; h() }\n").let { (found, problem) -> assertNull(problem); found != null })

    fun testTakenAndUsed() {
        checkRefused("struct S { v: T }\nstruct T {}\nfn f(move s: S) { «g(move s.v)»; h(s.w) }", "A part of 's' is taken here, and the rest is used later")
        check("struct S {}\nfn f(mut s: S) {\n    «g(move s)\n    s = S {}»\n    h(s)\n}\n", "struct S {}\nfn f(mut s: S) {\n    extracted(mut s)\n    h(s)\n}\n\nfn extracted(mut s: S) {\n    g(move s)\n    s = S {}\n}\n")
    }

    fun testVector() = check("struct Vec<T> {}\nfn Vec.new<T>() -> Vec<T> {}\nfn f() { h(«Vec.new<u8>()») }\n", "struct Vec<T> {}\nfn Vec.new<T>() -> Vec<T> {}\nfn f() { h(extracted()) }\n\nfn extracted() -> Vec<u8> {\n    Vec.new<u8>()\n}\n")

    fun testNumberFromUse() {
        check("struct L { p: u32 }\nfn f(ls: [L]) -> u32 {\n    «let sum = 0\n    for l in ls {\n        sum += l.p\n    }»\n    sum\n}\n", "struct L { p: u32 }\nfn f(ls: [L]) -> u32 {\n    let sum = extracted(ls)\n    sum\n}\n\nfn extracted(ls: [L]) -> u32 {\n    let sum = 0\n    for l in ls {\n        sum += l.p\n    }\n    sum\n}\n")
        checkRefused("fn f(ls: [u8]) {\n    «let sum = 0\n    for l in ls { sum += 1 }»\n    h(sum)\n}\n", "The type of 'sum' isn't known. Write it where the variable is declared")
    }

    private val effects = "struct E {}\nstruct D {}\nservice S { fn s() }\nservice R { fn r() }\nfn e() -> u8 fails { E } { fail E {} }\nfn n() needs { S } {}\n"

    fun testClauses() = check(
        effects + "fn f() -> u8 needs { S, R } fails { D, E } {\n    R.r()\n    «n()\n    let a = e()?»\n    a\n}\n",
        effects + "fn f() -> u8 needs { S, R } fails { D, E } {\n    R.r()\n    let a = extracted()?\n    a\n}\n\nfn extracted() -> u8 needs { S } fails { E } {\n    n()\n    let a = e()?\n    a\n}\n",
    )

    /** A test has no clauses. */
    fun testTest() = check(effects + "test \"it\" {\n    «S.s()\n    e()?»\n}\n", effects + "test \"it\" {\n    extracted()?\n}\n\nfn extracted() -> u8 needs { S } fails { E } {\n    S.s()\n    e()?\n}\n")

    fun testEnd() = check(
        "fn f(a: u8) -> Option<u8> {\n    g()\n    «if a > 1 { return .None }\n    .Some(a)»\n}\n", "fn f(a: u8) -> Option<u8> {\n    g()\n    extracted(a)\n}\n\nfn extracted(a: u8) -> Option<u8> {\n    if a > 1 { return .None }\n    .Some(a)\n}\n",
    )

    fun testGeneric() = check(
        "@overflow(wrap)\nfn f<T: Eq, U>(a: T, b: T, c: U) -> bool { «a == b» && true }\n", "@overflow(wrap)\nfn f<T: Eq, U>(a: T, b: T, c: U) -> bool { extracted<T, U>(a, b) && true }\n\n@overflow(wrap)\nfn extracted<T: Eq, U>(a: T, b: T) -> bool {\n    a == b\n}\n",
    )

    fun testUnusedValue() = check("fn g() -> u8 { 1 }\nfn f() {\n    «g()»\n    g()\n}\n", "fn g() -> u8 { 1 }\nfn f() {\n    extracted()\n    g()\n}\n\nfn extracted() {\n    let _ = g()\n}\n")

    fun testImpl() = check("impl T for u8 {\n    fn go(a: u8) { «h(a)»; g() }\n}\nfn extracted() {}\n", "impl T for u8 {\n    fn go(a: u8) { extracted2(a); g() }\n}\n\nfn extracted2(a: u8) {\n    h(a)\n}\nfn extracted() {}\n")

    fun testRefused() {
        val select = "Select whole statements or a whole expression"
        checkRefused("fn f(a: u8) { «» }", select)
        checkRefused("fn f(a: u8) { a «+ 1» }", select)
        checkRefused("fn f(«a: u8») { a }", select)
        checkRefused("fn f(a: u8) { let «b = a» }", select)
        checkRefused("«fn f(a: u8) { a }»", select)
        checkRefused("fn f(a: u8) {\n    let b = «a\n    g(a)»\n}", select)
        checkRefused("fn f(a: u8) { «if a > 1 { return }»; g() }", "The code may leave the function with 'return'")
        checkRefused("fn f(a: u8) { for b in c { «if a > 1 { break }» } }", "The code may leave a loop around it with 'break'")
        checkRefused("fn f(a: Option<u8>) -> Option<u8> { «let b = a?»; .Some(b) }", "A '?' in the code may leave the function")
        checkRefused("fn f() { let n = 0; «g(n)»; h(n) }", "The type of 'n' isn't known. Write it where the variable is declared")
        checkRefused("struct P { v: Vec<u8> }\nfn f(p: P) -> u64 { «p.v».len() }", "The value may be a part of something that the new function only borrows")
        checkRefused("struct P {}\nimpl T for P {\n    fn go(a: Self) { «let b: Self = a»; g() }\n}", "'Self' means nothing outside of P")
        checkRefused("struct P { a: u8 }", select)
        checkRefused("const A: u8 = «1 + 2»", "Only the code of a function or a test can be extracted")
    }

    /** A loop of its own is fine. */
    fun testOwnLoop() = assertNull(extract("fn f(a: Vec<u8>) { «for b in a { if b > 1 { break } }»; g() }").second)

    /** The lines of a text stay as they are. */
    fun testText() = check("fn f() {\n        «g(\"a\n        b\")»\n        h()\n}\n", "fn f() {\n        extracted()\n        h()\n}\n\nfn extracted() {\n    g(\"a\n        b\")\n}\n")

    fun testAllSelections() {
        val code = "fn f<T>(a: u8, move v: Vec<T>) -> u8 needs { S } {\n    let b = a?\n    match b { .A(x) if x > 1 => { x }, _ => g(|y| y + a) }\n    \"\$b \${v.len()}\"\n}"
        myFixture.configureByText("a.blood", code)
        for (start in code.indices) for (end in start..code.length) Extraction.of(myFixture.file as BloodFile, TextRange(start, end))
        for (cut in code.indices) {
            myFixture.configureByText("a.blood", code.take(cut))
            for (start in 0..cut step 7) Extraction.of(myFixture.file as BloodFile, TextRange(start, cut))
        }
    }

    fun testLong() {
        val lines = (1..5000).joinToString("\n") { "    g(a, \"\$a\")\n    let b$it: u8 = a" }
        val start = System.nanoTime()
        val (extraction, problem) = extract("fn f(a: u8) {\n«$lines»\n}\n")
        assertNull(problem)
        assertNotNull(extraction)
        val time = (System.nanoTime() - start) / 1_000_000
        assertTrue("$time ms", time < 20_000)
    }
}
