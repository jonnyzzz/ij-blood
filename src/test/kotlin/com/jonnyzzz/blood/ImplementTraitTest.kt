package com.jonnyzzz.blood

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.ImplementTrait
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement

class ImplementTraitTest : BasePlatformTestCase() {
    private fun type() = myFixture.file.children.filterIsInstance<NamedElement>().first { it.kind == Kind.STRUCT || it.kind == Kind.ENUM }
    private fun offered() = ImplementTrait.traits(type()).map { it.declaration.name }

    private fun implement(trait: String, isNew: Boolean = false) {
        ImplementTrait.implement(project, ImplementTrait.traits(type()).first { it.declaration.name == trait }.element(psiManager)!!, type(), isNew)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    fun testInThisFile() {
        myFixture.configureByText("a.blood", "namespace a\n\nstruct <caret>P { x: u8 }\n\ntrait T {\n    fn go(p: Self, by: u8 = 1) -> P from {} // Why\n    fn more(p: Self) -> u8 { 1 }\n    fn end(\n        mut p: Self,\n        // Of all\n        all: Vec<P>,\n    ) fails { E }\n}\n\nimpl T for u8 { fn go(p: Self, by: u8) -> P {} }\n\nfn f() {}\n")
        assertTrue(myFixture.availableIntentions.any { it.text == "Implement trait for 'P'" })
        implement("T")
        myFixture.checkResult("namespace a\n\nstruct P { x: u8 }\n\nimpl T for P {\n    fn go(p: Self, by: u8) -> P {\n        <caret>\n    }\n\n    fn end(mut p: Self, all: Vec<P>) fails { E } {\n\n    }\n}\n\ntrait T {\n    fn go(p: Self, by: u8 = 1) -> P from {} // Why\n    fn more(p: Self) -> u8 { 1 }\n    fn end(\n        mut p: Self,\n        // Of all\n        all: Vec<P>,\n    ) fails { E }\n}\n\nimpl T for u8 { fn go(p: Self, by: u8) -> P {} }\n\nfn f() {}\n")
    }

    /** Only traits are to choose from, without those that the type has, and Blood's own come last. */
    fun testOffered() {
        myFixture.addFileToProject("b.blood", "namespace a.b\npub trait Far { fn far(p: Self) }\ntrait Done { fn done(p: Self) }\nstruct Other {}\nimpl Done for a.P { fn done(p: Self) {} }\nimpl Far for Other { fn far(p: Self) {} }\n")
        myFixture.configureByText("a.blood", "namespace a\nenum <caret>P { A }\ntrait Near {}\ntrait Empty {}\nimpl Empty for P {}\n")
        val found = offered()
        assertEquals(listOf("Near", "Far"), found.take(2))
        assertFalse(found.toString(), found.any { it in setOf("Done", "Empty", "Other", "P", "u8", "str") })
        assertEquals(found, found.distinct())
        implement("Far")
        // Behind the `impl`s that the type has
        assertTrue(myFixture.file.text, myFixture.file.text.startsWith("namespace a\nenum P { A }\n\nimpl b.Far for P {\n    fn far(p: Self) {\n"))
    }

    /** `@derive` implements a trait as well, also one with a path. */
    fun testDerived() {
        myFixture.addFileToProject("b.blood", "namespace a.b\npub trait Far {}\npub trait Other {}\n")
        myFixture.configureByText("a.blood", "namespace a\ntrait Near {}\n\n/// Doc.\n@derive(Near, b.Far)\nstruct <caret>P { x: u8 }\n")
        assertEquals(listOf("Other"), offered())
    }

    fun testWithoutBraces() {
        for (code in listOf("struct <caret>Id(u64)\n", "struct I<caret>d(u64)\nstruct Q {}\n")) {
            myFixture.configureByText("a.blood", code)
            assertEquals(1, myFixture.availableIntentions.count { it.text == "Implement trait for 'Id'" })
        }
    }

    fun testInNewFile() {
        myFixture.addFileToProject("b.blood", "namespace a.b\ntrait BigThing { fn go(p: Self) }\n")
        myFixture.configureByText("a.blood", "namespace a\nstruct <caret>HTTPLine<X: Eq, Y> { x: X }\n")
        implement("BigThing", isNew = true)
        val made = myFixture.findFileInTempDir("big_thing_for_http_line.blood")
        assertEquals("namespace a\n\nimpl<X: Eq, Y> b.BigThing for HTTPLine<X, Y> {\n    fn go(p: Self) {\n        \n    }\n}\n", FileDocumentManager.getInstance().getDocument(made)!!.text)
    }

    /** One goes on typing between the braces, on a line of its own. */
    fun testWithoutFunctions() {
        myFixture.configureByText("a.blood", "trait T {}\nstruct <caret>P {}\n")
        implement("T")
        myFixture.checkResult("trait T {}\nstruct P {}\n\nimpl T for P {\n    <caret>\n}\n")
    }

    fun testTypeArguments() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("a.blood", "namespace a\ntrait Into<A> { fn go(p: Self, a: A) -> Vec<A> }\nstruct <caret>P {}\n")
        implement("Into")
        myFixture.type("u8\t")
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        myFixture.type("[a]")
        myFixture.checkResult("namespace a\ntrait Into<A> { fn go(p: Self, a: A) -> Vec<A> }\nstruct P {}\n\nimpl Into<u8> for P {\n    fn go(p: Self, a: u8) -> Vec<u8> {\n        [a]\n    }\n}\n")
    }

    /** The names of the trait's file may mean nothing in another namespace. */
    fun testMissing() {
        myFixture.addFileToProject("a.blood", "namespace a.x\nstruct P {}\nstruct E {}\ntrait T<A, B> {\n fn go(p: Self, a: A) -> Map<P, B> needs { std.sys.Fs } fails { E };\n fn has(p: Self) -> bool;\n fn more(p: P)\n}\n")
        myFixture.configureByText("b.blood", "namespace b\nstruct Q {}\nimpl a.x.T<Vec<u8>, str> for <caret>Q {\n    fn has(q: Q) -> bool { true }\n}\n")
        myFixture.launchAction(myFixture.findSingleIntention("Implement missing functions"))
        myFixture.checkResult("namespace b\nstruct Q {}\nimpl a.x.T<Vec<u8>, str> for Q {\n    fn has(q: Q) -> bool { true }\n\n    fn go(p: Self, a: Vec<u8>) -> Map<a.x.P, str> needs { std.sys.Fs } fails { a.x.E } {\n        <caret>\n    }\n\n    fn more(p: a.x.P) {\n\n    }\n}\n")
        assertFalse(myFixture.availableIntentions.any { it.text == "Implement missing functions" })
    }

    fun testMissingInEmpty() {
        for (braces in listOf("{}", "{ }", "{\n}")) {
            myFixture.configureByText("b.blood", "trait T { fn go(p: Self) }\nstruct Q {}\nimpl <caret>T for Q $braces\n")
            myFixture.launchAction(myFixture.findSingleIntention("Implement missing functions"))
            myFixture.checkResult("trait T { fn go(p: Self) }\nstruct Q {}\nimpl T for Q {\n    fn go(p: Self) {\n        <caret>\n    }\n}\n")
        }
    }

    fun testNothingToImplement() {
        for (code in listOf("struct P { <caret>x: u8 }", "trait <caret>T {}\nstruct P {}", "trait T { fn <caret>go(p: Self) }", "impl <caret>Zz for P {}", "trait T {}\nimpl <caret>T for P {}", "trait <caret>", "impl <caret>", "trait T { fn go(p: Self) }\nimpl <caret>T for P", "trait T { fn go(p: Self) }\nimpl <caret>T for P {")) {
            myFixture.configureByText("b.blood", code)
            assertEquals(code, emptyList<String>(), myFixture.availableIntentions.map { it.text }.filter { it.startsWith("Implement") })
        }
    }
}
