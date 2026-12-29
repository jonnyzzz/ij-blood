package com.jonnyzzz.blood

import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx
import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.CallHierarchyProvider
import com.jonnyzzz.blood.features.CallTree
import com.jonnyzzz.blood.psi.NamedElement

class CallHierarchyTest : BasePlatformTestCase() {
    private fun target(): NamedElement? {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.EDITOR, myFixture.editor).add(CommonDataKeys.PSI_FILE, myFixture.file).build()
        return CallHierarchyProvider().getTarget(context) as NamedElement?
    }

    /** The tree as text, with two spaces for each level. */
    private fun check(isCallers: Boolean, code: String, expected: String) {
        myFixture.configureByText("a.blood", code)
        val tree = CallTree(target()!!, isCallers, HierarchyBrowserBaseEx.SCOPE_PROJECT)
        val text = StringBuilder()
        fun add(node: HierarchyNodeDescriptor, depth: Int) {
            node.update()
            text.append("  ".repeat(depth)).append(node.highlightedText.text).append('\n')
            for (child in tree.getChildElements(node)) add(child as HierarchyNodeDescriptor, depth + 1)
        }
        add(tree.rootElement as HierarchyNodeDescriptor, 0)
        assertEquals(expected, text.toString())
    }

    private val calls = "namespace n\nfn low() {}\nfn mid() { low(); low() }\nfn top() { mid(); each([1], low) }\ntest \"it\" { top() }\n"

    fun testCallers() = check(true, calls.replace("fn low", "fn lo<caret>w"), "low  (n in a.blood)\n  mid  2 usages  (n in a.blood)\n    top  (n in a.blood)\n      it  (n in a.blood)\n  top  (n in a.blood)\n    it  (n in a.blood)\n")

    fun testCallees() = check(false, calls.replace("top() }", "to<caret>p() }"), "top  (n in a.blood)\n  mid  (n in a.blood)\n    low  2 usages  (n in a.blood)\n  low  (n in a.blood)\n")

    fun testRecursion() = check(true, "namespace n\nfn a<caret>() { b() }\nfn b() { a() }\n", "a  (n in a.blood)\n  b  (n in a.blood)\n    a  (n in a.blood)\n")

    /** A call through the trait may run each `impl`. */
    fun testTrait() {
        val code = "namespace n\ntrait T { fn go(a: Self) }\nstruct S {}\nimpl T for S { fn go(a: Self) { low() } }\nfn low() {}\nfn run<X: T>(x: X) { x.go() }\n"
        myFixture.configureByText("a.blood", code.replace("Self) {", "Self) {<caret>"))
        val tree = CallTree(target()!!, true, HierarchyBrowserBaseEx.SCOPE_PROJECT)
        assertEquals(listOf("run"), tree.getChildElements(tree.rootElement).map { ((it as HierarchyNodeDescriptor).psiElement as NamedElement).name })
    }

    fun testNoFunction() {
        for (code in listOf("<caret>", "namespace n\n<caret>\n", "namespace n\nstruct <caret>S { a: u8 }", "fn", "const A: u8 = <caret>1")) {
            myFixture.configureByText("a.blood", code)
            assertNull(code, target())
        }
    }
}
