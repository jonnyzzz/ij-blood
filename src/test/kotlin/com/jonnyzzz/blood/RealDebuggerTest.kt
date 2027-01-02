// Adapted from Hexana's NativeDebugLiveTest.kt and NativeDebugTestCase.kt, https://github.com/JetBrains/hexana, and changed
// Hexana is by JetBrains, under the Apache License 2.0: see NOTICE.md
package com.jonnyzzz.blood

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.execution.util.ExecUtil
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.terminal.TerminalExecutionConsole
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.SimpleColoredText
import com.intellij.ui.SimpleTextAttributes
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.intellij.xdebugger.frame.XCompositeNode
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink
import com.intellij.xdebugger.frame.XExecutionStack
import com.intellij.xdebugger.frame.XFullValueEvaluator
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XSuspendContext
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.frame.XValueContainer
import com.intellij.xdebugger.frame.XValueNode
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.xdebugger.frame.presentation.XValuePresentation
import com.jonnyzzz.blood.run.Debugging
import com.jonnyzzz.blood.tool.Toolchain
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.Icon

/**
 * Whole debug sessions with Hexana and the `blood` and the lldb-dap of this computer. Without one of them, it fails.
 * `./gradlew testRealDebugger` runs it, and `check` doesn't.
 *
 * What is up to lldb-dap or Hexana doesn't fail here, but is printed in a line that begins with `Limit:`. The README has exactly the limits that occur.
 */
class RealDebuggerTest : DebugTestCase() {
    private val places = mutableListOf<Path>()
    private lateinit var place: Path
    private lateinit var main: VirtualFile

    override fun tearDown() {
        try {
            // The link is the last one
            for (path in places.reversed()) if (Files.isSymbolicLink(path)) Files.delete(path) else NioFiles.deleteRecursively(path)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** On a Mac, Apple's comes first, since the `PATH` may have only the proxy of a version manager. */
    private fun lldbDap(): Path? {
        val apple = listOf("/var/db/xcode_select_link/usr/bin", "/Applications/Xcode.app/Contents/Developer/usr/bin", "/Library/Developer/CommandLineTools/usr/bin")
        return apple.map { Path.of(it, "lldb-dap") }.firstOrNull { SystemInfo.isMac && Files.isExecutable(it) } ?: PathEnvironmentVariableUtil.findInPath("lldb-dap")?.toPath()
    }

    /** The `blood`. Whoever runs this wants to see real sessions, so it fails if something is missing. */
    private fun tools(): Path {
        assertFalse("Blood programs can't be debugged on Windows", SystemInfo.isWindows)
        val blood = Toolchain.find() ?: throw AssertionError("There is no blood on this computer")
        val lldb = lldbDap() ?: throw AssertionError("There is no lldb-dap on this computer")
        useLldbDap(lldb)
        val version = ExecUtil.execAndGetOutput(GeneralCommandLine(blood.toString(), "--version")).stdout.trim()
        assertTrue("no version: $version", version.startsWith("blood "))
        println("RealDebuggerTest ran with $version, Hexana ${PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.hexana"))?.version}, $blood and $lldb")
        return blood
    }

    /** A package in its real path, or opened through a symbolic link to it. */
    private fun program(text: String, isLinked: Boolean = false) {
        val folder = Files.createTempDirectory("debug-demo").toRealPath()
        places.add(folder)
        VfsRootAccess.allowRootAccess(testRootDisposable, folder.toString())
        Files.writeString(folder.resolve("package.blood"), "Package {\n    name: \"debug_demo\"\n    version: \"0.1.0\"\n    entry: \"debug_demo.main\"\n}\n")
        Files.writeString(folder.resolve("main.blood"), text)
        place = folder
        if (isLinked) {
            place = Files.createSymbolicLink(folder.resolveSibling("${folder.fileName}-link"), folder)
            places.add(place)
            VfsRootAccess.allowRootAccess(testRootDisposable, place.toString())
        }
        main = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(place.resolve("main.blood"))!!
        assertNotNull(FileDocumentManager.getInstance().getDocument(main))
    }

    @Suppress("UNCHECKED_CAST")
    private fun breakpoint(line: Int): XLineBreakpoint<XBreakpointProperties<*>> {
        val type = XBreakpointType.EXTENSION_POINT_NAME.extensionList.single { it.id == "HexanaNativeLineBreakpoint" } as XLineBreakpointType<XBreakpointProperties<*>>
        assertTrue("no breakpoint can be in line $line", type.canPutAt(main, line - 1, project))
        return runWriteAction { XDebuggerManager.getInstance(project).breakpointManager.addLineBreakpoint(type, main.url, line - 1, type.createBreakpointProperties(main, line - 1)) }
    }

    private fun removeBreakpoints() = runWriteAction {
        XDebuggerManager.getInstance(project).breakpointManager.run { allBreakpoints.filterIsInstance<XLineBreakpoint<*>>().forEach(::removeBreakpoint) }
    }

    /** A running session, as the debug tool window sees it. */
    private inner class Debugged(val session: XDebugSession) {
        private var seen: XSuspendContext? = null

        val isOver: Boolean get() = session.isStopped
        val isPaused: Boolean get() = session.isSuspended && session.suspendContext.let { it != null && it !== seen }

        /** Waits for a stop that hasn't been looked at yet, or for the end. Whether it stopped. */
        fun waitForPauseOrEnd(): Boolean {
            PlatformTestUtil.waitWithEventsDispatching({ "The session hangs. Its output: ${console()}" }, { isPaused || isOver }, LIMIT)
            if (isOver) return false
            seen = session.suspendContext
            return true
        }

        fun waitForPause(): Debugged = also { assertTrue("The program has ended. Its output: ${console()}", waitForPauseOrEnd()) }

        fun then(action: XDebugSession.() -> Unit): Debugged {
            session.action()
            return waitForPause()
        }

        /** What the user reads there: what lldb says, and what the program writes. */
        fun console(): String = (session.consoleView as TerminalExecutionConsole).let {
            it.flushImmediately()
            it.terminalWidget.text
        }

        fun waitForConsole(text: String) = PlatformTestUtil.waitWithEventsDispatching({ "No $text in: ${console()}" }, { text in console() }, LIMIT)

        fun waitForEnd() {
            PlatformTestUtil.waitWithEventsDispatching({ "The session doesn't end. It is ${if (isPaused) "stopped in ${frames().map(::name)}" else "running"}, with the output: ${console()}" }, { isOver }, LIMIT)
        }

        /** From a stop. A line may have more than one. */
        fun runToEnd() {
            var stops = 0
            do {
                assertTrue("It doesn't get on", stops++ <= 20)
                session.resume()
            } while (waitForPauseOrEnd())
        }

        /** In the console, where the user finds it. */
        fun waitForExitStatus(status: Int) {
            waitForEnd()
            waitForConsole("exited with status = $status ")
        }

        fun frames(): List<XStackFrame> {
            val found = CopyOnWriteArrayList<XStackFrame>()
            var isDone = false
            session.suspendContext!!.activeExecutionStack!!.computeStackFrames(0, object : XExecutionStack.XStackFrameContainer {
                override fun addStackFrames(stackFrames: List<XStackFrame>, last: Boolean) {
                    found += stackFrames
                    if (last) isDone = true
                }

                override fun errorOccurred(errorMessage: String) { isDone = true }
            })
            PlatformTestUtil.waitWithEventsDispatching("No frames", { isDone }, LIMIT)
            return found
        }

        fun top(): XStackFrame = frames().first()
    }

    private fun name(frame: XStackFrame): String = SimpleColoredText().also(frame::customizePresentation).toString()
    private fun line(frame: XStackFrame): Int? = frame.sourcePosition?.takeIf { it.file == main }?.let { it.line + 1 }

    private fun assertFrame(function: String, lines: Iterable<Int>, frame: XStackFrame) {
        assertTrue("${name(frame)} isn't $function", name(frame).startsWith(function))
        assertTrue("$function is in line ${line(frame)}, and not in $lines", line(frame) in lines)
    }

    /** What a node of the tree of variables has below it. */
    private fun children(of: XValueContainer): Pair<List<XNamedValue>, List<XValueContainer>> {
        val values = CopyOnWriteArrayList<XNamedValue>()
        val groups = CopyOnWriteArrayList<XValueContainer>()
        var isDone = false
        of.computeChildren(object : XCompositeNode {
            override fun addChildren(children: XValueChildrenList, last: Boolean) {
                for (i in 0 until children.size()) (children.getValue(i) as? XNamedValue)?.let { values += it }
                groups += children.topGroups + children.bottomGroups
                if (last) isDone = true
            }

            @Deprecated("Deprecated in the platform")
            override fun tooManyChildren(remaining: Int) { isDone = true }
            override fun setAlreadySorted(alreadySorted: Boolean) {}
            override fun setErrorMessage(errorMessage: String) { isDone = true }
            override fun setErrorMessage(errorMessage: String, link: XDebuggerTreeNodeHyperlink?) { isDone = true }
            override fun setMessage(message: String, icon: Icon?, attributes: SimpleTextAttributes, link: XDebuggerTreeNodeHyperlink?) {}
        })
        PlatformTestUtil.waitWithEventsDispatching("No variables", { isDone }, LIMIT)
        return values to groups
    }

    private fun variables(frame: XStackFrame, vararg names: String): Map<String, String> {
        val (direct, groups) = children(frame)
        // The first group has the local variables. Others have globals and registers
        val all = direct + groups.take(1).flatMap { children(it).first }
        return names.associateWith { name -> value(all.firstOrNull { it.name == name } ?: return@associateWith "missing, there is only ${all.map { it.name }}") }
    }

    private fun value(of: XNamedValue): String {
        var text: String? = null
        of.computePresentation(object : XValueNode {
            override fun setPresentation(icon: Icon?, type: String?, value: String, hasChildren: Boolean) { text = value }
            override fun setPresentation(icon: Icon?, presentation: XValuePresentation, hasChildren: Boolean) {
                val shown = StringBuilder()
                presentation.renderValue(object : XValuePresentation.XValueTextRenderer {
                    override fun renderValue(value: String) { shown.append(value) }
                    override fun renderValue(value: String, key: com.intellij.openapi.editor.colors.TextAttributesKey) { shown.append(value) }
                    override fun renderStringValue(value: String) { shown.append(value) }
                    override fun renderStringValue(value: String, additionalSpecialCharsToHighlight: String?, maxLength: Int) { shown.append(value) }
                    override fun renderNumericValue(value: String) { shown.append(value) }
                    override fun renderKeywordValue(value: String) { shown.append(value) }
                    override fun renderComment(comment: String) {}
                    override fun renderSpecialSymbol(symbol: String) { shown.append(symbol) }
                    override fun renderError(error: String) { shown.append(error) }
                })
                text = shown.toString()
            }

            override fun setFullValueEvaluator(fullValueEvaluator: XFullValueEvaluator) {}
        }, XValuePlace.TREE)
        PlatformTestUtil.waitWithEventsDispatching("No value of ${of.name}", { text != null }, LIMIT)
        return text!!
    }

    private fun debug(): Debugged {
        val start = start(configurationOf("blood run debug_demo.main", place.toString())).waitForEnd()
        return Debugged(start.session ?: throw AssertionError("It didn't start: ${start.text}"))
    }

    /** Runs [check] on a program with [breakpoints] in these lines, and leaves no session behind. */
    private fun session(text: String, vararg breakpoints: Int, isLinked: Boolean = false, check: (Debugged) -> Unit) {
        program(text, isLinked)
        breakpoints.forEach(::breakpoint)
        val debugged = debug()
        try {
            check(debugged)
        } finally {
            debugged.session.stop()
            PlatformTestUtil.waitWithEventsDispatching("Stop doesn't end the session", { XDebuggerManager.getInstance(project).debugSessions.isEmpty() }, LIMIT)
        }
    }

    fun testBreakpointAndSteps() {
        tools()
        session(GOOD, 15) { debugged ->
            debugged.waitForPause()
            assertFrame("debug_demo.main", listOf(15), debugged.top())
            assertEquals(mapOf("i" to "1", "sum" to "0"), variables(debugged.top(), "i", "sum"))
            for ((i, sum) in listOf("2" to "1", "3" to "3")) {
                debugged.then { resume() }
                assertFrame("debug_demo.main", listOf(15), debugged.top())
                assertEquals(mapOf("i" to i, "sum" to sum), variables(debugged.top(), "i", "sum"))
            }

            debugged.then { stepInto() }
            assertFrame("debug_demo.half", listOf(3, 4), debugged.top())
            assertFrame("debug_demo.main", listOf(15), debugged.frames()[1])
            debugged.then { stepOut() }
            assertFrame("debug_demo.main", listOf(15), debugged.top())
            debugged.then { stepOver(false) }
            assertFrame("debug_demo.main", listOf(14, 17), debugged.top())
            breakpoint(17)
            if (line(debugged.top()) != 17) debugged.then { resume() }
            assertFrame("debug_demo.main", listOf(17), debugged.top())
            assertEquals(mapOf("sum" to "6"), variables(debugged.top(), "sum"))

            removeBreakpoints()
            debugged.session.resume()
            debugged.waitForExitStatus(0)
            debugged.waitForConsole("sum=6")
        }
    }

    fun testTrap() {
        tools()
        session(TRAP) { debugged ->
            debugged.waitForPause()
            val frames = debugged.frames()
            val names = frames.map(::name)
            val trapped = frames.firstOrNull { name(it).startsWith("debug_demo.average") } ?: throw AssertionError("$names")
            assertTrue("$names", names.any { it.startsWith("__blood_trap_division_by_zero") })
            assertFrame("debug_demo.main", listOf(19), frames.first { name(it).startsWith("debug_demo.main") })
            println("Limit: assembly in place of the line at a trap: ${if (line(trapped) == 9) "no" else "yes"}")
            debugged.session.resume()
            debugged.waitForExitStatus(101)
        }
    }

    fun testTwoStopsInALine() {
        tools()
        // Each of them runs once
        val lines = listOf(9, 17, 19)
        session(GOOD, *lines.toIntArray()) { debugged ->
            val stops = mutableListOf<Int?>()
            while (debugged.waitForPauseOrEnd()) {
                stops += line(debugged.top())
                assertTrue("It doesn't get on: $stops", stops.size <= 20)
                debugged.session.resume()
            }
            debugged.waitForExitStatus(0)
            assertEquals("$stops", lines.toSet(), stops.toSet())
            println("Limit: two stops in a line: ${if (stops.size > lines.size) "yes, $stops" else "no"}")
        }
    }

    /** The debugged programs of this test only, since the developer may be debugging another. */
    private fun processes(): List<ProcessHandle> {
        val temporary = File(FileUtil.getTempDirectory()).name
        return ProcessHandle.allProcesses().filter { it.info().command().orElse("").let { path -> "/$temporary/blood-debug" in path && path.endsWith("/program") } }.toList()
    }

    /** As the system sees it. Z has ended. */
    private fun state(process: ProcessHandle): String = ExecUtil.execAndGetOutput(GeneralCommandLine("ps", "-o", "state=", "-p", "${process.pid()}")).stdout.trim()

    /** A program that has ended stays in the system's list as Z until somebody asks for its exit code, and `isAlive` is true for it. */
    private fun waitForEnd(process: ProcessHandle) =
        PlatformTestUtil.waitWithEventsDispatching({ "The program still runs, and is ${state(process)}" }, { !process.isAlive || state(process).startsWith("Z") }, LIMIT)

    /** Another crash than a trap, without any setting for it. */
    fun testOtherCrash() {
        tools()
        session(GOOD, 15) { debugged ->
            debugged.waitForPause()
            val process = processes().single()
            assertEquals(0, ExecUtil.execAndGetOutput(GeneralCommandLine("kill", "-SEGV", "${process.pid()}")).exitCode)
            // The breakpoint would stop it as well
            removeBreakpoints()
            debugged.then { resume() }
            assertTrue("no frames", debugged.frames().isNotEmpty())

            debugged.session.resume()
            println("Limit: Resume after a crash stops again: ${if (debugged.waitForPauseOrEnd()) "yes" else "no"}")
            debugged.session.stop()
            debugged.waitForEnd()
            waitForEnd(process)
        }
    }

    fun testSymbolicLink() {
        tools()
        session(GOOD, 17, isLinked = true) { debugged ->
            val isStopped = debugged.waitForPauseOrEnd()
            println("Limit: no breakpoint stops behind a symbolic link: ${if (isStopped) "no" else "yes"}")
            if (isStopped) debugged.runToEnd()
            debugged.waitForExitStatus(0)
        }
    }

    fun testInput() {
        tools()
        session(INPUT) { debugged ->
            val end = System.nanoTime() + 15_000_000_000
            PlatformTestUtil.waitWithEventsDispatching("It neither ends nor waits", { debugged.isOver || System.nanoTime() > end }, LIMIT)
            val isWaiting = !debugged.isOver
            println("Limit: a program that reads its input: ${if (isWaiting) "waits" else "reads the end of it at once"}")
            if (isWaiting) {
                val process = processes().single()
                debugged.session.stop()
                debugged.waitForEnd()
                waitForEnd(process)
            } else debugged.waitForConsole("read 0")
        }
    }

    /** All `__blood_trap_<name>` in [file], which may be big. */
    private fun traps(file: File): Set<String> {
        val start = "__blood_trap_"
        val found = sortedSetOf<String>()
        val name = StringBuilder()
        var matched = 0
        file.inputStream().buffered(1 shl 20).use { input ->
            while (true) {
                val next = input.read()
                val char = next.toChar()
                if (matched == start.length) {
                    if (next >= 0 && (char in 'a'..'z' || char in '0'..'9' || char == '_')) {
                        name.append(char)
                        continue
                    }
                    found += name.split(start).filter { it.isNotEmpty() }
                    name.clear()
                    matched = 0
                }
                if (next < 0) break
                // After `__blood_`, the next `_` may be the second one of a new start
                matched = when {
                    char == start[matched] -> matched + 1
                    char != '_' -> 0
                    matched >= 2 && start[matched - 1] == '_' -> 2
                    else -> 1
                }
            }
        }
        return found
    }

    /**
     * Counts the names again, in another way than the list was made. A new Blood that adds one makes this fail. See in the text around it in `blood` what it is:
     * a trap is declared `noreturn` and belongs in `TRAPS`, anything else in [NOT_TRAPS]. A name that only starts with a known one is unknown too.
     */
    fun testTrapNames() {
        val blood = tools()
        program(TRAP)
        val line = build(configurationOf("blood run debug_demo.main", place.toString()))
        val inProgram = try {
            traps(File(line.exePath))
        } finally {
            FileUtil.delete(File(line.exePath).parentFile)
        }
        val known = Debugging.TRAPS.map { it.removePrefix("__blood_trap_") }.toSet()
        assertTrue("$inProgram", "division_by_zero" in inProgram)
        assertEquals("a breakpoint there would stop programs that don't trap", emptySet<String>(), known intersect NOT_TRAPS)

        val found = inProgram + traps(blood.toRealPath().toFile())
        println("Traps: ${known.size} in the list, ${(found intersect known).size} found, only in the list: ${(known - found).sorted()}")
        assertEquals("neither in TRAPS nor in NOT_TRAPS", emptySet<String>(), found - known - NOT_TRAPS)
    }

    private companion object {
        /**
         * Other names of Blood 0.0.26 that start like a trap: a variable, the two functions that the traps themselves call,
         * and one that programs call all the time without a trap.
         */
        val NOT_TRAPS = setOf("code", "common", "common_lib", "guard_reset")

        /** Stops with a trap in line 9. */
        val TRAP = """
            namespace debug_demo

            pub fn half(n: u64) -> u64 {
                n / 2
            }

            /// Traps when `count` is 0.
            pub fn average(sum: u64, count: u64) -> u64 {
                sum / count
            }

            pub fn main() needs { std.sys.Stdio } fails { std.sys.IoError } {
                let sum = 0u64
                for i in 1..4u64 {
                    sum += half(i * 2)
                }
                std.sys.Stdio.write_out("sum=${'$'}sum\n")?
                let none = sum - 6
                std.sys.Stdio.write_out("${'$'}{average(sum, none)}\n")?
            }
        """.trimIndent() + "\n"

        /** Prints `sum=6` and `6`, and ends with 0. */
        val GOOD = TRAP.replace("sum - 6", "sum - 5")

        val INPUT = """
            namespace debug_demo

            pub fn main() needs { std.sys.Stdio } fails { std.sys.IoError } {
                let buf = std.bytes.Bytes.new()
                let n = std.sys.Stdio.read_in(mut buf)?
                std.sys.Stdio.write_out("read ${'$'}n\n")?
            }
        """.trimIndent() + "\n"
    }
}
