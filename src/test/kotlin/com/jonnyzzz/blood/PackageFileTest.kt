package com.jonnyzzz.blood

import com.intellij.execution.process.ProcessOutput
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.Catalog
import com.jonnyzzz.blood.run.Launcher
import com.jonnyzzz.blood.tool.Refusal

/** A `package.blood`, and what happens if Blood refuses it. The texts are those of Blood 0.0.26. */
class PackageFileTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        Catalog.instance.packages = Catalog.parse("""{"packages":[{"name":"yaml","summary":"parses YAML","caps":[]},{"name":"http","summary":"a server","caps":["Net","Fs"]}]}""")
    }

    override fun tearDown() {
        try {
            Catalog.instance.packages = emptyList()
        } finally {
            super.tearDown()
        }
    }

    private fun offered(code: String, name: String = "package.blood"): List<String> {
        myFixture.configureByText(name, code.replace("|", "<caret>"))
        myFixture.completeBasic()
        return myFixture.lookupElementStrings ?: listOf("inserted: " + StringBuilder(myFixture.editor.document.text).insert(myFixture.caretOffset, "|"))
    }

    fun testFields() {
        val all = offered("Package {\n    name: \"a\"\n    |\n    caps: []\n}")
        assertContainsElements(all, "entry", "deps", "grants")
        assertDoesntContain(all, "name", "caps", "members", "url")
        assertEquals(listOf("inserted: Package {\n    entry: \"|\"\n}"), offered("Package {\n    entr|\n}"))
        assertEquals(listOf("inserted: Package { test_deps: [|] }"), offered("Package { test_d| }"))
        assertSameElements(offered("Package { deps: [Dep { name: \"a\", | }] }"), "source", "caps", "allow_ffi", "allow_callbacks")
        assertSameElements(offered("Workspace { | }", "workspace.blood"), "members", "grants", "toolchain", "default")
        assertEquals(listOf("inserted: Package {\n    name: \"|\"\n}"), offered("Pack|"))
    }

    fun testValues() {
        assertSameElements(offered("Package { deps: [Dep { name: \"a\", source: | }] }"), ".Blood", ".Path", ".Git")
        assertSameElements(offered("Package { deps: [Dep { name: \"a\", source: .| }] }"), "Blood", "Path", "Git")
        val caps = offered("Package { caps: [.Fs, .|] }")
        assertContainsElements(caps, "Net", "Clock")
        assertDoesntContain(caps, "Fs", "Blood")
        assertSameElements(offered("Package { deps: [Dep { name: \"|\" }] }"), "yaml", "http")
        myFixture.addFileToProject("main.blood", "namespace app.tools\npub fn main() {}")
        assertEquals(listOf("inserted: Package { entry: \"app.tools.main|\" }"), offered("Package { entry: \"ap|\" }"))
        // No names from the code
        assertEmpty(offered("Package { name: | }"))
    }

    fun testDependencies() {
        assertSameElements(offered("Package { deps: [|] }"), "yaml", "http", "Dep")
        assertEquals(listOf("inserted: Package { deps: [Dep { name: \"http\", source: .Blood, caps: [.Net, .Fs] }|] }"), offered("Package { deps: [htt|] }"))
        assertSameElements(offered("Package { deps: [Dep { name: \"yaml\" } |] }"), "http", "Dep")
    }

    fun testCommands() {
        fun commands(name: String, code: String): Int {
            myFixture.configureByText(name, code)
            return Launcher.ofPackage(myFixture.file.findElementAt(0)!!).size
        }
        assertEquals(4, commands("package.blood", "Package { name: \"a\" }"))
        assertEquals(4, commands("workspace.blood", "Workspace { members: [] }"))
        assertEquals(0, commands("a.blood", "Package { name: \"a\" }"))
    }

    fun testRefusals() {
        fun of(stdout: String, stderr: String = "", code: Int = 1) = Refusal.of(ProcessOutput(stdout, stderr, code, false, false))
        assertEquals(Refusal("'Bood' is not a source", "/p/package.blood", 3, 40), of("""{"ok":false,"error":"workspace_refused","message":"/p/package.blood: 3:40: 'Bood' is not a source"}"""))
        assertEquals(Refusal("package.lock: `csv` exceeds its package.blood edge"), of("""{"ok":false,"error":"workspace_refused","message":"package.lock: `csv` exceeds its package.blood edge"}"""))
        assertEquals(Refusal("toolchain 0.0.27 is not installed; run `blood toolchain install 0.0.27`"), of("", "blood: toolchain 0.0.27 is not installed; run `blood toolchain install 0.0.27`\n", 2))
        // It has checked the code
        assertNull(of("""{"ok":false,"diagnostics":["[load] rejected unbound_name: a"]}"""))
        assertNull(of("""{"ok":true}""", code = 0))
        assertNull(of("no JSON"))
    }
}
