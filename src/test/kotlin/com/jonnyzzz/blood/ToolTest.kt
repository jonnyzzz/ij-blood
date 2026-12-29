package com.jonnyzzz.blood

import com.intellij.execution.ExecutionException
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.run.SourceLinks
import com.jonnyzzz.blood.run.SourceRunConfiguration
import com.jonnyzzz.blood.run.SourceRunMarkers
import com.jonnyzzz.blood.tool.Diagnostic
import com.jonnyzzz.blood.tool.LibrarySources
import com.jonnyzzz.blood.tool.Toolchain
import java.nio.file.Files

/** What the plugin does with the `blood` command. `|` is where the user clicks. */
class ToolTest : BasePlatformTestCase() {
    private fun open(path: String, text: String): PsiElement {
        val file = myFixture.addFileToProject(path, text.replace("|", ""))
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        return file.findElementAt(text.indexOf('|'))!!
    }

    private fun command(element: PsiElement): String? =
        (ConfigurationContext(element).configuration?.configuration as? SourceRunConfiguration)?.let { it.command + " in " + it.folder.removePrefix("/src").ifEmpty { "/" } }

    fun testInstalled() {
        val home = Files.createTempDirectory("home")
        fun put(path: String) = home.resolve(path).also { Files.createDirectories(it.parent); Files.createFile(it); it.toFile().setExecutable(true) }
        val local = home.resolve("local").toString()
        assertNull(Toolchain.installed("blood", home, local))
        val windows = put("local/Programs/Blood/bin/blood")
        assertEquals(windows, Toolchain.installed("blood", home, local))
        assertNull(Toolchain.installed("blood", home, null))
        assertEquals(put(".blood/bin/blood"), Toolchain.installed("blood", home, local))
    }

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

        // All tests of the file, at its namespace
        val space = open("p/src/b.blood", "namespace p.|b\ntest \"x\" { }\n")
        assertEquals("blood test src/b.blood in /p", command(space))
        assertNotNull(SourceRunMarkers().getInfo(space))
        assertNull(SourceRunMarkers().getInfo(open("p/src/c.blood", "namespace p.|c\nfn f() {}\n")))
    }

    fun testNothingToRun() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        assertNull(command(open("p/a.blood", "namespace p\nfn |other() {}\nfn A.main() {}\n")))
        assertNull(command(open("p/b.blood", "namespace p\nfn A.|main() {}\n")))
        // Without a package, `blood` runs nothing
        assertNull(command(open("q/a.blood", "namespace q\nfn |main() {}\n")))
    }

    /** `blood` would take these for options. */
    fun testNamesLikeOptions() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        assertEquals("blood test ./-a.blood -k=-draft --exact in /p", command(open("p/-a.blood", "|test \"-draft\" { assert true }\n")))
    }

    /** What `blood` calls a test, which it is chosen by. */
    fun testNamesOfTests() {
        fun name(code: String) = PsiTreeUtil.findChildrenOfType(myFixture.configureByText("t.blood", "test $code { assert true }"), NamedElement::class.java).single().name
        assertEquals("Ab", name("\"\\u{+0041}b\""))
        assertEquals("xA", name("\"x\\x41\""))
        assertEquals("\$TITLE \${HOME} \$5", name("\"\$TITLE \${HOME} $$5\""))
        assertEquals("two \$HOME\n  lines", name("\"\"\"\n    two \$HOME\n      lines\n    \"\"\""))
    }

    fun testUntrustedProject() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        val run = ConfigurationContext(open("p/main.blood", "namespace p\nfn |main() {}\n")).configuration!!.configuration as SourceRunConfiguration
        run.command = "echo"
        TrustedProjects.setProjectTrusted(project, false)
        try {
            assertThrows(ExecutionException::class.java) { run.start() }
        } finally {
            TrustedProjects.setProjectTrusted(project, true)
        }
    }

    fun testLinks() {
        val folder = FileUtil.createTempDirectory("links", null).toPath()
        val file = Files.createDirectories(folder.resolve("sub")).resolve("a.blood")
        Files.writeString(file, "one\ntwo\nthree\n")
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file))
        val links = SourceLinks(project, folder.toString())
        val line = "in no.blood:1:1 at sub/a.blood:3:4, and $file:2\n"
        // The line is behind ten other characters
        val found = links.applyFilter(line, line.length + 10)!!.resultItems
        assertEquals(listOf("sub/a.blood:3:4", "$file:2"), found.map { line.substring(it.highlightStartOffset - 10, it.highlightEndOffset - 10) })
        // The `ee` of `three`, and the start of `two`
        assertEquals(listOf(11, 4), found.map { (it.hyperlinkInfo as OpenFileHyperlinkInfo).descriptor!!.offset })
        for (none in listOf("nothing\n", "a.blood\n", "sub/a.blood:x\n", "sub/a.blood:99999999999\n", ".blood:1\n")) assertNull(none, links.applyFilter(none, none.length))
    }

    /** To the compiler, an emoji is one column. */
    fun testLinkBehindEmoji() {
        val folder = FileUtil.createTempDirectory("links", null).toPath()
        val text = "// \uD83D\uDE00\nfn f() { \"\uD83D\uDE00\"; missing() }\n"
        val file = Files.writeString(folder.resolve("a.blood"), text)
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file))
        fun offset(place: String) = (SourceLinks(project, folder.toString()).applyFilter(place, place.length)!!.resultItems.single().hyperlinkInfo as OpenFileHyperlinkInfo).descriptor!!.offset
        assertEquals(text.indexOf("missing"), offset("a.blood:2:15"))
        // No column, and one behind the end of the line
        assertEquals(text.indexOf("fn"), offset("a.blood:2"))
        assertEquals(text.indexOf('\n'), offset("a.blood:1:99"))
    }

    // The compiler's errors

    fun testDiagnostics() {
        val output = """{"ok":false,"diagnostics":["[load] rejected unbound_name: zz (sub/more.blood) at sub/more.blood:3:27\n --> sub/more.blood:3:27\n  |",
            "[check] rejected type_mismatch: expected `u64`, found `str` (csv.oops) at pkg/csv/count.blood:503:20 (expr 0)\n   --> x", "no place", 5,
            "[check] rejected type_mismatch: found `()` (a.f) at expression 0 (in a b/c.blood:3:1)", "[check] unsupported construct: guard at expression 3: no (a.f) (in d.blood:4:5)", "x at expression 0 (in d.blood)"]}"""
        assertEquals(
            listOf(Diagnostic("unbound_name: zz", "sub/more.blood", 3, 27), Diagnostic("type_mismatch: expected `u64`, found `str`", "pkg/csv/count.blood", 503, 20),
                Diagnostic("type_mismatch: found `()`", "a b/c.blood", 3, 1), Diagnostic("[check] unsupported construct: guard at expression 3: no", "d.blood", 4, 5)),
            Diagnostic.parse(output),
        )
        for (broken in listOf("", "{", "[]", "null", "{\"diagnostics\": 1}", "error: no")) assertEmpty(Diagnostic.parse(broken))
    }

    fun testExtremeDiagnostics() {
        val start = System.nanoTime()
        fun parse(text: String) = Diagnostic.parse("{\"diagnostics\":[\"$text at a.blood:1:2\"]}")
        assertEmpty(Diagnostic.parse("[".repeat(200_000)))
        assertEmpty(Diagnostic.parse("{\"diagnostics\":" + "[".repeat(200_000) + "]".repeat(200_000) + "}"))
        assertEmpty(Diagnostic.parse("{\"diagnostics\":[null,{},[],true,\"\",\"x at a.blood:1:99999999999\"]}"))
        for (text in listOf("x".repeat(1_000_000), " at ".repeat(100_000), " (".repeat(100_000), "() at a:1:1".repeat(50_000))) {
            val found = parse("e: $text").single()
            assertEquals(1 to 2, found.line to found.column)
            assertTrue(found.message.length < 5000)
            assertEquals(3, Diagnostic.parse("{\"diagnostics\":[\"e: $text (in a.blood:3:4)\"]}").single().line)
        }
        val time = (System.nanoTime() - start) / 1_000_000
        assertTrue("$time ms", time < 5_000)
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
