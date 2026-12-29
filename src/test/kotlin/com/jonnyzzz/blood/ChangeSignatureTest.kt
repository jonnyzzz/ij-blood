package com.jonnyzzz.blood

import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.ChangeSignature
import com.jonnyzzz.blood.features.ChangeSignatureProcessor
import com.jonnyzzz.blood.features.NewParameter
import com.jonnyzzz.blood.psi.Types

class ChangeSignatureTest : BasePlatformTestCase() {
    /** [now] has the parameters by their indexes, with a new text behind a `=`, or a new one with its value behind a `:=`. */
    private fun change(code: String, vararg now: String) {
        myFixture.configureByText("a.blood", code)
        val target = ChangeSignature.target(myFixture.file, myFixture.caretOffset)!!
        val (function, problem) = ChangeSignature.declared(target)
        assertNull(problem)
        val before = Types.parameters(function!!)
        val parameters = now.map { item ->
            val index = item.substringBefore('=').toIntOrNull()
            if (index != null) NewParameter(index, if ('=' in item) item.substringAfter('=') else before[index].text)
            else item.split(" := ").let { NewParameter(null, it[0], it.getOrElse(1) { "" }) }
        }
        assertNull(ChangeSignature.problem(project, parameters))
        ChangeSignatureProcessor(project, function, parameters).run()
    }

    private fun check(code: String, vararg now: String, expected: String) {
        change(code, *now)
        assertEquals(expected, myFixture.editor.document.text)
    }

    private fun conflicts(code: String, vararg now: String): List<String> = try {
        change(code, *now)
        emptyList()
    } catch (e: ConflictsInTestsException) {
        e.messages.sorted()
    }

    fun testAdd() = check("fn f<caret>(a: u8) { a }\nfn g() { f(1); f(f(2)) }\n", "0", "b: u8 := 7", expected = "fn f(a: u8, b: u8) { a }\nfn g() { f(1, 7); f(f(2, 7), 7) }\n")

    fun testAddFirst() = check("fn <caret>f() {}\nfn g() { f() }\n", "b: Vec<u8> := []", expected = "fn f(b: Vec<u8>) {}\nfn g() { f([]) }\n")

    /** With a default value, the calls can stay as they are. */
    fun testAddDefault() = check("fn f<caret>(a: u8) { a }\nfn g() { f(1) }\n", "0", "b: u8 = 3", expected = "fn f(a: u8, b: u8 = 3) { a }\nfn g() { f(1) }\n")

    fun testRemove() = check("fn f<caret>(a: u8, b: Map<u8, u8>, c: u8) { a + c }\nfn g() { f(1, m, 3) }\n", "0", "2", expected = "fn f(a: u8, c: u8) { a + c }\nfn g() { f(1, 3) }\n")

    fun testRemoveAll() = check("fn f<caret>(a: u8) {}\nfn g() { f(1) }\n", expected = "fn f() {}\nfn g() { f() }\n")

    fun testMoveFromCall() = check("fn f(a: u8, b: u8) { a - b }\nfn g() { f<caret>(1, h(2, 3)) }\n", "1", "0", expected = "fn f(b: u8, a: u8) { a - b }\nfn g() { f(h(2, 3), 1) }\n")

    fun testRename() = check(
        "struct P { a: u8 }\nfn f<caret>(a: u8) -> P { \"\$a \${a}\"; f(a); P { a } }\n", "0=mut n: u16", expected = "struct P { a: u8 }\nfn f(mut n: u16) -> P { \"\$n \${n}\"; f(n); P { a: n } }\n",
    )

    /** What a call left out has to be written when something follows it. */
    fun testDefaults() = check("fn f<caret>(a: u8, b: u8 = 2, c: u8 = 3) {}\nfn g() { f(1); f(1, 5) }\n", "0", "2", "1", expected = "fn f(a: u8, c: u8 = 3, b: u8 = 2) {}\nfn g() { f(1); f(1, 3, 5) }\n")

    fun testLines() = check(
        "fn f<caret>(\n    a: u8, // one\n    b: u8,\n) {}\nfn g() {\n    f(\n        1,\n        2,\n    )\n}\n".replace(" // one", ""), "0", "1", "c: u8 := 3",
        expected = "fn f(\n    a: u8,\n    b: u8,\n    c: u8,\n) {}\nfn g() {\n    f(\n        1,\n        2,\n        3,\n    )\n}\n",
    )

    fun testMethod() = check(
        "struct S {}\nfn S.f<caret>(s: S, a: u8) {}\nfn g(s: S) { s.f(1); S.f(s, 1) }\n", "0", "b: u8 := 9", "1", expected = "struct S {}\nfn S.f(s: S, b: u8, a: u8) {}\nfn g(s: S) { s.f(9, 1); S.f(s, 9, 1) }\n",
    )

    /** From an `impl` too, all of them change. Each keeps its own names, and only the trait can have a default value. */
    fun testTrait() = check(
        "trait T { fn go(x: Self, a: u8) }\nstruct S {}\nimpl T for S { fn go(s: S, a: u8) { a } }\nimpl T for u8 { fn g<caret>o(s: u8, z: u8) { z } }\nfn h(s: S) { s.go(1); T.go(s, 2) }\n", "0", "1=b: u16", "c: bool = true",
        expected = "trait T { fn go(x: Self, b: u16, c: bool = true) }\nstruct S {}\nimpl T for S { fn go(s: S, b: u16, c: bool) { b } }\nimpl T for u8 { fn go(s: u8, z: u16, c: bool) { z } }\nfn h(s: S) { s.go(1); T.go(s, 2) }\n",
    )

    fun testClosure() {
        check("fn f<caret>(a: u8, c: |u8, u8| -> u8) {}\nfn g() { f(1) { x => x }; f(1, |a, b| a) }\n", "b: u8 := 0", "0", "1", expected = "fn f(b: u8, a: u8, c: |u8, u8| -> u8) {}\nfn g() { f(0, 1) { x => x }; f(0, 1, |a, b| a) }\n")
        check("fn f<caret>(c: |u8| -> u8) {}\nfn g() { f { x => x } }\n", "b: u8 := 0", "0", expected = "fn f(b: u8, c: |u8| -> u8) {}\nfn g() { f(0) { x => x } }\n")
    }

    fun testOtherFile() {
        val other = myFixture.addFileToProject("b.blood", "namespace m\nfn g() { n.f(1) }\n")
        change("namespace n\npub fn f<caret>(a: u8) {}\n", "b: str := \"x, y\"", "0")
        assertEquals("namespace m\nfn g() { n.f(\"x, y\", 1) }\n", other.text)
    }

    fun testConflicts() {
        assertEquals(listOf("a is still used here"), conflicts("fn f<caret>(a: u8) { a }\n"))
        assertEquals(listOf("'h()' may do something, and would be removed"), conflicts("fn f<caret>(a: u8) {}\nfn g() { f(h()) }\n"))
        assertEquals(listOf("f is used as a value here, and what gets it may expect the old parameters"), conflicts("fn f<caret>(a: u8) {}\nfn g() { each(f) }\n", "0", "b: u8 := 1"))
        assertEquals(listOf("The value in front of the dot is the first parameter, so this call stays as it is"), conflicts("struct S {}\nfn S.f<caret>(s: S, a: u8) {}\nfn g(s: S) { s.f(1) }\n", "1", "0"))
        assertEquals(listOf("f has the name b already"), conflicts("fn f<caret>(a: u8) { let b = 1u8 }\n", "0", "b: u8 := 1"))
        assertEquals(listOf("f has the name b already"), conflicts("fn f<caret>(a: u8) { let b = a }\n", "0=b: u8"))
        assertSize(1, conflicts("fn f<caret>(a: u8, // one\n b: u8) {}\n", "1", "0"))
        // Two names may change places
        assertEmpty(conflicts("fn f<caret>(a: u8, b: u8) { a - b }\n", "0=b: u8", "1=a: u8"))
        assertEquals("fn f(b: u8, a: u8) { b - a }\n", myFixture.editor.document.text)
    }

    fun testProblems() {
        fun problem(text: String, value: String = "1") = ChangeSignature.problem(project, listOf(NewParameter(null, text, value)))
        for (text in listOf("", "a", "a:", "a: u8, b: u8", "a: u8) {} fn g(", "a: u8 {", "1: u8", "a: u8 // b", "fn: u8")) assertNotNull(text, problem(text))
        for (text in listOf("a: u8", "mut a: Vec<Map<u8, u8>>", "move a: |u8, u8| -> u8", "a: view str = \"b, c\"", "a: (u8, u8)")) assertNull(text, problem(text))
        for (value in listOf("", "1, 2", "1)", "(", "1 // a")) assertNotNull(value, problem("a: u8", value))
        assertEquals("'a' has a default value, so 'b' has to have one too, or to stand before it", ChangeSignature.problem(project, listOf(NewParameter(0, "a: u8 = 1"), NewParameter(1, "b: u8"))))
        assertNull(ChangeSignature.problem(project, listOf(NewParameter(0, "a: u8 = 1"), NewParameter(1, "b: |u8| -> u8"))))
        assertEquals("There are two parameters 'a'", ChangeSignature.problem(project, listOf(NewParameter(0, "a: u8"), NewParameter(1, "a: u8"))))
    }

    fun testManyCalls() {
        val calls = (1..5000).joinToString("\n") { "    f($it, f(1, 2))" }
        val start = System.nanoTime()
        change("fn f<caret>(a: u8, b: u8) {}\nfn g() {\n$calls\n}\n", "1", "0", "c: u8 := 3")
        val time = (System.nanoTime() - start) / 1_000_000
        assertTrue(myFixture.editor.document.text.contains("    f(f(2, 1, 3), 4999, 3)\n"))
        assertTrue("$time ms", time < 20_000)
    }
}
