package com.jonnyzzz.blood.tool

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessOutput
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.EnvironmentUtil
import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** The `blood` command of the user. The plugin downloads none. */
object Toolchain {
    /** The one from the settings, or else from the `PATH`, or else where Blood's installer puts it. */
    fun find(): Path? {
        val set = BloodSettings.instance.state.command.orEmpty()
        if (set.isNotBlank()) return try {
            Path.of(set).takeIf(Files::isExecutable)
        } catch (_: InvalidPathException) {
            null
        }
        val name = if (SystemInfo.isWindows) "blood.exe" else "blood"
        val folders = EnvironmentUtil.getValue("PATH").orEmpty().split(File.pathSeparatorChar).filter { it.isNotBlank() }
        for (folder in folders) try {
            Path.of(folder, name).takeIf { Files.isRegularFile(it) && Files.isExecutable(it) }?.let { return it }
        } catch (_: InvalidPathException) {
            // Something else is in the `PATH`
        }
        return installed(name, Path.of(System.getProperty("user.home")), System.getenv("LOCALAPPDATA").takeIf { SystemInfo.isWindows })
    }

    /** Blood has an installer for Windows with a folder of its own. */
    fun installed(name: String, home: Path, localData: String?): Path? =
        listOfNotNull(home.resolve(".blood"), localData?.takeIf { it.isNotBlank() }?.let { Path.of(it, "Programs", "Blood") })
            .map { it.resolve("bin").resolve(name) }.firstOrNull(Files::isExecutable)

    /** The folder of the package with [file], where `blood` keeps its data. */
    fun root(file: VirtualFile): VirtualFile? =
        generateSequence(if (file.isDirectory) file else file.parent) { it.parent }.firstOrNull { it.findChild("package.blood") != null }

    /** The folder of the workspace that [root] is in, if there is one. Blood's errors have paths from there. */
    fun workspace(root: VirtualFile): VirtualFile? = generateSequence(root) { it.parent }.firstOrNull { it.findChild("workspace.blood") != null }

    /** The path of [file] from [root], which can't be taken for an option. */
    fun argument(file: VirtualFile, root: VirtualFile): String? = VfsUtilCore.getRelativePath(file, root)?.let { if (it.startsWith("-")) "./$it" else it }

    /** Like [run], and stops `blood` if the coroutine is canceled. */
    suspend fun runCancellable(command: Path, folder: Path, arguments: List<String>, timeout: Int): ProcessOutput = coroutineScope {
        val indicator = EmptyProgressIndicator()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                indicator.cancel()
            }
        }
        val output = run(command, folder, arguments, timeout, indicator)
        ensureActive()
        watcher.cancel()
        output
    }

    /** Runs it without the download of another version, which a package may ask for: only a command of the user may do that. */
    fun run(command: Path, folder: Path, arguments: List<String>, timeout: Int, indicator: ProgressIndicator? = null): ProcessOutput {
        val line = GeneralCommandLine(command.toString()).withParameters(arguments).withWorkingDirectory(folder).withCharset(Charsets.UTF_8)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE).withEnvironment("BLOOD_TOOLCHAIN_AUTO", "0")
        val handler = CapturingProcessHandler(line)
        return if (indicator == null) handler.runProcess(timeout, true) else handler.runProcessWithProgressIndicator(indicator, timeout, true)
    }
}
