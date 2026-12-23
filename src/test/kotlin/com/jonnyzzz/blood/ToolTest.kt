package com.jonnyzzz.blood

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.run.SourceLinks
import com.jonnyzzz.blood.run.SourceRunConfiguration
import com.jonnyzzz.blood.run.SourceRunMarkers
import com.jonnyzzz.blood.tool.Diagnostic
import com.jonnyzzz.blood.tool.LibrarySources

/** What the plugin does with the `blood` command. `|` is where the user clicks. */
class ToolTest : BasePlatformTestCase() {
    private fun open(path: String, text: String): PsiElement {
        val file = myFixture.addFileToProject(path, text.replace("|", ""))
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        return file.findElementAt(text.indexOf('|'))!!
    }

    private fun command(element: PsiElement): String? =
        (ConfigurationContext(element).configuration?.configuration as? SourceRunConfiguration)?.let { it.command + " in " + it.folder.removePrefix("/src").ifEmpty { "/" } }

    fun testRun() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        val main = open("p/main.blood", "namespace p\npub fn |main() {}\nfn other() {}\n")
        assertEquals("blood run p.main in /p", command(main))
        assertNotNull(SourceRunMarkers().getInfo(main))

        val test = open("p/src/a.blood", "namespace p.a\n|test \"it's \$\$5 \\\"fine\\\"\" { assert true }\n")
        assertEquals("blood test src/a.blood -k \"it's \$5 \\\"fine\\\"\" --exact in /p", command(test))
        assertNotNull(SourceRunMarkers().getInfo(test))
        // The menu is there in all of the test, and the icon only once
        val inside = myFixture.file.findElementAt(myFixture.file.text.indexOf("true"))!!
        assertEquals(command(test), command(inside))
        assertNull(SourceRunMarkers().getInfo(inside))
        assertEquals("blood test src/a.blood in /p", command(myFixture.file))
    }

    fun testNothingToRun() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        assertNull(command(open("p/a.blood", "namespace p\nfn |other() {}\nfn A.main() {}\n")))
        assertNull(command(open("p/b.blood", "namespace p\nfn A.|main() {}\n")))
        // Without a package, `blood` runs nothing
        assertNull(command(open("q/a.blood", "namespace q\nfn |main() {}\n")))
    }

    fun testLinks() {
        myFixture.addFileToProject("p/sub/a.blood", "")
        val links = SourceLinks(project, "/src/p")
        // Tests have their files in memory, where the links don't look
        assertNull(links.applyFilter("at sub/a.blood:3:4\n", 20))
        assertNull(links.applyFilter("nothing\n", 8))
    }

    // The compiler's errors

    fun testDiagnostics() {
        val output = """{"ok":false,"diagnostics":["[load] rejected unbound_name: zz (sub/more.blood) at sub/more.blood:3:27\n --> sub/more.blood:3:27\n  |",
            "[check] rejected type_mismatch: expected `u64`, found `str` (csv.oops) at pkg/csv/count.blood:503:20 (expr 0)\n   --> x", "no place", 5]}"""
        assertEquals(
            listOf(Diagnostic("unbound_name: zz", "sub/more.blood", 3, 27), Diagnostic("type_mismatch: expected `u64`, found `str`", "pkg/csv/count.blood", 503, 20)), Diagnostic.parse(output),
        )
        for (broken in listOf("", "{", "[]", "null", "{\"diagnostics\": 1}", "error: no")) assertEmpty(Diagnostic.parse(broken))
    }

    /** The compiler counts characters, of which some are two in the editor. */
    fun testPlaces() {
        myFixture.configureByText("a.blood", "\nfn c() { \"é😀 \${zz}\" }\n")
        val document = myFixture.editor.document
        fun word(line: Int, column: Int) = Diagnostic("", "", line, column).range(document)?.let { document.getText(it) }
        assertEquals("zz", word(2, 16))
        assertEquals("\"é😀 \${zz}\"", word(2, 10))
        assertEquals("fn", word(2, 1))
        assertEquals("}", word(2, 500))
        assertEquals(TextRange(0, 0), Diagnostic("", "", 1, 1).range(document))
        assertNull(word(100, 1))
        assertNull(word(0, 0))
    }

    fun testLibrarySources() {
        assertEquals(
            "// The plugin put this file together from what `blood show` prints.\n\nnamespace std;\n\nfn a() {}\n\nfn b() {}\n\nnamespace std.c;\n\nfn d() {}\n",
            LibrarySources.join(listOf("namespace std;\nfn a() {}", "namespace std;\nfn b() {}", "namespace std.c;\nfn d() {}\n")),
        )
    }
}
