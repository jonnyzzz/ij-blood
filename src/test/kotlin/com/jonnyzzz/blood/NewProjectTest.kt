package com.jonnyzzz.blood

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.NewProject
import com.jonnyzzz.blood.tool.BloodSettings
import java.nio.file.Files
import java.nio.file.Path

/** With a script in place of `blood`, which says how it was called. */
class NewProjectTest : BasePlatformTestCase() {
    private lateinit var folder: Path

    override fun setUp() {
        super.setUp()
        folder = FileUtil.createTempDirectory("new", null).toPath()
    }

    override fun tearDown() {
        try {
            BloodSettings.instance.state.command = null
            FileUtil.delete(folder.toFile())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun stub(script: String) {
        val command = folder.resolve("blood-stub")
        Files.writeString(command, "#!/bin/sh\n$script\n")
        command.toFile().setExecutable(true)
        BloodSettings.instance.state.command = command.toString()
    }

    fun testNames() {
        assertEquals("my_app", NewProject.packageName("My App"))
        assertEquals("_2048", NewProject.packageName("2048"))
        assertEquals("app", NewProject.packageName("Привет"))
        assertEquals("a_b_c", NewProject.packageName("-a.b--c-"))
    }

    fun testCreate() {
        if (SystemInfo.isWindows) return
        stub("echo \"\$*\" > package.blood; echo new > .gitignore; mkdir src; echo x > src/x.blood")
        val target = Files.createDirectories(folder.resolve("My App/.idea")).parent
        Files.writeString(target.resolve(".gitignore"), "mine")
        assertNull(NewProject.create(target, NewProject.Sort.LIBRARY))
        assertEquals("new . --name my_app --lib\n", Files.readString(target.resolve("package.blood")))
        assertEquals("mine", Files.readString(target.resolve(".gitignore")))
        assertTrue(Files.exists(target.resolve("src/x.blood")))
        assertNull(NewProject.create(folder.resolve("ws/deep"), NewProject.Sort.WORKSPACE))
        assertEquals("new . --workspace\n", Files.readString(folder.resolve("ws/deep/package.blood")))
    }

    /** An editor that opens under the lock for writing leaves the IDE locked, with all processors busy. */
    fun testFileOpensWithoutLock() {
        if (SystemInfo.isWindows) return
        stub("echo x > main.blood")
        val locked = ArrayList<Boolean>()
        project.messageBus.connect(testRootDisposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
                if (file.name == "main.blood") locked.add(ApplicationManager.getApplication().isWriteAccessAllowed)
            }
        })
        NewProject.fill(project, folder.resolve("app"), NewProject.Sort.PROGRAM)
        PlatformTestUtil.waitWithEventsDispatching("The file didn't open", { locked.isNotEmpty() }, 20)
        assertEquals(listOf(false), locked)
        FileEditorManager.getInstance(project).run { openFiles.forEach(::closeFile) }
    }

    fun testProblems() {
        if (SystemInfo.isWindows) return
        stub("echo 'error: no' >&2; exit 2")
        assertEquals("error: no", NewProject.create(folder.resolve("a"), NewProject.Sort.PROGRAM))
        assertFalse(Files.exists(folder.resolve("a")))
        BloodSettings.instance.state.command = folder.resolve("none").toString()
        assertEquals(NewProject.NO_BLOOD, NewProject.create(folder.resolve("a"), NewProject.Sort.PROGRAM))
    }
}
