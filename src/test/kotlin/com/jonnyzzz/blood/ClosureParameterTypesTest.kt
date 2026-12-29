package com.jonnyzzz.blood

import com.intellij.openapi.application.runWriteAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.targets

/** The parameter of a closure has the type that the `|..|` of the function it is passed to gives it. */
class ClosureParameterTypesTest : BasePlatformTestCase() {
    private var count = 0

    /** Each case is a small project, where the name behind `<use>` has to lead to the one behind `<def>`, and to nothing else. */
    private fun check(vararg texts: String) {
        val root = "p${count++}"
        var definition: Pair<PsiFile, Int>? = null
        var use: Pair<PsiFile, Int>? = null
        for ((i, text) in texts.withIndex()) {
            val def = text.replace("<use>", "").indexOf("<def>")
            val from = text.replace("<def>", "").indexOf("<use>")
            val file = myFixture.addFileToProject("$root/f$i.blood", text.replace("<def>", "").replace("<use>", ""))
            if (def >= 0) definition = file to def
            if (from >= 0) use = file to from
        }
        val (file, offset) = use!!
        fun show(file: PsiFile, offset: Int) = "${file.name}: ${file.text.substring(offset).lineSequence().first()}"
        val mention = file.findElementAt(offset)!!.parent as? ReferenceElement ?: throw AssertionError("No mention: ${texts.first { "<use>" in it }}")
        val found = targets(mention).map { show(it.containingFile, it.textOffset) }
        assertEquals(texts.first { "<use>" in it }, listOfNotNull(definition?.let { show(it.first, it.second) }), found)
        // The next case mustn't see this one
        runWriteAction { myFixture.findFileInTempDir(root).delete(this) }
    }

    /** So many types with members of these names that guessing by the name alone can't find the right one. */
    private fun others(vararg names: String) = (1..20).joinToString("\n") { i ->
        "namespace other$i\n" + names.joinToString("\n") { "pub struct T$i$it { $it: u8 }\nfn T$i$it.$it(t: T$i$it) {}\nfn $it() {}\nenum E$i$it { $it }" }
    }

    private val library = """
        namespace std;
        @prelude pub enum std.Option<T> { None, Some { value: T } }
        @prelude pub struct std.Vec<T> { priv items: buf<T> }
        pub fn std.Vec.map<T, U>(v: Vec<T>, f: |T| -> U) -> Vec<U> {}
    """.trimIndent()

    /** Signs in the types and values of other parameters, which mustn't be taken for those of the closure. */
    fun testOtherParameters() {
        val types = "namespace a\nstruct P { <def>x: u8 }\nstruct Q { x: u8 }\nconst A: u32 = 1\n"
        check(types + "fn P.on(p: P, f: |Self| -> bool) {}\nfn f(p: P) { p.on(|q| q.<use>x > 1) }", others("x"))
        check(types + "fn on(a: u32 = A | A, f: |P| -> bool) {}\nfn f() { on(1, |q| q.<use>x > 1) }", others("x"))
        check(types + "fn on(m: Map<|Q, Q| -> P, Q>, f: |Q, view P| -> |Q| -> bool) {}\nfn f() { on(1, |a, b| b.<use>x > 1) }", others("x"))
        check(types + "fn on(f: |Q, // first\n P| -> bool) {}\nfn f() { on(|a, b| b.<use>x > 1) }", others("x"))
    }

    fun testClosureParameterTypes() {
        // Another `x` in the same file, so that only the type of the closure parameter can tell which one is meant
        val type = "namespace a\nstruct P { <def>x: u8 }\nstruct Q { x: u8 }\n"
        check(type + "fn f(all: Vec<P>) { all.map(|p| p.<use>x) }", library, others("x"))
        check(type + "struct View<T> {}\nfn View.pick<T>(v: View<T>, f: |T, T| -> bool) {}\nfn f(v: View<P>) { v.pick(|a, b| a.<use>x > b.x) }", others("x"))
        check("namespace a\nstruct View<Msg> { <def>x: u8 }\nstruct Other { x: u8 }\nfn View.col<Msg>(mut v: View<Msg>, body: |mut View<Msg>| -> ()) {}\n" +
            "fn f(v: View<u8>) { v.col(|mut inner| { inner.<use>x }) }", others("x"))
    }
}
