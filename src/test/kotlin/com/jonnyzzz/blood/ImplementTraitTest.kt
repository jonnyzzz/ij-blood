package com.jonnyzzz.blood

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.ImplementTrait
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement

class ImplementTraitTest : BasePlatformTestCase() {
    private fun implement(type: String, isNew: Boolean = false) {
        val trait = myFixture.file.children.filterIsInstance<NamedElement>().first { it.kind == Kind.TRAIT }
        ImplementTrait.implement(project, trait, ImplementTrait.types(trait).first { it.name == type }, isNew)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    fun testInThisFile() {
        myFixture.configureByText("a.blood", "namespace a\n\nstruct P { x: u8 }\n\ntrait <caret>T {\n    fn go(p: Self, by: u8 = 1) -> P from {} // Why\n    fn more(p: Self) -> u8 { 1 }\n    fn end(\n        mut p: Self,\n        // Of all\n        all: Vec<P>,\n    ) fails { E }\n}\n\nimpl T for u8 { fn go(p: Self, by: u8) -> P {} }\n\nfn f() {}\n")
        assertTrue(myFixture.availableIntentions.any { it.text == "Implement trait 'T'" })
        implement("P")
        myFixture.checkResult("namespace a\n\nstruct P { x: u8 }\n\ntrait T {\n    fn go(p: Self, by: u8 = 1) -> P from {} // Why\n    fn more(p: Self) -> u8 { 1 }\n    fn end(\n        mut p: Self,\n        // Of all\n        all: Vec<P>,\n    ) fails { E }\n}\n\nimpl T for u8 { fn go(p: Self, by: u8) -> P {} }\n\nimpl T for P {\n    fn go(p: Self, by: u8) -> P {\n        <caret>\n    }\n\n    fn end(mut p: Self, all: Vec<P>) fails { E } {\n\n    }\n}\n\nfn f() {}\n")
    }

    fun testInNewFile() {
        myFixture.addFileToProject("b.blood", "namespace a.b\nstruct HTTPLine<X: Eq, Y> { x: X }\n")
        myFixture.configureByText("a.blood", "namespace a\ntrait <caret>BigThing { fn go(p: Self) }\n")
        implement("HTTPLine", isNew = true)
        val made = myFixture.findFileInTempDir("big_thing_for_http_line.blood")
        assertEquals("namespace a\n\nimpl<X: Eq, Y> BigThing for b.HTTPLine<X, Y> {\n    fn go(p: Self) {\n        \n    }\n}\n", FileDocumentManager.getInstance().getDocument(made)!!.text)
    }

    /** One goes on typing between the braces, on a line of its own. */
    fun testWithoutFunctions() {
        myFixture.configureByText("a.blood", "struct P {}\ntrait <caret>T {}\n")
        implement("P")
        myFixture.checkResult("struct P {}\ntrait T {}\n\nimpl T for P {\n    <caret>\n}\n")
    }

    fun testTypeArguments() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("a.blood", "namespace a\nstruct P {}\ntrait <caret>Into<A> { fn go(p: Self, a: A) -> Vec<A> }\n")
        implement("P")
        myFixture.type("u8\t")
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        myFixture.type("[a]")
        myFixture.checkResult("namespace a\nstruct P {}\ntrait Into<A> { fn go(p: Self, a: A) -> Vec<A> }\n\nimpl Into<u8> for P {\n    fn go(p: Self, a: u8) -> Vec<u8> {\n        [a]\n    }\n}\n")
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
        for (code in listOf("struct <caret>P {}", "trait T { fn <caret>go(p: Self) }", "impl <caret>Zz for P {}", "trait T {}\nimpl <caret>T for P {}", "trait <caret>", "impl <caret>", "trait T { fn go(p: Self) }\nimpl <caret>T for P", "trait T { fn go(p: Self) }\nimpl <caret>T for P {")) {
            myFixture.configureByText("b.blood", code)
            assertEquals(code, emptyList<String>(), myFixture.availableIntentions.map { it.text }.filter { it.startsWith("Implement") })
        }
    }
}
