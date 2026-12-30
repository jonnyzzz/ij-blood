package com.jonnyzzz.blood

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.ChangeSignature
import com.jonnyzzz.blood.features.ChangeSignatureProcessor
import com.jonnyzzz.blood.features.Extraction
import com.jonnyzzz.blood.features.ImplementTrait
import com.jonnyzzz.blood.features.IntroduceVariable
import com.jonnyzzz.blood.features.NewParameter
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.targets
import com.jonnyzzz.blood.tool.Finding
import com.intellij.psi.search.GlobalSearchScope

/** What an audit of the whole code has found. */
class AuditTest : BasePlatformTestCase() {
    private fun seconds(action: () -> Unit): Double = System.nanoTime().let { action(); (System.nanoTime() - it) / 1e9 }

    private fun assertQuick(limit: Double, action: () -> Unit) = seconds(action).let { assertTrue("It took $it s", it < limit) }

    private fun target(code: String): NamedElement? {
        myFixture.configureByText("a.blood", code)
        return targets(myFixture.file.findElementAt(myFixture.caretOffset)!!.parent).firstOrNull()
    }

    fun testAliasesInCircles() {
        assertQuick(3.0) { assertNull(target("type A = A\ntype A = A\nfn f(a: A) { a.<caret>missing() }\n")) }
        assertQuick(3.0) { assertNull(target("type A = B\ntype A = B\ntype B = A\ntype B = A\nfn f(a: A) { a.<caret>missing() }\n")) }
    }

    fun testPipeClosure() {
        assertEquals(5, target("fn f(x: u8) { apply(|x| x, <caret>x) }\n")!!.textOffset)
        assertEquals(21, target("fn f(x: u8) { apply(|x| <caret>x, x) }\n")!!.textOffset)
        assertEquals(21, target("fn f(x: u8) { apply(|x| g(1, <caret>x), x) }\n")!!.textOffset)
        assertEquals(23, target("fn f(x: u8) { let g = |x| x + <caret>x }\n")!!.textOffset)
    }

    fun testComparisonInArgument() {
        assertEquals("A", target("enum A { Same }\nenum B { Same }\nfn take(ok: bool, value: A) -> B { .Same }\nfn f(a: u8, b: u8) -> B { take(a < b, .<caret>Same) }\n")!!.container)
    }

    private fun introduce(code: String): String {
        val start = code.indexOf("[[")
        val end = code.lastIndexOf("]]") - 2
        myFixture.configureByText("a.blood", code.removeRange(end + 2, end + 4).removeRange(start, start + 2))
        val expression = Expressions.around(myFixture.file, TextRange(start, end)).first { it.range == TextRange(start, end) }
        val (place, problem) = Expressions.place(expression)
        if (place == null) return problem!!
        WriteCommandAction.runWriteCommandAction(project) { IntroduceVariable.insert(myFixture.editor.document, expression, place, "it") }
        return myFixture.editor.document.text
    }

    fun testOrder() {
        val before = "Code before it in the statement has to run first"
        assertEquals(before, introduce("struct P { n: u64 }\nfn P.next<T>(mut p: P, v: T) -> u64 { p.n += 1; p.n }\nfn f(mut p: P) -> u64 { p.next<u8>(0u8) + [[p.n]] }\n"))
        assertEquals(before, introduce("service S { fn read() -> u64 }\nfn f() -> u64 needs { S } { S.read() * 10u64 + [[S.read()]] }\n"))
        assertEquals(before, introduce("fn a<T>(v: T) -> u64 needs { S } { 1 }\nfn f() -> u64 { a<u8>(1) * 10u64 + [[a<u8>(2)]] }\n"))
    }

    fun testSelfInParameter() {
        myFixture.configureByText("a.blood", "trait T { fn get(p: Self) -> u8 }\nstruct P { n: u8 }\nimpl T for P { fn get(p: Self) -> u8 { <selection>p.n</selection> } }\n")
        val selection = myFixture.editor.selectionModel
        val (extraction, problem) = Extraction.of(myFixture.file as BloodFile, TextRange(selection.selectionStart, selection.selectionEnd))
        assertNull(extraction)
        assertEquals("'Self' means nothing outside of P", problem)
    }

    private fun change(code: String, vararg now: NewParameter): String {
        myFixture.configureByText("a.blood", code)
        val function = ChangeSignature.declared(ChangeSignature.target(myFixture.file, myFixture.caretOffset)!!).first!!
        return try {
            ChangeSignatureProcessor(project, function, now.toList()).run()
            myFixture.editor.document.text
        } catch (e: ConflictsInTestsException) {
            e.messages.joinToString()
        }
    }

    fun testChangeSignature() {
        assertEquals("'\"\${tick(mut n)}\"' may do something, and would be removed", change("fn dis<caret>card(s: str) {}\nfn g(mut n: u8) { discard(\"\${tick(mut n)}\") }\n"))
        assertEquals("fn f() {}\nfn g() { f() }\n", change("fn f<caret>(s: str) {}\nfn g() { f(\"a\") }\n"))
        // A default that calls relied on
        assertEquals("fn f(a: u8) -> u8 { a }\nfn g() { f(7); f(1) }\n", change("fn f<caret>(a: u8 = 7) -> u8 { a }\nfn g() { f(); f(1) }\n", NewParameter(0, "a: u8")))
        assertEquals("fn f(r#if: u8) { r#if; \"\${r#if}\"; P { a: r#if } }\n", change("fn f<caret>(a: u8) { a; \"\$a\"; P { a } }\n", NewParameter(0, "r#if: u8")))
        // The text in the dialog is the one of the code
        myFixture.configureByText("a.blood", "fn label(s: str = \"a  b\") -> str { s }\n")
        assertEquals("s: str = \"a  b\"", Types.parameters(PsiTreeUtil.findChildOfType(myFixture.file, NamedElement::class.java)!!).single().source)
    }

    fun testManyCalls() {
        val calls = 5_000
        assertQuick(15.0) {
            val text = change("fn f<caret>(a: u8, b: u8) {}\nfn g() {\n" + "    f(1, 2)\n".repeat(calls) + "}\n", NewParameter(1, "b: u8"), NewParameter(0, "a: u8"))
            assertEquals(calls, text.split("f(2, 1)").size - 1)
        }
    }

    fun testLongLists() {
        val names = (1..5_000).map { "a$it" }
        myFixture.configureByText("a.blood", "fn f(${names.joinToString { "$it: u64" }}) {}\nfn g() { f(${names.joinToString { "1" }}) }\n")
        val function = PsiTreeUtil.findChildOfType(myFixture.file, NamedElement::class.java)!!
        assertQuick(0.5) { assertSize(5_000, Types.parameters(function)) }
        val call = PsiTreeUtil.findChildrenOfType(myFixture.file, ReferenceElement::class.java).last { it.text == "f" }
        assertQuick(0.5) { assertSize(5_000, Types.arguments(Types.brackets(call)!!)) }
    }

    fun testLongNamespace() {
        val space = "a".repeat(10_000)
        assertQuick(5.0) {
            myFixture.addFileToProject("long.blood", "namespace $space\n" + (1..10_000).joinToString("\n") { "fn long$it() {}" })
            DeclarationIndex.named("long1", GlobalSearchScope.allScope(project))
        }
    }

    /** A bound with arguments ends with `>>`. */
    fun testBoundWithArguments() {
        myFixture.configureByText("a.blood", "trait Show {}\ntrait Bound<A> {}\nstruct B<caret>ox<T: Bound<u8>> { item: T }\n")
        val box = myFixture.file.findElementAt(myFixture.caretOffset)!!.parent as NamedElement
        val trait = ImplementTrait.traits(box).first { it.declaration.name == "Show" }.element(psiManager)!!
        assertEquals("impl<T: Bound<u8>> Show for Box<T> {\n\n}", ImplementTrait.text(trait, box))
    }

    fun testLintPath() {
        myFixture.configureByText("a.blood", "namespace p\nfn f() fails { a.E, b.E } {}\nfn g() fails { E, F } {}\n")
        fun shown(name: String, function: String) = Finding("unused_fails", false, "`fails { $name }` is never raised", "", function, null, 0, 0, "").range(myFixture.file as BloodFile, myFixture.editor.document)?.let { myFixture.file.text.substring(it.startOffset - 2, it.endOffset) }
        assertEquals("b.E", shown("p.b.E", "p.f"))
        assertEquals("a.E", shown("p.a.E", "p.f"))
        assertEquals("{ E", shown("p.E", "p.g"))
        assertEquals("{ E", shown("other.E", "p.g"))
    }
}
