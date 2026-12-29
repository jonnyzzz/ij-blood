package com.jonnyzzz.blood.features

import com.intellij.execution.ExecutionException
import com.intellij.facet.ui.ValidationResult
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.DirectoryProjectGeneratorBase
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.toMutableProperty
import com.jonnyzzz.blood.BloodIcons
import com.jonnyzzz.blood.tool.Toolchain
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.Icon
import javax.swing.JComponent
import kotlin.io.path.name
import kotlin.reflect.KMutableProperty0

/** Runs `blood new`. */
internal object NewProject {
    enum class Sort(val title: String, val option: String?, val file: String) {
        PROGRAM("Program", null, "main.blood"),
        LIBRARY("Library", "--lib", "lib.blood"),
        WORKSPACE("Workspace for several packages", "--workspace", "workspace.blood"),
    }

    const val NO_BLOOD = "The command blood wasn't found. Install Blood, or set its path in Settings | Languages & Frameworks | Blood"

    /** The name of a package has only ASCII letters, digits, `_` and `.`. */
    fun packageName(folder: String): String {
        val name = folder.replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_').lowercase()
        return if (name.isEmpty()) "app" else if (name[0].isDigit()) "_$name" else name
    }

    /**
     * Fills [folder] and returns what went wrong, or `null`. The IDE may have put files there already, and `blood new` refuses to go on if it
     * would replace one. So it works in a folder of its own, and what is there stays.
     */
    fun create(folder: Path, sort: Sort): String? {
        val command = Toolchain.find() ?: return NO_BLOOD
        val made = FileUtil.createTempDirectory("blood-new", null).toPath()
        try {
            val name = if (sort == Sort.WORKSPACE) emptyList() else listOf("--name", packageName(folder.name))
            val output = Toolchain.run(command, made, listOf("new", ".") + name + listOfNotNull(sort.option), TIMEOUT)
            if (output.isTimeout) return "blood new took too long"
            if (output.exitCode != 0) return output.stderr.ifBlank { output.stdout }.trim().ifEmpty { "blood new failed" }
            Files.createDirectories(folder)
            Files.walk(made).use { all ->
                for (file in all) {
                    val target = folder.resolve(made.relativize(file).toString())
                    if (Files.isDirectory(file)) Files.createDirectories(target) else if (!Files.exists(target)) Files.copy(file, target)
                }
            }
            return null
        } catch (e: ExecutionException) {
            return "blood new didn't start: ${e.message}"
        } catch (e: IOException) {
            return "The files weren't written: ${e.message}"
        } finally {
            FileUtil.delete(made.toFile())
        }
    }

    fun createWithProgress(folder: Path, sort: Sort): String? =
        ProgressManager.getInstance().runProcessWithProgressSynchronously(ThrowableComputable<String?, RuntimeException> { create(folder, sort) }, "Creating a Blood Project", false, null)

    /** For a [project] that is there already. */
    fun fill(project: Project, folder: Path, sort: Sort) {
        val problem = createWithProgress(folder, sort)
        if (problem != null) return NotificationGroupManager.getInstance().getNotificationGroup("Blood").createNotification("No Blood project was created", problem, NotificationType.ERROR).notify(project)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder)?.refresh(true, true) {
            // Here the IDE still holds the lock for writing. An editor that opens now leaves it locked forever, with all processors busy
            ApplicationManager.getApplication().invokeLater({ open(project, folder, sort) }, ModalityState.nonModal(), project.disposed)
        }
    }

    /** Without a module, no file belongs to the project, and nothing looks at it. Only IntelliJ IDEA leaves that to the wizard. */
    fun addModule(project: Project, folder: Path) {
        if (ModuleManager.getInstance(project).modules.isNotEmpty()) return
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Files.createDirectories(folder)) ?: return
        val module = runWriteAction { ModuleManager.getInstance(project).newModule(folder.resolve(".idea").resolve("${folder.name}.iml"), "EMPTY_MODULE") }
        ModuleRootModificationUtil.addContentRoot(module, root)
    }

    fun open(project: Project, folder: Path, sort: Sort) {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.resolve(sort.file)) ?: return
        if (!project.isDisposed) FileEditorManager.getInstance(project).openFile(file, true)
    }

    private const val TIMEOUT = 60_000
}

/** The `bind` with a type parameter is inline, and made for a newer Java than the plugin. */
private fun Panel.sorts(property: KMutableProperty0<NewProject.Sort>) {
    buttonsGroup {
        row("Kind:") { for (sort in NewProject.Sort.entries) radioButton(sort.title, sort) }
    }.bind(property.toMutableProperty(), NewProject.Sort::class.java)
}

/** **New Project** of IntelliJ IDEA. */
class BloodProjectWizard : LanguageGeneratorNewProjectWizard {
    override val name: String get() = "Blood"
    override val icon: Icon get() = BloodIcons.BLOOD
    override fun createStep(parent: NewProjectWizardStep): NewProjectWizardStep = Step(parent)

    private class Step(parent: NewProjectWizardStep) : AbstractNewProjectWizardStep(parent) {
        private var sort = NewProject.Sort.PROGRAM

        override fun setupUI(builder: Panel) {
            builder.sorts(::sort)
            if (Toolchain.find() == null) builder.row { comment(NewProject.NO_BLOOD) }
        }

        override fun setupProject(project: Project) {
            NewProject.addModule(project, context.projectDirectory)
            NewProject.fill(project, context.projectDirectory, sort)
        }
    }
}

/** **New Project** of the smaller IDEs, such as PyCharm and WebStorm. */
class BloodProjectGenerator : DirectoryProjectGeneratorBase<Any>() {
    override fun getName(): String = "Blood"
    override fun getLogo(): Icon = BloodIcons.BLOOD
    override fun validate(path: String): ValidationResult = if (Toolchain.find() == null) ValidationResult(NewProject.NO_BLOOD) else ValidationResult.OK
    override fun generateProject(project: Project, folder: VirtualFile, settings: Any, module: Module) = NewProject.fill(project, folder.toNioPath(), NewProject.Sort.PROGRAM)
}

/** For Android Studio, whose **New Project** has only its own templates. */
class NewBloodProject : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = ApplicationInfo.getInstance().build.productCode == "AI"
    }

    override fun actionPerformed(event: AnActionEvent) {
        val dialog = Dialog(event.project)
        if (!dialog.showAndGet()) return
        val folder = Path.of(dialog.location.trim())
        ProjectManagerEx.getInstanceEx().openProject(folder, OpenProjectTask.build().withProjectName(folder.name))?.let { NewProject.open(it, folder, dialog.sort) }
    }

    private class Dialog(project: Project?) : DialogWrapper(project) {
        var location = Path.of(System.getProperty("user.home"), "BloodProjects", "app").toString()
        var sort = NewProject.Sort.PROGRAM
        private lateinit var content: DialogPanel

        init {
            title = "New Blood Project"
            init()
        }

        override fun createCenterPanel(): JComponent = panel {
            row("Location:") { textFieldWithBrowseButton(FileChooserDescriptorFactory.createSingleFolderDescriptor()).align(AlignX.FILL).bindText(::location).focused() }
            sorts(::sort)
        }.also { content = it }

        /** The dialog stays if there is a problem. */
        override fun doOKAction() {
            content.apply()
            val problem = try {
                NewProject.createWithProgress(Path.of(location.trim()), sort)
            } catch (_: InvalidPathException) {
                "This is no path of a folder"
            }
            if (problem == null) super.doOKAction() else setErrorInfoAll(listOf(ValidationInfo(problem)))
        }
    }
}
