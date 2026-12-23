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

    /** The braces are the block of the `if`, and no value of a type `MAX`. */
    fun testRenameInHead() {
        checkRename("const MA|X: u64 = 9\nfn f(x: u64) -> u64 { if x >= MAX { MAX } else { x } }", "TOP", "const TOP: u64 = 9\nfn f(x: u64) -> u64 { if x >= TOP { TOP } else { x } }")
        checkRename("const MA|X: u64 = 9\nfn f(x: u64) { g(x, if x >= MAX { MAX } else { x }); while x < MAX { MAX } }", "TOP", "const TOP: u64 = 9\nfn f(x: u64) { g(x, if x >= TOP { TOP } else { x }); while x < TOP { TOP } }")
    }

    /** Only the compiler knows all that has to change then. */
    fun testRenameOfImplementations() {
        checkConflict("trait T { fn go|(x: Self); }\nstruct A {}\nimpl T for A { fn go(x: A) {} }", "run")
        checkConflict("trait T { fn go(x: Self); }\nstruct A {}\nimpl T for A { fn go|(x: A) {} }", "run")
        checkConflict("service S { fn go|(x: u8); }\nlayer L(): S { fn go(x: u8) {} }", "run")
        checkConflict("service S { fn go(x: u8); }\nlayer L(): S { fn go|(x: u8) {} }", "run")
    }

    fun testRenameOfGuesses() {
        val types = "struct A {}\nstruct B {}\nfn A.go|(a: A) {}\nfn B.go(b: B) {}\n"
        checkConflict(types + "fn f(x: Unknown) { x.y.go() }", "run")
        checkRename(types + "fn f(a: A, b: B) { a.go(); b.go() }", "run", types.replace("A.go|", "A.run") + "fn f(a: A, b: B) { a.run(); b.go() }")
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

    private fun checkConflict(before: String, name: String) {
        try {
            checkRename(before, name, "")
        } catch (_: ConflictsInTestsException) {
            return myFixture.checkResult(before.replace("|", ""))
        }
        fail("Renamed: " + myFixture.editor.document.text)
    }

    /** The code would mean something else then. */
    fun testRenameToUsedName() {
        checkConflict("fn f(a|: u64) -> u64 { let b = 2; a + b }", "b")
        checkConflict("fn f(b: u64) -> u64 { let a| = 2; a + b }", "b")
        checkConflict("const LIMIT: u64 = 1\nfn f(a|: u64) -> u64 { a + LIMIT }", "LIMIT")
        checkRename("fn f(a|: u64) -> u64 { { let b = 2; b }; a }", "b", "fn f(b: u64) -> u64 { { let b = 2; b }; b }")
        checkRename("fn f(a|: P) -> u64 { a.b }\nfn g(b: u64) { b }", "b", "fn f(b: P) -> u64 { b.b }\nfn g(b: u64) { b }")
    }

    /** `$r#if` would be the variable `r`, and a text. */
    fun testRenameInText() = checkRename("fn f(a|: u64) -> str { \"\$a, \${a}\" }", "r#if", "fn f(r#if: u64) -> str { \"\${r#if}, \${r#if}\" }")

    /** The name of a test is a text, also with a dollar in it. */
    fun testRenameLeavesNamesOfTests() =
        checkRename("const TI|TLE: u64 = 1\ntest \"\$TITLE \${TITLE}\" { TITLE == 1 }", "OTHER", "const OTHER: u64 = 1\ntest \"\$TITLE \${TITLE}\" { OTHER == 1 }")

    /** The package says by a text what it starts with. */
    fun testEntry() {
        myFixture.addFileToProject("package.blood", "Package { name: \"app\", entry: \"app.main\" }")
        checkConflict("namespace app\nfn ma|in() {}\n", "start")
        try {
            checkDelete("namespace app\nfn ma|in() {}\n", "")
            fail("The package starts with it, and it was deleted")
        } catch (_: ConflictsInTestsException) {
        }
        checkDelete("namespace app\n\nfn ot|her() {}\n", "namespace app\n")
    }
}
