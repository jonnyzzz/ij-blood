package com.jonnyzzz.blood

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.jonnyzzz.blood.tool.BloodSettings
import com.jonnyzzz.blood.tool.Checks
import java.nio.file.Files
import java.nio.file.Path

/** The compiler's errors in the editor, with files on a real disk and a script in place of `blood`. */
class CheckTest : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    override fun setUp() {
        super.setUp()
        // A check may end while the test waits for the highlighting, and then has it run again, as in the IDE
        (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
        myFixture.addFileToProject("package.blood", "Package { name: \"p\" }")
    }

    override fun tearDown() {
        try {
            BloodSettings.instance.state.command = null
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
