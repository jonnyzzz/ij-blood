package com.jonnyzzz.blood

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.jonnyzzz.blood.tool.BloodSettings
import com.jonnyzzz.blood.tool.Checks
import com.jonnyzzz.blood.tool.Mirror
import java.nio.file.Files
import java.nio.file.Path

/** The compiler's errors in the editor, with files on a real disk and a script in place of `blood`. */
class CheckTest : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    override fun setUp() {
        super.setUp()
        // A check may end while the test waits for the highlighting, and then has it run again, as in the IDE
        (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
        myFixture.addFileToProject("package.blood", "Package { name: \"p\" }")
        // The tests of saved files count the checks
        BloodSettings.instance.state.isCheckedWhileTyping = false
        BloodSettings.instance.state.isLinted = false
    }

    override fun tearDown() {
        try {
            BloodSettings.instance.state.command = null
            BloodSettings.instance.state.isCheckedWhileTyping = true
            BloodSettings.instance.state.isLinted = true
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun stub(script: String) {
        val command = Path.of(myFixture.tempDirPath, "blood-stub")
        Files.writeString(command, "#!/bin/sh\n$script\n")
        command.toFile().setExecutable(true)
        BloodSettings.instance.state.command = command.toString()
    }

    private fun open() {
        val file = myFixture.addFileToProject("sub/a.blood", "namespace p\nfn f() {\n    let half: u64 = \"a half\"\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
    }

    private fun shown() = myFixture.doHighlighting(HighlightSeverity.ERROR).map { "${it.text}: ${it.description}" }

    private fun waitFor(expected: List<String>) {
        val end = System.nanoTime() + 20_000_000_000
        while (shown() != expected && System.nanoTime() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        assertEquals(expected, shown())
    }

    private val mismatch = """[check] rejected type_mismatch: expected `u64`, found `str` (p.f) at sub/a.blood:3:21 (expr 1)\n  | let"""
    private val inOther = "[check] rejected type_mismatch: other (p.g) at sub/b.blood:1:1 (expr 1)"

    /** It gets the path from the package's folder, and finds an error while the file has `a half` in it. */
    private val compiler = """[ "$*" = "check --json --all-errors sub/a.blood" ] && grep -q 'a half' sub/a.blood && printf '%s' '{"diagnostics":["$mismatch","$inOther"]}'; exit 1"""
    private val error = "\"a half\": type_mismatch: expected `u64`, found `str`"

    fun testErrors() {
        if (SystemInfo.isWindows) return
        stub(compiler)
        open()
        waitFor(listOf(error))
        // It moves with the text, which isn't saved yet
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "// new\n\n") }
        assertEquals(listOf(error), shown())

        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("a half", "2")) }
        // The IDE has seen the text before it is saved
        shown()
        FileDocumentManager.getInstance().saveAllDocuments()
        waitFor(emptyList())

        WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("// new\n\n", "").replace("\"2\"", "\"a half\"")) }
        shown()
        FileDocumentManager.getInstance().saveAllDocuments()
        waitFor(listOf(error))
    }

    /** For a function with a comment, the compiler tells where the comment starts. */
    fun testErrorOfFunction() {
        if (SystemInfo.isWindows) return
        stub("""printf '%s' '{"diagnostics":["[check] rejected type_mismatch: no value (p.f) at expression 0 (in a.blood:2:1)","[check] rejected other: here (p.S) at a.blood:7:1"]}'; exit 1""")
        val file = myFixture.addFileToProject("a.blood", "namespace p\n/// One,\n/// two.\n@inline\npub fn f() -> u8 {}\n\n/// Three.\nstruct S {}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        waitFor(listOf("f: type_mismatch: no value", "S: other: here"))
    }

    private fun replace(old: String, new: String) = WriteCommandAction.runWriteCommandAction(project) {
        val document = myFixture.editor.document
        document.setText(document.text.replace(old, new))
    }

    /** The file on the disk stays as it is, and so does its folder. */
    fun testWhileTyping() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""pwd >> "$(dirname "$0")/folders"; grep -q 'a half' sub/a.blood && [ -e package.blood ] && printf '%s' '{"diagnostics":["$mismatch"]}'; exit 1""")
        open()
        waitFor(listOf(error))
        replace("\"a half\"", "2")
        waitFor(emptyList())
        assertTrue(FileDocumentManager.getInstance().isFileModified(myFixture.file.virtualFile))
        replace("= 2", "= \"a half\"")
        waitFor(listOf(error))
        assertTrue("a half" in Files.readString(Path.of(myFixture.tempDirPath, "sub/a.blood")))
        val folders = Files.readAllLines(Path.of(myFixture.tempDirPath, "folders")).toSet()
        assertEquals(2, folders.size)

        // The compiler isn't asked about unfinished code, and what it said before stays
        val before = Files.readAllLines(Path.of(myFixture.tempDirPath, "folders")).size
        replace("}", "")
        PlatformTestUtil.waitWithEventsDispatching("It didn't end", { !project.service<Checks>().isBusy }, 20)
        assertTrue(error in shown())
        assertEquals(before, Files.readAllLines(Path.of(myFixture.tempDirPath, "folders")).size)
    }

    private fun caret(before: String) = myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(before) + before.length)

    /** Red code under the hands of the one who writes it only distracts. */
    fun testLineThatIsBeingWritten() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""grep -q 'a half' sub/a.blood && printf '%s' '{"diagnostics":["$mismatch"]}'; exit 1""")
        open()
        waitFor(listOf(error))
        caret("a half\"")
        myFixture.type(" ")
        // As completion does
        val copy = FileDocumentManager.getInstance().getDocument(LightVirtualFile("a.blood", BloodFileType, "fn f() { }"))!!
        WriteCommandAction.runWriteCommandAction(project) { copy.insertString(0, " ") }
        assertEmpty(shown())
        waitFor(listOf(error))
        // On another line, it stays
        caret("namespace p\n")
        myFixture.type(" ")
        assertEquals(listOf(error), shown())

        // The same for what the parser finds
        caret("a half\" \n}\n")
        myFixture.type("\nfn ")
        assertEquals(listOf(error), shown())
        waitFor(listOf(error, " : Name expected"))
        myFixture.type("g")
        assertEquals(listOf(error), shown())
        caret("namespace p\n")
        assertEquals(listOf(error), shown().filter { "Name expected" !in it })
    }

    /** As Implement Trait leaves it. */
    fun testEmptyBody() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""grep -q '^    $' sub/b.blood && printf '%s' '{"diagnostics":["[check] rejected type_mismatch: expected `u64`, found `()` (p.g) at sub/b.blood:2:14"]}'; exit 1""")
        val file = myFixture.addFileToProject("sub/b.blood", "namespace p\nfn g() ->u64 {\n\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        caret("{\n")
        myFixture.type("    ")
        PlatformTestUtil.waitWithEventsDispatching("No check", { project.service<Checks>().problems(myFixture.file.virtualFile).isNotEmpty() }, 20)
        assertEmpty(shown())
        waitFor(listOf("{: type_mismatch: expected `u64`, found `()`"))
    }

    /** The body isn't empty any more, but the error is of the time when it was, and the list is open for longer than a pause lasts. */
    fun testChoosingInBody() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""printf '%s' '{"diagnostics":["[check] rejected type_mismatch: expected `u64`, found `()` (p.g) at sub/b.blood:4:14"]}'; exit 1""")
        val file = myFixture.addFileToProject("sub/b.blood", "namespace p\nfn one() -> u64 { 1 }\nfn once() -> u64 { 2 }\nfn g() ->u64 {\n    \n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        caret("->u64 {\n    ")
        myFixture.type("on")
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().size > 1)
        PlatformTestUtil.waitWithEventsDispatching("No check", { project.service<Checks>().problems(myFixture.file.virtualFile).isNotEmpty() }, 20)
        val end = System.nanoTime() + 2_500_000_000
        while (System.nanoTime() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEmpty(shown())
            Thread.sleep(20)
        }
        assertNotNull(myFixture.lookup)
        com.intellij.codeInsight.lookup.LookupManager.getInstance(project).hideActiveLookup()
        waitFor(listOf("{: type_mismatch: expected `u64`, found `()`"))
    }

    /** Reading what the parameters are takes longer than a pause between two words. The error comes in the end, or at once elsewhere. */
    fun testMissingArgument() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""printf '%s' '{"diagnostics":["[check] rejected argument_arity_mismatch: expected 2 arguments, got 1 (p.g) at sub/b.blood:4:5"]}'; exit 1""")
        val file = myFixture.addFileToProject("sub/b.blood", "namespace p\nfn two(a: u8, b: u8) {}\nfn g() {\n    two()\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        caret("    two(")
        myFixture.type("1, ")
        PlatformTestUtil.waitWithEventsDispatching("No check", { project.service<Checks>().problems(myFixture.file.virtualFile).isNotEmpty() }, 20)
        val end = System.nanoTime() + 2_500_000_000
        while (System.nanoTime() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEmpty(shown())
            Thread.sleep(20)
        }
        waitFor(listOf("two: argument_arity_mismatch: expected 2 arguments, got 1"))
    }

    /** The compiler tells the word `match`, and the arms are what is unfinished. */
    fun testArmsThatAreBeingWritten() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""grep -q '{}' sub/b.blood && printf '%s' '{"diagnostics":["[check] rejected type_mismatch: expected `str`, found `()` (p.g) at sub/b.blood:3:5"]}'; exit 1""")
        val file = myFixture.addFileToProject("sub/b.blood", "namespace p\nfn g(a: Option<u8>) -> str {\n    match a {\n        .None => {}\n        .Some(b) => {}\n    }\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        caret(".None => {}")
        myFixture.type(" ")
        PlatformTestUtil.waitWithEventsDispatching("No check", { project.service<Checks>().problems(myFixture.file.virtualFile).isNotEmpty() }, 20)
        assertEmpty(shown())
        waitFor(listOf("match: type_mismatch: expected `str`, found `()`"))
    }

    /** The compiler wants something behind a comment, which comes next. */
    fun testCommentOfWhatComesNext() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        stub("""tail -n 1 sub/a.blood | grep -q '//' && printf '%s' '{"diagnostics":["[load] rejected syntax_error: doc has no target at sub/a.blood:5:1"]}'; exit 1""")
        open()
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.textLength)
        myFixture.type("/// New")
        PlatformTestUtil.waitWithEventsDispatching("No check", { project.service<Checks>().problems(myFixture.file.virtualFile).isNotEmpty() }, 20)
        assertEmpty(shown())
        waitFor(listOf("/// New: syntax_error: doc has no target"))
        // It was about the text before that
        myFixture.type("\nfn g")
        assertEmpty(shown())
        myFixture.editor.caretModel.moveToOffset(0)
        assertEmpty(shown().filter { "doc has" in it })
    }

    /** In a workspace, Blood names files from its folder, also if it runs in that of a package. */
    fun testWorkspace() {
        if (SystemInfo.isWindows) return
        myFixture.addFileToProject("workspace.blood", "Workspace { members: [\"lib/*\"] }")
        myFixture.addFileToProject("lib/b/package.blood", "Package { name: \"b\" }")
        stub("""[ -e sub/a.blood ] && printf '%s' '{"diagnostics":["${mismatch.replace("sub/a", "lib/b/sub/a")}"]}'; exit 1""")
        val file = myFixture.addFileToProject("lib/b/sub/a.blood", "namespace b\nfn f() {\n    let half: u64 = \"a half\"\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        waitFor(listOf(error))
        BloodSettings.instance.state.isCheckedWhileTyping = true
        replace("namespace b", "\nnamespace b")
        PlatformTestUtil.waitWithEventsDispatching("It didn't end", { !project.service<Checks>().isBusy }, 20)
        // Line 3 is another one now
        waitFor(listOf("{: type_mismatch: expected `u64`, found `str`"))
    }

    fun testMirror() {
        val source = Files.createTempDirectory("source")
        val folder = Files.createTempDirectory("mirror")
        fun put(path: String, text: String) = source.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        put("package.blood", "p"); put("sub/a.blood", "a"); put("b.blood", "b"); put(".blood/store", "no"); put(".git/config", "no")
        val mirror = Mirror(source, folder)
        fun files() = Files.walk(mirror.target).use { all -> all.filter { Files.isRegularFile(it) }.map { mirror.target.relativize(it).toString().replace('\\', '/') + "=" + Files.readString(it) }.sorted().toList() }
        assertTrue(mirror.update(mapOf(Path.of("sub", "a.blood") to "typed")))
        assertEquals(listOf("b.blood=b", "package.blood=p", "sub/a.blood=typed"), files())
        // What was typed is dropped, one file is deleted, and one is changed
        Files.delete(source.resolve("b.blood")); put("package.blood", "longer")
        assertTrue(mirror.update(emptyMap()))
        assertEquals(listOf("package.blood=longer", "sub/a.blood=a"), files())
        assertFalse(Mirror(source, folder, maxFiles = 1).update(emptyMap()))
        assertFalse(Mirror(source, folder, maxBytes = 3).update(emptyMap()))
    }

    fun testBrokenCommand() {
        if (SystemInfo.isWindows) return
        stub("touch ran; echo 'this is no JSON'; exit 3")
        open()
        val ran = Path.of(myFixture.tempDirPath, "ran")
        PlatformTestUtil.waitWithEventsDispatching("It didn't run", { Files.exists(ran) }, 20)
        assertEmpty(shown())
    }

    private fun whileChecking(action: (Checks) -> Unit) {
        stub("echo check >> runs; while [ ! -e go ]; do sleep 0.05; done; $compiler")
        open()
        fun path(name: String) = Path.of(myFixture.tempDirPath, name)
        val checks = project.service<Checks>()
        try {
            PlatformTestUtil.waitWithEventsDispatching("It didn't run", { Files.exists(path("runs")) }, 20)
            action(checks)
        } finally {
            Files.writeString(path("go"), "")
        }
        PlatformTestUtil.waitWithEventsDispatching("It didn't end", { !checks.isBusy }, 20)
        assertEquals(listOf("check"), Files.readAllLines(path("runs")))
    }

    /** A check that ends after its file was closed has nowhere to show what it found. */
    fun testClosedFile() {
        if (SystemInfo.isWindows) return
        whileChecking { FileEditorManager.getInstance(project).closeFile(myFixture.file.virtualFile) }
        assertEmpty(project.service<Checks>().problems(myFixture.file.virtualFile))
    }

    /** A check of an old text would keep the new one waiting. */
    fun testStopsOldCheck() {
        if (SystemInfo.isWindows) return
        BloodSettings.instance.state.isCheckedWhileTyping = true
        val folder = myFixture.tempDirPath
        stub("grep -q old sub/a.blood || exit 0; echo $$ > '$folder/pid'; exec sleep 50")
        open()
        PlatformTestUtil.waitWithEventsDispatching("The first check didn't end", { !project.service<Checks>().isBusy }, 20)
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "// old\n") }
        shown()
        PlatformTestUtil.waitWithEventsDispatching("No check of the old text", { Files.exists(Path.of(folder, "pid")) && Files.readString(Path.of(folder, "pid")).isNotBlank() }, 20)
        val old = ProcessHandle.of(Files.readString(Path.of(folder, "pid")).trim().toLong()).get()
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.setText("namespace p\n") }
        shown()
        PlatformTestUtil.waitWithEventsDispatching("The old check still runs", { !old.isAlive && !project.service<Checks>().isBusy }, 10)
    }

    /** What one package lacks is no reason for another. */
    fun testRefusalOfOnePackage() {
        if (SystemInfo.isWindows) return
        stub("""case "${'$'}PWD" in */sub) exit 0;; esac; printf '%s' '{"ok":false,"error":"workspace_refused","message":"package.lock: it is old"}'; exit 1""")
        myFixture.addFileToProject("sub/package.blood", "Package { name: \"q\" }")
        val inner = myFixture.addFileToProject("sub/b.blood", "namespace q\n").virtualFile
        val outer = myFixture.addFileToProject("a.blood", "namespace p\n").virtualFile
        val checks = project.service<Checks>()
        for (file in listOf(outer, inner)) {
            myFixture.configureFromExistingVirtualFile(file)
            PlatformTestUtil.waitWithEventsDispatching("It isn't checked", { !checks.isBusy }, 20)
        }
        assertEquals("package.lock: it is old", checks.refusal(outer.parent)?.message)
        assertNull(checks.refusal(inner.parent))
    }

    fun testTurnedOffWhileWaiting() {
        if (SystemInfo.isWindows) return
        try {
            whileChecking { checks ->
                assertNotNull(checks.request(myFixture.file.virtualFile))
                BloodSettings.instance.state.isCheckedOnSave = false
                checks.settingsChanged()
            }
        } finally {
            BloodSettings.instance.state.isCheckedOnSave = true
        }
    }

    fun testTurnedOff() {
        if (SystemInfo.isWindows) return
        stub(compiler)
        open()
        waitFor(listOf(error))
        try {
            BloodSettings.instance.state.isCheckedOnSave = false
            project.service<Checks>().settingsChanged()
            waitFor(emptyList())
            BloodSettings.instance.state.isCheckedOnSave = true
            project.service<Checks>().settingsChanged()
            waitFor(listOf(error))
        } finally {
            BloodSettings.instance.state.isCheckedOnSave = true
        }
    }
}
