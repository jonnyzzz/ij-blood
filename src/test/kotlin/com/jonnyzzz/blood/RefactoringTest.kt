package com.jonnyzzz.blood

import com.intellij.psi.PsiElement
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.refactoring.safeDelete.SafeDeleteProcessor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.FindImplementedUsages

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

    /** The braces are a body, and `x` isn't short for a field. */
    fun testRenameReturned() {
        checkRename("struct P { x: u8 }\nfn f(x|: P) -> P { x }", "y", "struct P { x: u8 }\nfn f(y: P) -> P { y }")
        checkRename("struct P { x: u8 }\nfn f(x<caret>: P) { g(|a: u8| -> n.P { x }) }", "y", "struct P { x: u8 }\nfn f(y: P) { g(|a: u8| -> n.P { y }) }")
    }

    /** The `from` in the head is a name, and what follows is no part of it. */
    fun testRenameAfterHead() = checkRename(
        "fn f(at: u64, from: u64) {\n    let a = if at > from { at } else { from }\n    let b| = if a > 3 { a } else { 3 }\n    b\n}", "c",
        "fn f(at: u64, from: u64) {\n    let a = if at > from { at } else { from }\n    let c = if a > 3 { a } else { 3 }\n    c\n}",
    )

    /** From each of the places, all of them change, and nothing else does. */
    private fun checkTogether(code: String) {
        val after = code.replace("|", "").replace("go!", "run").replace("!", "")
        val places = Regex("go!(?=\\()").findAll(code.replace("|", "")).map { it.range.first }.toList()
        for (place in places) {
            val text = StringBuilder(code.replace("|", "")).insert(place, "<caret>").toString().replace("go!", "go")
            checkRename(text, "run", after)
        }
    }

    fun testRenameTrait() = checkTogether(
        "trait T { fn go!(x: Self); fn other(x: Self); }\ntrait U { fn go(x: Self); }\nstruct A {}\nstruct B {}\nstruct C {}\nimpl T for A { fn go!(x: A) {}\n fn other(x: A) { x.go!() } }\n" +
            "impl T for B { fn go!(x: B) {} }\nimpl U for C { fn go(x: C) {} }\nfn C.gone(c: C) { c.go() }\nfn f<X: T>(a: A, b: B, x: X) { a.go!(); b.go!(); x.go!(); T.go!(a) }",
    )

    fun testRenameService() = checkTogether(
        "service S { fn go!(x: u8); }\nservice O { fn go(x: u8); }\nlayer L(n: u8): O2, S needs { O } { fn go!(x: u8) { O.go(x) } }\nservice O2 { fn stop(); }\nlayer M: O { fn go(x: u8) {} }\n" +
            "layer S.Test: S { fn go!(x: u8) {} }\nfn f() needs { S, O } { S.go!(1); O.go(1) }",
    )

    fun testRenameTraitInOtherFiles() {
        val trait = myFixture.addFileToProject("t.blood", "namespace t\npub trait T { fn go(x: Self); }\n")
        val other = myFixture.addFileToProject("o.blood", "namespace o\nstruct B {}\nimpl t.T for B { fn go(x: B) {} }\nfn f(b: B) { b.go() }\n")
        checkRename("namespace a\nstruct A {}\nimpl t.T for A { fn g|o(x: A) {} }\n", "run", "namespace a\nstruct A {}\nimpl t.T for A { fn run(x: A) {} }\n")
        assertEquals("namespace t\npub trait T { fn run(x: Self); }\n", trait.text)
        assertEquals("namespace o\nstruct B {}\nimpl t.T for B { fn run(x: B) {} }\nfn f(b: B) { b.run() }\n", other.text)
    }

    /** The trait isn't there, so nobody knows whether it has the function. */
    fun testRenameOfUnknownTrait() {
        checkConflict("struct A {}\nimpl gone.T for A { fn go|(x: A) {} }", "run")
        checkConflict("layer L: gone.S { fn go|(x: u8) {} }", "run")
    }

    /** What `@derive(T)` adds is made by code, which has the names as texts. */
    fun testRenameOfDerivedTrait() {
        checkConflict("@deriver(d)\npub trait T { fn go|(x: Self); }", "run")
        checkConflict("@deriver(d) trait T { fn go(x: Self); }\nstruct A {}\nimpl T for A { fn go|(x: A) {} }", "run")
    }

    /** The code of `derive_a` has the name as a text, for a trait that isn't the derived one. */
    fun testRenameOfTraitInGenerator() {
        myFixture.addFileToProject("d.blood", "fn derive_a() { std.meta.add(\"go\") }\n")
        checkConflict("trait T { fn go|(x: Self); }", "run")
        checkRename("trait T { fn stop|(x: Self); }", "run", "trait T { fn run(x: Self); }")
    }

    fun testRenameOfDerivingService() = checkConflict("@derive(http.Api)\nservice S { fn go|(x: u8) }", "run")

    /** Only the name says what `x.go()` is, and the nearest isn't the only one. */
    fun testRenameOfDistantGuess() {
        myFixture.addFileToProject("other/b.blood", "namespace o\nstruct B {}\nfn B.go(b: B) {}\n")
        checkConflict("struct A {}\nfn A.go|(a: A) {}\nfn f() { let x = gone()\n x.go() }", "run")
        checkRename("struct A {}\nfn A.go|(a: A) {}\nfn f(x: A) { let y = x.clone()\n y.go() }", "run", "struct A {}\nfn A.run(a: A) {}\nfn f(x: A) { let y = x.clone()\n y.run() }")
    }

    fun testRenameLeavesUnknownField() {
        checkRename("trait T { fn go|(x: Self); }\nfn f(a: gone.A) { a.go; a.go() }", "run", "trait T { fn run(x: Self); }\nfn f(a: gone.A) { a.go; a.run() }")
    }

    fun testFindUsagesOfTrait() {
        val code = "trait T { fn go|(x: Self); }\nstruct A {}\nimpl T for A { fn go(x: A) {} }\nfn f<X: T>(a: A, x: X) { a.go(); x.go() }"
        myFixture.configureByText("a.blood", code.replace("|", "<caret>"))
        val handler = FindImplementedUsages().createFindUsagesHandler(myFixture.elementAtCaret, false)
        assertEquals(1, handler.secondaryElements.size)
        assertEquals(2, myFixture.findUsages(myFixture.elementAtCaret).size)
    }

    /** What the compiler calls a duplicate, and what it allows. */
    fun testRenameToTakenName() {
        checkConflict("namespace n\nfn a|() {}\nfn b() {}", "b")
        checkConflict("namespace n\nfn a|() {}\nconst b: u8 = 1", "b")
        checkConflict("namespace n\nstruct A| {}\nenum B {}", "B")
        checkConflict("struct A { a|: u8, b: u8 }", "b")
        checkConflict("enum E { A|, B }", "B")
        checkConflict("enum E { A|, C }\nfn E.B() {}", "B")
        checkConflict("struct A {}\nfn A.a|(x: A) {}\nfn A.b(x: A) {}", "b")
        checkConflict("trait T { fn a|(x: Self); fn b(x: Self); }", "b")
        // `a.b()` could mean either
        checkConflict("trait T { fn a|(x: Self); }\nstruct A {}\nfn A.b(x: A) {}\nimpl T for A { fn a(x: A) {} }", "b")
        checkConflict("struct A| {}", "u64")
        checkRename("struct A { a|: u8 }\nfn A.b(x: A) { x.a }", "b", "struct A { b: u8 }\nfn A.b(x: A) { x.b }")
        checkRename("struct A { a: u8 }\nstruct B { b: u8 }\nfn A.c|(x: A) {}\nfn B.d(x: B) {}\nfn d() {}", "d", "struct A { a: u8 }\nstruct B { b: u8 }\nfn A.d(x: A) {}\nfn B.d(x: B) {}\nfn d() {}")
    }

    /** The functions, parameters and variables of a layer share their names. */
    fun testRenameToTakenNameInLayer() {
        val service = "service S { fn go(); }\n"
        checkConflict(service + "layer L: S { let b: u8 = 1\n fn go|() {} }", "b")
        checkConflict(service + "layer L(b: u8): S { fn go|() {} }", "b")
        checkConflict("service S { fn go|(); }\nlayer L(b: u8): S { fn go() {} }", "b")
        checkConflict(service + "layer L(a|: u8): S { fn go() {} }", "go")
        checkConflict(service + "layer L: S { let a|: u8 = 1\n fn go() {} }", "go")
        checkRename("service S { fn go|(); }\nlayer L: S { fn go() { let b = 1 } }", "b", "service S { fn b(); }\nlayer L: S { fn b() { let b = 1 } }")
    }

    fun testRenameToTakenNameInOtherFiles() {
        myFixture.addFileToProject("b.blood", "namespace n\nfn b() {}\n")
        myFixture.addFileToProject("c.blood", "namespace m\nfn c() {}\n")
        checkConflict("namespace n\nfn a|() {}\n", "b")
        checkRename("namespace n\nfn a|() {}\n", "c", "namespace n\nfn c() {}\n")
        // Another program
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        myFixture.addFileToProject("p/d.blood", "namespace n\nfn d() {}\n")
        checkRename("namespace n\nfn a|() {}\n", "d", "namespace n\nfn d() {}\n")
    }

    /** The code still compiles then, and does something else. */
    fun testRenameToHiddenName() {
        checkConflict("const a|: u8 = 1\nfn f(b: u8) { a + b }", "b")
        checkConflict("fn a|() {}\nfn f() { let b = 1\n a() }", "b")
        checkRename("const a|: u8 = 1\nfn f(b: u8) { b }\nfn g() { a }", "b", "const b: u8 = 1\nfn f(b: u8) { b }\nfn g() { b }")
        checkRename("struct A { a|: u8 }\nfn f(x: A, b: u8) { x.a + b }", "b", "struct A { b: u8 }\nfn f(x: A, b: u8) { x.b + b }")
        myFixture.addFileToProject("in.blood", "namespace n.in\nfn b() {}\nfn f() { a() }\n")
        checkConflict("namespace n\nfn a|() {}\n", "b")
    }

    fun testRenameHidesOuterName() {
        myFixture.addFileToProject("n.blood", "namespace n\nfn b() {}\n")
        val use = myFixture.addFileToProject("use.blood", "namespace n.in\nfn f() { b() }\n")
        checkConflict("namespace n.in\nfn a|() {}\n", "b")
        assertEquals("namespace n.in\nfn f() { b() }\n", use.text)
        myFixture.addFileToProject("other.blood", "namespace m\nfn f() { n.b() }\n")
        checkRename("namespace m\nfn a|() {}\n", "b", "namespace m\nfn b() {}\n")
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
