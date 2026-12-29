package com.jonnyzzz.blood.run

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.tool.Toolchain

/** Runs a command in the console, as the icons in the gutter do. */
object Launcher {
    fun run(project: Project, command: Command) {
        FileDocumentManager.getInstance().saveAllDocuments()
        val settings = RunManager.getInstance(project).createConfiguration(command.title, ConfigurationTypeUtil.findConfigurationType(SourceRunConfigurationType::class.java).configurationFactories.single())
        (settings.configuration as SourceRunConfiguration).let {
            it.command = command.line
            it.folder = command.folder.path
        }
        settings.isTemporary = true
        ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
    }

    /** For the word `Package` in a `package.blood`, and `Workspace` in a `workspace.blood`. */
    fun ofPackage(leaf: PsiElement): List<AnAction> {
        if (leaf.elementType !== BloodTokens.IDENTIFIER || leaf.text != "Package" && leaf.text != "Workspace" || leaf.parent.parent !is BloodFile) return emptyList()
        val file = leaf.containingFile.originalFile.virtualFile ?: return emptyList()
        if (file.name != "${leaf.text.lowercase()}.blood") return emptyList()
        val folder = if (leaf.text == "Package") Toolchain.root(file) else file.parent
        return listOf("blood check", "blood test", "blood pkg lock", "blood pkg update").map { line -> Run(Command(line, line, folder ?: return emptyList())) }
    }

    private class Run(private val command: Command) : AnAction("Run '${command.line}'", null, AllIcons.Actions.Execute), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
        override fun actionPerformed(event: AnActionEvent) {
            event.project?.let { run(it, command) }
        }
    }
}
