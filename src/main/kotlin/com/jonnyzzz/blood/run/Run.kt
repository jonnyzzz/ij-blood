// Adapted from the run configurations in https://github.com/ptmt/rattle-intellij-plugin
// Copyright (c) 2026 Dima Loktev, under the MIT License: see NOTICE.md
package com.jonnyzzz.blood.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.execution.lineMarker.ExecutorAction
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Ref
import javax.swing.Icon
import com.intellij.util.IconUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.ui.components.JBTextField
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.FormBuilder
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodIcons
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.tool.Checks
import com.jonnyzzz.blood.tool.Toolchain
import com.jonnyzzz.blood.tool.offsetAt
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.JComponent

class SourceRunConfigurationType : ConfigurationTypeBase("com.jonnyzzz.blood.run", "Blood", "Runs a test or a program", BloodIcons.BLOOD) {
    init {
        addFactory(object : ConfigurationFactory(this) {
            override fun getId(): String = "com.jonnyzzz.blood.run"
            override fun createTemplateConfiguration(project: Project): RunConfiguration = SourceRunConfiguration(project, this)
            override fun getOptionsClass(): Class<SourceRunOptions> = SourceRunOptions::class.java
        })
    }
}

class SourceRunOptions : RunConfigurationOptions() {
    var command by string("")
    var folder by string("")
}

/** A command as one would type it, and the folder to run it in. */
class SourceRunConfiguration(project: Project, factory: ConfigurationFactory) : RunConfigurationBase<SourceRunOptions>(project, factory, "Blood") {
    public override fun getOptions(): SourceRunOptions = super.getOptions() as SourceRunOptions

    var command: String
        get() = options.command.orEmpty()
        set(value) { options.command = value }

    var folder: String
        get() = options.folder.orEmpty()
        set(value) { options.folder = value }

    override fun checkConfiguration() {
        if (command.isBlank()) throw RuntimeConfigurationError("The command is empty")
    }

    fun words(): List<String> = ParametersListUtil.parse(command)

    fun line(words: List<String> = words()): GeneralCommandLine {
        // What it runs, and the compiler that a package may ask for, are up to the project
        if (!TrustedProjects.isProjectTrusted(project)) throw ExecutionException("This project isn't trusted. Trust it to run its code")
        if (words.isEmpty()) throw ExecutionException("The command is empty")
        // The installer leaves the `PATH` to the user
        val program = if (words[0] == "blood") Toolchain.find()?.toString() ?: throw ExecutionException("There is no blood in your PATH or in ~/.blood/bin. Install it, or set its path in Settings | Languages & Frameworks | Blood") else words[0]
        val line = GeneralCommandLine(listOf(program) + words.drop(1)).withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        workingFolder.ifEmpty { null }?.let(line::withWorkDirectory)
        return line
    }

    val workingFolder: String get() = folder.ifBlank { project.basePath.orEmpty() }

    fun start(): ProcessHandler = ColoredProcessHandler(line()).also { handler ->
        ProcessTerminatedListener.attach(handler)
        // These decide whether the code can be checked at all
        if (words().getOrNull(1).let { it == "pkg" || it == "toolchain" }) handler.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                LocalFileSystem.getInstance().refreshAndFindFileByPath(workingFolder)?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
                ApplicationManager.getApplication().invokeLater { if (!project.isDisposed) project.service<Checks>().settingsChanged() }
            }
        })
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState {
        val words = words()
        if (Commands.isForTree(words)) TestRuns.instance?.let { return it.state(this, words) }
        return object : CommandLineState(environment) {
            init {
                addConsoleFilters(SourceLinks(project, workingFolder))
            }

            override fun startProcess(): ProcessHandler = start()
        }
    }

    override fun getConfigurationEditor(): SettingsEditor<SourceRunConfiguration> = object : SettingsEditor<SourceRunConfiguration>() {
        private val command = JBTextField()
        private val folder = JBTextField()

        override fun createEditor(): JComponent = FormBuilder.createFormBuilder().addLabeledComponent("Command:", command).addLabeledComponent("Folder:", folder).panel

        override fun resetEditorFrom(from: SourceRunConfiguration) {
            command.text = from.command
            folder.text = from.folder
        }

        override fun applyEditorTo(to: SourceRunConfiguration) {
            to.command = command.text.trim()
            to.folder = folder.text.trim()
        }
    }
}

class SourceRunProducer : LazyRunConfigurationProducer<SourceRunConfiguration>() {
    override fun getConfigurationFactory(): ConfigurationFactory =
        ConfigurationTypeUtil.findConfigurationType(SourceRunConfigurationType::class.java).configurationFactories.single()

    override fun setupConfigurationFromContext(configuration: SourceRunConfiguration, context: ConfigurationContext, sourceElement: Ref<PsiElement>): Boolean {
        val command = command(context) ?: return false
        configuration.name = command.title
        configuration.command = command.line
        configuration.folder = command.folder.path
        return true
    }

    override fun isConfigurationFromContext(configuration: SourceRunConfiguration, context: ConfigurationContext): Boolean =
        command(context)?.let { it.line == configuration.command && it.folder.path == configuration.folder } ?: false

    private fun command(context: ConfigurationContext): Command? = context.psiLocation?.takeIf { it.containingFile is BloodFile }?.let(Commands::around)
}

class SourceRunMarkers : RunLineMarkerContributor() {
    companion object {
        /** The icon of a test that passed, in gray. */
        val CACHED: Icon = IconUtil.desaturate(AllIcons.RunConfigurations.TestState.Green2)
    }

    override fun getInfo(element: PsiElement): Info? {
        Launcher.ofPackage(element).takeIf { it.isNotEmpty() }?.let { actions -> return Info(AllIcons.RunConfigurations.TestState.Run, actions.toTypedArray()) { "Run blood for this package" } }
        val command = Commands.at(element) ?: return null
        val item = element.parent as NamedElement
        val icon = when (item.kind) {
            Kind.TEST -> {
                val url = TestUrls.test(command.folder.path, item.path)
                val known = getTestStateIcon(url, element.project, false)
                if (known === AllIcons.RunConfigurations.TestState.Green2 && url in element.project.service<CachedTests>()) return Info(CACHED, ExecutorAction.getActions(0)) { "Passed before, and taken from Blood's cache\n${command.line}" }
                known
            }
            Kind.NAMESPACE -> getTestStateIcon(TestUrls.namespace(command.folder.path, item.path), element.project, true)
            // The last entry hides itself where Debug is, or can't be
            else -> return Info(AllIcons.RunConfigurations.TestState.Run, ExecutorAction.getActions(0) + ActionManager.getInstance().getAction("com.jonnyzzz.blood.SetUpDebugging")) { command.line }
        }
        return Info(icon, ExecutorAction.getActions(0)) { command.line }
    }
}

/** Finds the compiler's column only when the link is followed, since that needs the text of the file. */
private class SourceLink(project: Project, source: VirtualFile, row: Int, column: Int) : OpenFileHyperlinkInfo(project, source, row, column) {
    override fun calculateOffset(document: Document, documentLine: Int, documentColumn: Int): Int? = offsetAt(document, documentLine + 1, documentColumn + 1)
}

/** Links such places as `src/main.blood:12:5` in the output to the code. */
class SourceLinks(private val project: Project, private val folder: String) : Filter {
    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        if (".blood:" !in line) return null
        val start = entireLength - line.length
        val links = places(line).mapNotNull { (range, path, row, column) ->
            val file = try {
                Path.of(folder).resolve(path)
            } catch (_: InvalidPathException) {
                return@mapNotNull null
            }
            val source = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return@mapNotNull null
            Filter.ResultItem(start + range.first, start + range.last + 1, SourceLink(project, source, row - 1, column - 1))
        }.toList()
        return if (links.isEmpty()) null else Filter.Result(links)
    }

    private data class Found(val range: IntRange, val path: String, val row: Int, val column: Int)

    /** The path is read backwards from its end, since a line may be very long and have none. */
    private fun places(line: String): Sequence<Found> = NUMBERS.findAll(line).mapNotNull { numbers ->
        var first = numbers.range.first
        while (first > 0 && numbers.range.first - first < MAX_PATH && line[first - 1].let { it.isLetterOrDigit() || it in "_./\\-" }) first--
        if (first == numbers.range.first) return@mapNotNull null
        val row = numbers.groupValues[1].toIntOrNull() ?: return@mapNotNull null
        Found(first..numbers.range.last, line.substring(first, numbers.range.first) + ".blood", row, numbers.groupValues[2].toIntOrNull() ?: 1)
    }

    private companion object {
        const val MAX_PATH = 4096
        val NUMBERS = Regex("""\.blood:(\d+)(?::(\d+))?""")
    }
}
