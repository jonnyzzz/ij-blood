package com.jonnyzzz.blood

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.codeInsight.navigation.actions.GotoImplementationAction
import com.intellij.codeInsight.navigation.CtrlMouseHandler2
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.RelatedProviders

/** From the usages of a service to what provides it. */
class ProvidersTest : BasePlatformTestCase() {
    private val app = """
        namespace app

        pub service Users default Users.Live {
            fn find(id: u64) -> str
            fn count() -> u64 { 0 }
        }

        service Log { fn say(text: str) }

        pub layer Users.Live: Users { fn find(id: u64) -> str { "a" } }
        pub layer Users.Empty: Users { }
        layer Both(size: u64): Users, app.Log needs { Clock } { fn find(id: u64) -> str { "b" } fn say(text: str) { } }
        bundle Host = { Users.Live }
        bundle Outer = { Host }
    """.trimIndent()

    private fun items(code: String): List<String> {
        myFixture.addFileToProject("app.blood", app)
        myFixture.configureByText("use.blood", code)
        return at()
    }

    private fun at(): List<String> {
        val leaf = myFixture.file.findElementAt(myFixture.caretOffset) ?: myFixture.file.lastChild
        return RelatedProviders().getItems(leaf).map { "${it.group}|${it.customName}|${it.customContainerName}" }
    }

    private val sites = """
        namespace app.use

        pub fn first(id: u64) -> str needs { app.Users } { app.Users.find(id) }
        fn main() { provide { app.Users.Live, app.Both(1) } { first(1) } }
        test "one" { provide { app.Users = app.Users.Empty } { first(1) } }
        test "two" { provide { app.Outer } { first(1) } }
        test "other" { provide { app.Other.Live } { first(1) } }
        fn free() { let provide = 1 }
    """.trimIndent()

    private val expected = listOf(
        "Layers of Users|Users.Live|app.blood:10", "Layers of Users|Users.Empty|app.blood:11", "Layers of Users|Both|app.blood:12",
        "Bundles with Users|Host|app.blood:13", "Bundles with Users|Outer|app.blood:14",
        "Places that provide Users|main: provide { app.Users.Live, app.Both(1) }|use.blood:4",
        "Places that provide Users|test \"one\": provide { app.Users = app.Users.Empty }|use.blood:5",
        "Places that provide Users|test \"two\": provide { app.Outer }|use.blood:6",
    )

    fun testFromCallOfService() = assertEquals(expected.sorted(), items(sites.replace("{ app.Users.find", "{ app.Us<caret>ers.find")).sorted())
    fun testFromFunctionOfService() = assertEquals(expected.sorted(), items(sites.replace("Users.find(", "Users.fi<caret>nd(")).sorted())
    fun testFromNeeds() = assertEquals(expected.sorted(), items(sites.replace("needs {", "ne<caret>eds {")).sorted())
    fun testBehindName() = assertEquals(expected.sorted(), items(sites.replace("needs { app.Users }", "needs { app.Users<caret> }")).sorted())

    /** The IDE's list keeps each of them, though none has an element for it, and leads there. */
    fun testList() {
        items(sites.replace("needs {", "ne<caret>eds {"))
        val found = RelatedProviders().getItems(myFixture.file.findElementAt(myFixture.caretOffset)!!)
        assertEquals(expected.size, LinkedHashSet(found).size)
        assertTrue(found.all { it.element == null })
        val popup = com.intellij.codeInsight.navigation.getRelatedItemsPopup(found, "Providers")
        com.intellij.openapi.util.Disposer.dispose(popup)
        found.single { it.customName!!.startsWith("test \"two\"") }.navigate()
        assertEquals(5, com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedTextEditor!!.caretModel.logicalPosition.line)
    }

    fun testFromLayer() = assertEquals(
        listOf("Places that provide Users.Empty|test \"one\": provide { app.Users = app.Users.Empty }|use.blood:5"),
        items(sites.replace("= app.Users.Empty", "= app.Users.Em<caret>pty")),
    )

    fun testNothingElsewhere() {
        assertEmpty(items(sites.replace("fn free", "fn fr<caret>ee")))
        for (broken in listOf("fn f() needs {<caret>", "fn f() { provide { <caret>", "layer <caret>", "bundle A = { <caret>", "service S<caret>")) {
            myFixture.configureByText("broken.blood", broken)
            at()
        }
    }

    /** As `std.sys.Host` is written. */
    fun testLayerOfLayers() {
        myFixture.configureByText("h.blood", "namespace h\nservice S { fn f() }\nlayer L: S { fn f() { } }\npub layer Host = { L }\nbundle More = { Host }\nfn g() needs { <caret>S } { }\ntest \"t\" { provide { Host } { g() } }")
        assertEquals(listOf("Layers of S|L|h.blood:3", "Bundles with S|Host|h.blood:4", "Bundles with S|More|h.blood:5", "Places that provide S|test \"t\": provide { Host }|h.blood:7"), at())
    }

    /** The IDE shows each target only once, so it has to say all that it is for. */
    fun testSeveralServices() {
        myFixture.configureByText("m.blood", "namespace m\nservice A { fn a() }\nservice B { fn b() }\nlayer Both: A, B { fn a() { } fn b() { } }\nlayer OnlyB: B { fn b() { } }\nfn g() ne<caret>eds { A, B } { }\ntest \"t\" { provide { Both } { g() } }\ntest \"u\" { provide { A, OnlyB } { g() } }")
        assertEquals(
            listOf("Layers of A, B|Both|m.blood:4", "Layers of B|OnlyB|m.blood:5", "Places that provide A, B|test \"t\": provide { Both }|m.blood:7", "Places that provide A, B|test \"u\": provide { A, OnlyB }|m.blood:8"), at(),
        )
    }

    /** `A = Both` gives nothing for `B`. */
    fun testLayerForOneOfItsServices() {
        val code = "namespace m\nservice A { fn a() }\nservice B { fn b() }\nlayer Both: A, B { fn a() { } fn b() { } }\nlayer OnlyB: B { fn b() { } }\nfn g() needs { %s } { }\ntest \"t\" { provide { A = m.Both } { } }\ntest \"u\" { provide { A = Both, B = OnlyB } { } }\ntest \"v\" { provide { Both } { } }"
        fun sites() = at().filter { it.startsWith("Places") }.map { it.substringAfter('"').substringBefore('"') }
        myFixture.configureByText("m.blood", code.format("<caret>A"))
        assertEquals(listOf("t", "u", "v"), sites())
        myFixture.configureByText("m.blood", code.format("<caret>B"))
        assertEquals(listOf("u", "v"), sites())
    }

    fun testNamespaceWithCapitalLetter() {
        myFixture.configureByText("s.blood", "namespace app.Sub\nservice S { fn f() }\nlayer L: S { fn f() { } }\nfn g() needs { <caret>S } { }\ntest \"t\" { provide { L } { g() } }")
        assertEquals(listOf("Layers of S|L|s.blood:3", "Places that provide S|test \"t\": provide { L }|s.blood:5"), at())
    }

    fun testFunctionOutsideOfService() {
        myFixture.configureByText("o.blood", "namespace o\nservice S { fn f() }\nlayer L: S { fn f() { } }\npub fn S.twice() needs { S } { S.f() }\nfn g() needs { S } { S.twi<caret>ce() }")
        assertEquals(listOf("Layers of S|L|o.blood:3"), at())
    }

    fun testLayersThatStandForEachOther() {
        myFixture.configureByText("loop.blood", "namespace l\nservice S { fn f() }\nlayer L: S { fn f() { } }\nbundle A = { B, L }\nbundle B = { A }\nfn g() needs { <caret>S } { }")
        assertEquals(listOf("L", "A", "B"), at().map { it.split('|')[1] })
    }

    fun testIcons() {
        myFixture.addFileToProject("app.blood", app)
        myFixture.configureByText("use.blood", sites + "\nservice Mine { fn f() }\nfn unknown() needs { Nowhere } { }\n")
        myFixture.doHighlighting()
        val markers: List<LineMarkerInfo<*>> = DaemonCodeAnalyzerImpl.getLineMarkers(myFixture.editor.document, project)
        assertEquals(listOf("Go to what provides Users", "Go to what provides Mine"), markers.sortedBy { it.startOffset }.mapNotNull { it.lineMarkerTooltip }.filter { "provides" in it })
    }

    fun testManyPlaces() {
        myFixture.addFileToProject("app.blood", app)
        for (file in 0 until 30) myFixture.addFileToProject("many/m$file.blood", "namespace many.m$file\n" + (0 until 100).joinToString("\n") { "test \"t$it\" { provide { app.Users.Live } { } }" })
        // Has the same last name, and none of them may be read for the other
        for (file in 0 until 30) myFixture.addFileToProject("others/o$file.blood", "namespace others.o$file\nservice Net { fn f() }\nlayer Net.Live: Net { fn f() { } }\n" + (0 until 100).joinToString("\n") { "test \"t$it\" { provide { Net.Live } { } }" })
        myFixture.configureByText("use.blood", sites.replace("ne" + "eds {", "ne<caret>eds {"))
        val start = System.nanoTime()
        val found = at().filter { "places" in it }
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 10_000_000_000)
        assertEquals(200, found.size)
        assertTrue(found.all { it.startsWith("Some of the places that provide Users|") })
        // The nearest come first
        assertTrue(found.first(), found.first().endsWith("use.blood:4"))
    }
}
