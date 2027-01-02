package com.jonnyzzz.blood.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.tool.LibrarySources

/** What a debugger needs from Blood: a program to run, and where to stop when it traps. Knows no debugger. */
object Debugging {
    private const val MAX_ERROR = 1000

    /** What a program calls when it traps, as in one built by Blood 0.0.26. A trap that is missing here would only end it with the code 101. */
    val TRAPS: List<String> = listOf(
        "arena_out_of_memory", "assertion_failed", "bounds", "bounds_check", "buffer_copy_budget_exceeded", "callback_off_thread",
        "change_under_view", "deadlock", "division_by_zero", "double_free", "empty_read", "ensures_violation", "heap_budget_exceeded",
        "host_depth_limit", "host_memory_limit", "host_step_limit", "integer_overflow", "overflow_among", "requires_violation",
        "shift_out_of_bounds", "step_budget_exceeded", "use_after_free", "utf8_boundary",
    ).map { "__blood_trap_$it" }

    /** Each `blood run`, so that Debug can say why one can't be debugged. For Windows, Blood writes no lines of the source. */
    fun canDebug(profile: RunProfile, windows: Boolean = SystemInfo.isWindows): Boolean =
        !windows && profile is SourceRunConfiguration && Commands.isRun(profile.words())

    /** Leaves out the lines where the program can't stop, or would stop in another function. The IDE asks often and on any thread, so this reads no file. */
    fun canStopIn(file: VirtualFile, line: Int, windows: Boolean = SystemInfo.isWindows): Boolean {
        if (windows || file.fileType != BloodFileType || file.name == "package.blood" || file.name == "workspace.blood" || LibrarySources.isIn(file)) return false
        return runReadActionBlocking {
            val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return@runReadActionBlocking true
            if (line !in 0 until document.lineCount) return@runReadActionBlocking false
            val text = document.getText(TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))).trim()
            text.isNotEmpty() && !text.startsWith("//")
        }
    }

    /** Throws if the command can't be debugged, the project isn't trusted, or there is no `blood`. Starts nothing. */
    private fun check(configuration: SourceRunConfiguration) {
        Commands.toDebug(configuration.words())
        escaping { configuration.line() }
    }

    /** The program to start, in a folder of its own, which goes away when the IDE closes, or at once if this fails. */
    fun build(configuration: SourceRunConfiguration, indicator: ProgressIndicator): GeneralCommandLine {
        check(configuration)
        val words = configuration.words()
        val program = Commands.toDebug(words)
        // A folder, since macOS gets the lines in a second file next to the program
        val folder = FileUtil.createTempDirectory("blood-debug", null, true)
        try {
            val file = folder.resolve("program")
            compile(configuration, listOf(words[0], "build", "--dev", "--symbols") + listOfNotNull("--offline".takeIf { program.isOffline }, program.entry) + listOf("-o", file.path), indicator)
            // The debugger would say much less
            if (!file.isFile || !file.canExecute()) throw failure("Blood built no program to debug. Use Run to see what Blood says")
            val line = GeneralCommandLine(listOf(file.path) + program.arguments).withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            configuration.workingFolder.ifEmpty { null }?.let(line::withWorkDirectory)
            return line
        } catch (e: Throwable) {
            FileUtil.delete(folder)
            throw e
        }
    }

    private fun compile(configuration: SourceRunConfiguration, words: List<String>, indicator: ProgressIndicator) {
        val output = escaping { CapturingProcessHandler(configuration.line(words).withCharset(Charsets.UTF_8)) }.runProcessWithProgressIndicator(indicator)
        if (output.isCancelled) throw ProcessCanceledException()
        if (output.exitCode == 0) return
        val reason = output.stderr.ifBlank { output.stdout }.trim()
        throw failure(if (reason.isEmpty()) "Blood didn't build the program, and gave no reason. Use Run to see what Blood says" else "Blood didn't build the program:\n" + shorten(reason))
    }

    private fun shorten(text: String): String {
        if (text.length <= MAX_ERROR) return text
        val end = text.lastIndexOf('\n', MAX_ERROR).takeIf { it > 0 } ?: MAX_ERROR
        return text.take(end) + "\n… Use Run to see all of it"
    }

    /** The IDE shows the text as HTML. */
    fun failure(text: String): ExecutionException = ExecutionException(StringUtil.escapeXmlEntities(text).replace("\n", "<br>"))

    /** The same for the messages that Run has too. */
    private fun <T> escaping(action: () -> T): T = try {
        action()
    } catch (e: ExecutionException) {
        throw failure(e.message.orEmpty())
    }
}
