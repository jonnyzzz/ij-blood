package com.jonnyzzz.blood.tool

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.jonnyzzz.blood.run.DebugSetup

@Service
@State(name = "Blood", storages = [Storage("blood.xml", roamingType = RoamingType.LOCAL)])
class BloodSettings : SimplePersistentStateComponent<BloodSettings.Options>(Options()) {
    class Options : BaseState() {
        var command by string("")
        var isCheckedOnSave by property(true)
        var isCheckedWhileTyping by property(true)
        var isLinted by property(true)
        var showsLibrary by property(true)
        var showsDebugSetup by property(true)
    }

    companion object {
        val instance: BloodSettings get() = ApplicationManager.getApplication().getService(BloodSettings::class.java)
    }
}

class BloodConfigurable : BoundConfigurable("Blood") {
    override fun apply() {
        super.apply()
        for (project in ProjectManager.getInstance().openProjects) if (!project.isDisposed) project.service<Checks>().settingsChanged()
    }

    override fun createPanel(): DialogPanel = panel {
        val options = BloodSettings.instance.state
        row("Command:") {
            textField().align(AlignX.FILL).bindText({ options.command.orEmpty() }, { options.command = it.trim() })
                .comment("The path of <code>blood</code>. If it is empty, the plugin looks in your <code>PATH</code> and in <code>~/.blood/bin</code>.")
        }
        row {
            checkBox("Show the compiler's errors in saved files").bindSelected(options::isCheckedOnSave)
                .comment("Runs <code>blood check</code> for the files that are open, in trusted projects.")
        }
        row {
            checkBox("Also while typing, before the file is saved").bindSelected(options::isCheckedWhileTyping)
                .comment("Runs <code>blood check</code> in a copy of the package or the workspace, in the caches of the IDE. Big ones are checked only when saved.")
        }
        row {
            checkBox("Show the warnings of blood lint").bindSelected(options::isLinted)
                .comment("Runs <code>blood lint</code> after a check without errors. A <code>blood-lint.json</code> next to <code>package.blood</code> turns off single rules.")
        }
        row {
            checkBox("Show the standard library of the installed Blood").bindSelected(options::showsLibrary)
                .comment("For navigation, completion and documentation. It applies when a project is opened.")
        }
        if (DebugSetup.isPossible) row {
            checkBox("Show how to set up debugging").bindSelected(options::showsDebugSetup)
                .comment("Adds an entry to the menu of the icon next to <code>main</code>, as long as debugging isn't set up.")
        }
    }
}
