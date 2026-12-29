package com.jonnyzzz.blood

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.Spot
import com.jonnyzzz.blood.features.TypeHints
import com.jonnyzzz.blood.psi.NamedElement

/** Types in gray, templates, and words that aren't finished. */
class TypingHelpTest : BasePlatformTestCase() {
    private val library = "namespace shop\nenum Way { Up, To { n: u64 } }\nstruct Line { price: u64 }\nfn lines() -> [Line] {}\nfn way() -> Way { .Up }\nfn pair() -> (u64, str) {}\n"

    override fun setUp() {
        super.setUp()
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
    }

    private fun hints(code: String): List<String> {
        myFixture.configureByText("a.blood", library + "fn f(a: u64) {\n$code\n}")
        return PsiTreeUtil.findChildrenOfType(myFixture.file, NamedElement::class.java).mapNotNull { variable -> TypeHints.hint(variable)?.let { "${variable.name}: $it" } }
    }

    fun testTypes() {
        assertEquals(listOf("w: Way"), hints("let w = way()"))
        assertEquals(listOf("b: u64"), hints("let b = a"))
        assertEquals(listOf("all: [Line]", "line: Line"), hints("let all = lines()\nfor line in lines() {}"))
        assertEquals(listOf("x: u64", "y: str"), hints("let (x, y) = pair()"))
        // The code says it, or nobody knows
        assertEmpty(hints("let w: Way = way()\nlet l = Line { price: 1 }\nlet s = \"a\"\nlet t = true\nlet u = Way.Up\nlet v = nothing()\nlet n = 1"))
    }

    private fun expanded(code: String): String {
        myFixture.configureByText("a.blood", library + "fn f(a: u64, list: [Line]) {\n    ${code.replace("|", "<caret>")}\n}")
        myFixture.type('\t')
        TemplateManagerImpl.getTemplateState(myFixture.editor)?.let { while (!it.isFinished) it.nextTab() }
        val at = myFixture.caretOffset
        return StringBuilder(myFixture.editor.document.text).insert(at, "|").toString().substringAfter("list: [Line]) {\n    ").substringBeforeLast("\n}")
    }

    fun testPostfix() {
        assertEquals("let name = a + 1|", expanded("a + 1.let|"))
        assertEquals("for item in list {\n        |\n    }", expanded("list.for|"))
        assertEquals("if a > 1 {\n        |\n    }", expanded("a > 1.if|"))
        assertEquals("match way() {\n        .Up => {|},\n        .To { n } => {},\n    }", expanded("way().match|"))
        assertEquals("let b = try way()|", expanded("let b = way().try|"))
        assertEquals("return a|", expanded("a.return|"))
        assertEquals("let b = !a|", expanded("let b = a.not|"))
        // Only a statement can become one
        assertTrue(expanded("let b = a.for|").startsWith("let b = a.for"))
    }

    fun testLive() {
        assertEquals("for item in list {\n        |\n    }", expanded("iter|"))
        myFixture.configureByText("b.blood", "namespace b\n\nmain<caret>")
        myFixture.type('\t')
        assertEquals("namespace b\n\npub fn main() {\n    \n}", myFixture.editor.document.text)
    }

    /** The compiler's error about them would only distract. */
    fun testUnfinishedWords() {
        fun isUnfinished(code: String): Boolean {
            myFixture.configureByText("a.blood", "namespace a\n${code.replace("|", "<caret>")}")
            return Spot.isUnfinished(myFixture.file.findElementAt(myFixture.caretOffset - 1)!!)
        }
        for (code in listOf("fn f() -> u64 ne|", "fn f() -> u64 ne| { 1 }", "fn f() -> u64 needs { A } fa|", "stru|", "fn f() {}\npu|")) assertTrue(code, isUnfinished(code))
        for (code in listOf("fn f() -> u64 xe|", "fn f() -> u64 fails { A } ne|", "blah|", "fn f() { ne| }")) assertFalse(code, isUnfinished(code))
    }
}
