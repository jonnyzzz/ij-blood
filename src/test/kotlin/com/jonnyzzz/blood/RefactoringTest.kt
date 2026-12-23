package com.jonnyzzz.blood

import com.intellij.psi.PsiElement
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.refactoring.safeDelete.SafeDeleteProcessor
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** `|` is where the caret is. */
class RefactoringTest : BasePlatformTestCase() {
    private fun checkRename(before: String, name: String, after: String) {
        myFixture.configureByText("a.blood", if ("<caret>" in before) before else before.replace("|", "<caret>"))
        myFixture.renameElementAtCaretUsingHandler(name)
        assertEquals(after, myFixture.editor.document.text)
    }

    fun testRenameFunction() {
        val other = myFixture.addFileToProject("b.blood", "namespace n\nfn h(l: Line) { l.total(); Line.total(l); \"\${l.total()}\" }\n")
        checkRename("namespace n\nstruct Line {}\nfn Line.to|tal(l: Line) {}\n", "sum", "namespace n\nstruct Line {}\nfn Line.sum(l: Line) {}\n")
        assertEquals("namespace n\nfn h(l: Line) { l.sum(); Line.sum(l); \"\${l.sum()}\" }\n", other.text)
    }

    fun testRenameType() = checkRename(
        "namespace n\nstruct Li|ne {}\nfn Line.total(l: Line) -> Vec<Line> {}\nimpl Eq for Line {}\n", "Row", "namespace n\nstruct Row {}\nfn Row.total(l: Row) -> Vec<Row> {}\nimpl Eq for Row {}\n",
    )

    fun testRenameVariable() {
        checkRename("fn f(a|: u8) { \"\$a \${a}\"; g(a) }", "b", "fn f(b: u8) { \"\$b \${b}\"; g(b) }")
        checkRename("fn f() { let r = match a { .A(x) | .B(x<caret>) => x } }", "y", "fn f() { let r = match a { .A(y) | .B(y) => y } }")
    }

    /** `P { x }` is short for `P { x: x }`, which has to be written out when only one of them changes. */
    fun testRenameShorthand() {
        checkRename("fn f(x|: u8) { P { x } }", "y", "fn f(y: u8) { P { x: y } }")
        checkRename("struct P { x|: u8 }\nfn f(x: u8) { P { x }; P { x: x } }", "y", "struct P { y: u8 }\nfn f(x: u8) { P { y: x }; P { y: x } }")
        checkRename("struct P { x: u8 }\nfn f(p: P) { let P { x| } = p\n x }", "y", "struct P { x: u8 }\nfn f(p: P) { let P { x: y } = p\n y }")
        checkRename("struct P { x|: u8 }\nfn f(p: P) { let P { x } = p\n x + p.x }", "y", "struct P { y: u8 }\nfn f(p: P) { let P { y: x } = p\n x + p.y }")
    }

    // Safe Delete

    private fun checkDelete(before: String, after: String) {
        myFixture.configureByText("a.blood", before.replace("|", "<caret>"))
        delete(myFixture.elementAtCaret)
        assertEquals(after, myFixture.editor.document.text)
    }

    private fun delete(element: PsiElement) = SafeDeleteProcessor.createInstance(project, null, arrayOf(element), false, false).run()

    fun testSafeDelete() {
        checkDelete("fn a() {}\n\n/// Doc\n/// more\n@inline\nfn b|() { b() }\n\nfn c() {}\n", "fn a() {}\n\nfn c() {}\n")
        checkDelete("struct P {\n    x|: u8,\n    y: u8,\n}\n", "struct P {\n    y: u8,\n}\n")
        val used = "fn a() { b() }\n\nfn b|() {}\n"
        try {
            checkDelete(used, "")
            fail("It is used, and was deleted")
        } catch (_: ConflictsInTestsException) {
            myFixture.checkResult(used.replace("|", ""))
        }
    }
}
