package com.jonnyzzz.blood.tool

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.execution.process.ProcessOutput
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.run.Command
import com.jonnyzzz.blood.run.Launcher
import java.util.function.Function
import javax.swing.JComponent

/** Why `blood` checks nothing at all: a mistake in a `package.blood`, a dependency that isn't locked, or a version of Blood that isn't there. */
data class Refusal(val message: String, val path: String? = null, val line: Int = 0, val column: Int = 0) {
    companion object {
        private val PLACE = Regex("(.*(?:package|workspace)\\.blood): (\\d+):(\\d+): (.*)")
        val NO_BLOOD = Refusal("There is no blood in your PATH or in ~/.blood/bin")

        /** `null` if it has checked the code, whatever it says about that. */
        fun of(output: ProcessOutput): Refusal? {
            if (output.exitCode == 0) return null
            val message = try {
                val answer = JsonParser.parseString(output.stdout).takeIf { it.isJsonObject }?.asJsonObject
                if (answer == null) output.stderr.lineSequence().firstOrNull { it.startsWith("blood: ") }?.removePrefix("blood: ")
                else answer.get("message")?.takeIf { answer.get("error")?.asString == "workspace_refused" }?.asString
            } catch (_: JsonParseException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            }?.lineSequence()?.firstOrNull()?.take(500) ?: return null
            val place = PLACE.matchEntire(message) ?: return Refusal(message)
            val (path, line, column, text) = place.destructured
            return Refusal(text, path, line.toIntOrNull() ?: 0, column.toIntOrNull() ?: 0)
        }
    }
}

/** Says above the code why it has no errors of the compiler. */
class RefusalBanner : EditorNotificationProvider {
    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file.fileType !== BloodFileType) return null
        val checks = project.service<Checks>()
        val root = Toolchain.root(file) ?: return null
        val refusal = checks.refusal(root) ?: return null
        // It is underlined there
        val source = refusal.path?.let { if (it.endsWith("workspace.blood")) Toolchain.workspace(root)?.findChild("workspace.blood") else root.findChild("package.blood") }
        if (source == file) return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning).apply {
                text = "Blood doesn't check this code. ${if (source != null) "${source.name}:${refusal.line}: " else ""}${refusal.message}"
                fun run(line: String) = createActionLabel("Run $line") { Launcher.run(project, Command(line, line, root)) }
                val version = MISSING.find(refusal.message)?.groupValues?.get(1)
                when {
                    source != null -> createActionLabel("Open ${source.name}") { OpenFileDescriptor(project, source, refusal.line - 1, refusal.column - 1).navigate(true) }
                    version != null -> run("blood toolchain install $version")
                    refusal.message.startsWith("package.lock") -> run("blood pkg lock")
                }
                if (source == null) createActionLabel("Settings") { ShowSettingsUtil.getInstance().showSettingsDialog(project, BloodConfigurable::class.java) }
                createActionLabel("Check again") { checks.settingsChanged() }
            }
        }
    }

    private companion object {
        val MISSING = Regex("toolchain (\\d+\\.\\d+\\.\\d+) is not installed")
    }
}
