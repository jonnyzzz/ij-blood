// In part adapted from Hexana's NativeDebugRunnerTest.kt, https://github.com/JetBrains/hexana, and changed
// Hexana is by JetBrains, under the Apache License 2.0: see NOTICE.md
package com.jonnyzzz.blood

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ProgramRunner
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManagerListener
import com.intellij.openapi.progress.Task
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.jonnyzzz.blood.hexana.HexanaDebug
import com.jonnyzzz.blood.run.Commands
import com.jonnyzzz.blood.run.Debugging
import com.jonnyzzz.blood.tool.LibrarySources
import org.jetbrains.hexana.debugger.api.NativeDebugTarget
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** What Debug does before there is a session, with Hexana and with a script in place of `blood`. */
class DebugTest : DebugTestCase() {
    // Which commands

    fun testToDebug() {
        fun read(command: String) = try {
            Commands.toDebug(command.split(' ')).let { it.entry to it.arguments }
        } catch (_: ExecutionException) {
            null
        }
        assertEquals(null to emptyList<String>(), read("blood run"))
        assertEquals("p.main" to emptyList<String>(), read("blood run p.main"))
        assertEquals("p.main" to listOf("--release", "a.blood"), read("blood run --dev --symbols p.main -- --release a.blood"))
        assertEquals("p.main" to listOf("a", "--", "b"), read("blood run p.main -- a -- b"))
        assertEquals(null to listOf("1"), read("/opt/blood/bin/blood run -- 1"))
        assertEquals("p.main" to emptyList<String>(), read("C:\\Blood\\blood.exe run p.main"))
        // Blood takes it before and after the entry. Behind the `--` it is the program's
        for ((command, isOffline) in listOf("blood run --offline p.main" to true, "blood run p.main --offline" to true, "blood run --dev --offline" to true,
            "blood run p.main" to false, "blood run p.main -- --offline" to false)) assertEquals(command, isOffline, Commands.toDebug(command.split(' ')).isOffline)
        for (other in listOf("blood", "blood check", "blood test", "blood build p.main", "blood run --release p.main", "blood run p.main --release",
            "blood run --target wasm32 p.main", "blood run main.blood", "blood run p.main q.main", "echo run")) assertNull(other, read(other))
    }

    fun testOneDebugRunner() {
        fun runners(command: String) = configurationOf(command, folder).let { run -> ProgramRunner.PROGRAM_RUNNER_EP.extensionList.filter { it.canRun(DefaultDebugExecutor.EXECUTOR_ID, run) }.map { it.runnerId } }
        for (command in listOf("blood run", "blood run p.main", "blood run --release p.main", "/opt/blood/bin/blood run p.main -- 1")) assertEquals(command, if (SystemInfo.isWindows) emptyList() else listOf(RUNNER), runners(command))
        for (command in listOf("", "blood", "blood test", "blood check", "blood pkg add x", "echo run")) assertEquals(command, emptyList<String>(), runners(command))
    }

    fun testNothingOnWindows() {
        val run = configurationOf("blood run p.main", folder)
        assertTrue(Debugging.canDebug(run, windows = false))
        assertFalse(Debugging.canDebug(run, windows = true))
        val file = open("a.blood", "fn f() {}\n")
        assertTrue(Debugging.canStopIn(file, 0, windows = false))
        assertFalse(Debugging.canStopIn(file, 0, windows = true))
    }

    fun testRunStaysAsBefore() {
        val run = configurationOf("blood run p.main", folder)
        val debugger = ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, run)
        if (!SystemInfo.isWindows) assertNotNull("no runner for Debug, so this would prove nothing", debugger)
        // It is the one that a command without Debug has
        val runner = ProgramRunner.getRunner(DefaultRunExecutor.EXECUTOR_ID, run)
        assertNotNull(runner)
        assertSame(ProgramRunner.getRunner(DefaultRunExecutor.EXECUTOR_ID, configurationOf("blood check", folder)), runner)
        assertNotSame(debugger, runner)
    }

    // What is refused

    fun testSaysWhyARunCannotBeDebugged() {
        if (SystemInfo.isWindows) return
        for ((words, text) in listOf(
            "--release p.main" to "blood run can't be debugged with --release. Remove it from the run configuration",
            "--target x" to "blood run can't be debugged with --target. Remove it from the run configuration",
            "main.blood" to "main.blood can't be debugged as a file. Use the name of its main function, such as demo.main",
            "a.main b.main" to "Only one entry can be debugged, and the command has a.main and b.main",
        )) assertEquals(text, refused(configuration(BUILDS, "run $words")).text)
        assertEquals("Only blood run can be debugged", plain(failure { build(configuration(BUILDS, "test")) }.message!!))
        assertFalse("blood was started", isStarted)
    }

    private fun failure(action: () -> Unit): ExecutionException = try {
        action()
        null
    } catch (e: ExecutionException) {
        e
    } ?: throw AssertionError("It wasn't refused")

    private fun debugFolders(): Set<String> = Path.of(FileUtil.getTempDirectory()).toFile().list().orEmpty().filter { it.startsWith("blood-debug") }.toSet()

    fun testUntrustedProject() {
        if (SystemInfo.isWindows) return
        val before = debugFolders()
        val run = configuration(BUILDS)
        TrustedProjects.setProjectTrusted(project, false)
        try {
            assertFalse("still trusted, so this would prove nothing", TrustedProjects.isProjectTrusted(project))
            // The words are Hexana's
            val text = refused(run).text
            assertTrue("$text", text != null && "trust" in text.lowercase())
            // Not only Hexana asks
            assertEquals("This project isn't trusted. Trust it to run its code", plain(failure { build(run) }.message!!))
        } finally {
            TrustedProjects.setProjectTrusted(project, true)
        }
        assertFalse("blood was started", isStarted)
        assertEquals("a folder is left", before, debugFolders())
    }

    fun testMissingLldbDap() {
        if (SystemInfo.isWindows) return
        val run = configuration(BUILDS)
        val missing = Path.of(folder, "no-lldb-dap")
        useLldbDap(missing)
        val text = refused(run).text
        assertTrue("$text", text != null && "$missing" in text)
        assertFalse("blood was started", isStarted)
    }

    // The build

    fun testBuildsForTheDebugger() {
        if (SystemInfo.isWindows) return
        val line = build(configuration(BUILDS))
        try {
            assertEquals("build --dev --symbols p.main -o ${line.exePath}", asked())
            assertEquals("program", Path.of(line.exePath).fileName.toString())
            assertEquals(listOf("one", "two"), line.parametersList.list)
            assertEquals(Path.of(folder), line.workingDirectory)
            assertEquals(GeneralCommandLine.ParentEnvironmentType.CONSOLE, line.parentEnvironmentType)
        } finally {
            NioFiles.deleteRecursively(buildFolder())
        }
        // The one that the package names
        val other = build(configuration(BUILDS, "run"))
        NioFiles.deleteRecursively(buildFolder())
        assertEquals("build --dev --symbols -o ${other.exePath}", asked())
        assertEmpty(other.parametersList.list)
        // Without the network
        val offline = build(configuration(BUILDS, "run p.main --offline -- one"))
        NioFiles.deleteRecursively(buildFolder())
        assertEquals("build --dev --symbols --offline p.main -o ${offline.exePath}", asked())
        assertEquals(listOf("one"), offline.parametersList.list)
    }

    fun testTarget() {
        if (SystemInfo.isWindows) return
        val environment = environment(configuration(BUILDS))
        val target = inBackground { HexanaDebug().prepareTarget(environment) } as NativeDebugTarget.LocalProgram
        NioFiles.deleteRecursively(buildFolder())
        assertEquals(buildFolder().resolve("program").toString(), target.commandLine.exePath)
        assertEquals(listOf("one", "two"), target.commandLine.parametersList.list)
        // As in a program built by Blood 0.0.26
        val traps = target.stopAtFunctions.toList()
        assertEquals(Debugging.TRAPS, traps)
        assertEquals(23, traps.toSet().size)
        for (name in listOf("assertion_failed", "bounds", "division_by_zero", "integer_overflow", "utf8_boundary")) assertTrue(name, "__blood_trap_$name" in traps)
    }

    fun testBuildsWhatTheEditorShows() {
        if (SystemInfo.isWindows) return
        val file = open("main.blood", "namespace p\n")
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("namespace p\nfn new() {}\n") }
        assertTrue("saved already, so this would prove nothing", FileDocumentManager.getInstance().isDocumentUnsaved(document))
        refused(configuration("cp main.blood seen; exit 1"))
        assertEquals("namespace p\nfn new() {}\n", Files.readString(Path.of(folder, "seen")))
    }

    fun testFailedBuild() {
        if (SystemInfo.isWindows) return
        val start = refused(configuration("echo 'found Option<u8> & more' >&2; echo ' --> main.blood:1:1' >&2; echo other; exit 1"))
        // As it is, since the IDE takes it for HTML
        assertEquals("Blood didn&#39;t build the program:<br>found Option&lt;u8&gt; &amp; more<br> --&gt; main.blood:1:1", start.cause!!.message)
        assertFalse("the folder is still there", Files.exists(buildFolder()))
        // Without a word on stderr
        assertEquals("Blood didn't build the program:\nother", refused(configuration("echo other; exit 1")).text)
    }

    fun testFailedBuildWithoutText() {
        if (SystemInfo.isWindows) return
        // Also nothing but blank lines
        for (then in listOf("exit 1", "echo; echo >&2; exit 1")) {
            assertEquals(then, "Blood didn't build the program, and gave no reason. Use Run to see what Blood says", refused(configuration(then)).text)
            assertFalse("the folder is still there", Files.exists(buildFolder()))
        }
    }

    fun testLongCompilerText() {
        if (SystemInfo.isWindows) return
        val lines = (1..100).map { "line $it ".padEnd(48, 'x') }
        Files.write(Path.of(folder, "text"), lines)
        // The 21st would end behind the 1,000 characters
        val expected = listOf("Blood didn't build the program:") + lines.take(20) + "… Use Run to see all of it"
        assertEquals(expected.joinToString("\n"), refused(configuration("cat text >&2; exit 1")).text)
        // Nothing but one long line
        Files.writeString(Path.of(folder, "text"), "y".repeat(3000))
        assertEquals("Blood didn't build the program:\n${"y".repeat(1000)}\n… Use Run to see all of it", refused(configuration("cat text >&2; exit 1")).text)
        // It just fits
        Files.writeString(Path.of(folder, "text"), "z".repeat(1000))
        assertEquals("Blood didn't build the program:\n${"z".repeat(1000)}", refused(configuration("cat text >&2; exit 1")).text)
        assertFalse("the folder is still there", Files.exists(buildFolder()))
    }

    fun testNoProgram() {
        if (SystemInfo.isWindows) return
        val text = "Blood built no program to debug. Use Run to see what Blood says"
        assertEquals(text, refused(configuration("exit 0")).text)
        assertFalse("the folder is still there", Files.exists(buildFolder()))
        assertEquals("not executable", text, refused(configuration("for word; do file=\$word; done; echo x > \"\$file\"")).text)
        assertFalse("the folder is still there", Files.exists(buildFolder()))
    }

    fun testCanceledBuild() {
        if (SystemInfo.isWindows) return
        // It runs until something stops it. `exec` keeps the process ID
        val run = configuration("echo \$\$ > pid.tmp; mv pid.tmp pid; exec sleep 600")
        // The IDE may have others at the same time, which are not for this test to cancel
        val progresses = CopyOnWriteArrayList<ProgressIndicator>()
        ApplicationManager.getApplication().messageBus.connect(testRootDisposable).subscribe(ProgressManagerListener.TOPIC, object : ProgressManagerListener {
            override fun beforeTaskStart(task: Task, indicator: ProgressIndicator) {
                if (task.project == project && run.name in task.title) progresses += indicator
            }
        })
        collectingErrors {
            val start = start(run)
            val pid = Path.of(folder, "pid")
            PlatformTestUtil.waitWithEventsDispatching("The build didn't start", { Files.exists(pid) }, LIMIT)
            val process = ProcessHandle.of(Files.readString(pid).trim().toLong()).orElseThrow()
            try {
                assertTrue(process.isAlive)
                progresses.single().cancel()
                start.waitForEnd()
                assertTrue(start.isRefused)
                assertTrue("${start.cause}", start.cause == null || start.cause is ProcessCanceledException)
                process.onExit().get(LIMIT.toLong(), TimeUnit.SECONDS)
                PlatformTestUtil.waitWithEventsDispatching("the folder is still there", { !Files.exists(buildFolder()) }, LIMIT)
            } finally {
                process.destroyForcibly()
            }
        }
        assertEmpty(shown)
        assertEmpty(XDebuggerManager.getInstance(project).debugSessions)
    }

    // Breakpoints

    /** With its document loaded, as in an editor. */
    private fun open(path: String, text: String): VirtualFile =
        myFixture.addFileToProject(path, text).virtualFile.also { assertNotNull(FileDocumentManager.getInstance().getDocument(it)) }

    fun testBreakpoints() {
        val type = XBreakpointType.EXTENSION_POINT_NAME.extensionList.single { it.id == "HexanaNativeLineBreakpoint" } as XLineBreakpointType<*>
        val text = "namespace a\n\n  // no\n/// no\nfn f() {\n   \t\n    g() // yes\n}\n"
        fun lines(file: VirtualFile) = (0..7).filter { type.canPutAt(file, it, project) }
        assertEquals(if (SystemInfo.isWindows) emptyList() else listOf(0, 4, 6, 7), lines(open("a.blood", text)))
        for (other in listOf("package.blood", "workspace.blood", "sub/package.blood", "a.txt")) assertEquals(other, emptyList<Int>(), lines(open(other, text)))

        // The plugin has put these together, and their lines aren't those that the debugger knows
        val old = PathManager.getSystemDir().resolve("blood-library").resolve("0.0.1-test-1")
        // The sandbox is in the repository, which may be outside of the home folder
        VfsRootAccess.allowRootAccess(testRootDisposable, PathManager.getSystemDir().toString())
        try {
            val file = Files.writeString(Files.createDirectories(old.resolve("std")).resolve("a.blood"), text)
            val source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
            assertNotNull(FileDocumentManager.getInstance().getDocument(source))
            assertTrue(LibrarySources.isIn(source))
            assertEquals(emptyList<Int>(), lines(source))
        } finally {
            NioFiles.deleteRecursively(old)
        }
        // Only the name is similar
        val similar = open("blood-library/std/a.blood", text)
        assertFalse(LibrarySources.isIn(similar))
        if (!SystemInfo.isWindows) assertTrue(type.canPutAt(similar, 4, project))
    }
}
