package com.jonnyzzz.blood.run

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ProgramRunner
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.installAndEnable
import com.intellij.openapi.util.SystemInfo
import com.jonnyzzz.blood.tool.BloodSettings

/** What the IDE lacks to debug Blood programs: the text that says so, and the button that helps. */
enum class DebugSetup(val text: String, val button: String) {
    NO_HEXANA(
        "To debug Blood programs, the IDE needs the plugin Hexana, which has a debugger for native programs. Hexana itself needs the plugin MCP Server. " +
            "Debugging works after a restart of the IDE.\n\n" +
            "It also needs lldb-dap, from Xcode or its Command Line Tools on macOS, or from the package lldb on Linux.",
        "Install Hexana…",
    ),
    HEXANA_DISABLED(
        "To debug Blood programs, the IDE needs the plugin Hexana, which is disabled. " +
            "Enable it in Settings | Plugins, together with the plugin MCP Server that it needs, and restart the IDE.",
        "Open Plugins",
    ),
    NO_MCP_SERVER(
        "To debug Blood programs, the IDE needs the plugin Hexana. Hexana can't start, because it needs the plugin MCP Server, which isn't installed. " +
            "Debugging works after a restart of the IDE.",
        "Install MCP Server…",
    ),
    MCP_SERVER_DISABLED(
        "To debug Blood programs, the IDE needs the plugin Hexana. Hexana can't start, because it needs the plugin MCP Server, which is disabled. " +
            "Enable it in Settings | Plugins, and restart the IDE.",
        "Open Plugins",
    ),
    TOO_OLD(
        "The running version of Hexana can't debug Blood programs. Update it in Settings | Plugins to a version after 0.22, and restart the IDE.",
        "Open Plugins",
    ),
    RESTART(
        "Hexana starts with the next restart of the IDE. Then you can debug Blood programs.\n\n" +
            "If this message comes again after the restart, Settings | Plugins says why Hexana doesn't start.",
        "Restart IDE",
    );

    /** [NOT_LOADED] waits for a restart, or can't load. */
    enum class Plugin { MISSING, DISABLED, NOT_LOADED, LOADED }

    /** What this asks the IDE, and does there. Tests replace it. */
    internal open class Ide {
        open val isWindows: Boolean get() = SystemInfo.isWindows

        /** The name of the extension point that only an IDE with a debugger client has. Android Studio 2026.2 has none. */
        open val client: String get() = "com.intellij.platform.dap.debugAdapterSupportProvider"

        open fun plugin(id: PluginId): Plugin {
            // What was installed or updated since the start, also on the page Plugins
            val changes = InstalledPluginsState.getInstance()
            return when {
                !PluginManagerCore.isPluginInstalled(id) && !changes.wasInstalled(id) -> Plugin.MISSING
                PluginManagerCore.isDisabled(id) -> Plugin.DISABLED
                changes.wasInstalled(id) || changes.wasUpdated(id) || !PluginManagerCore.isLoaded(id) -> Plugin.NOT_LOADED
                else -> Plugin.LOADED
            }
        }

        /** Whether Hexana can debug for other plugins. */
        open fun hasPoint(): Boolean = hasExtensionPoint("org.jetbrains.hexana.nativeDebugProvider")

        /** Whether anything can debug `blood run`. */
        open fun hasRunner(project: Project): Boolean {
            val factory = ConfigurationTypeUtil.findConfigurationType(SourceRunConfigurationType::class.java).configurationFactories.single()
            val run = SourceRunConfiguration(project, factory).apply { command = "blood run" }
            return ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, run) != null
        }

        /** The index of the button, or -1 if the dialog was closed. */
        open fun show(project: Project, text: String, title: String, buttons: List<String>): Int =
            // The focus too is on the first button. On macOS it would be on the second one otherwise, and Space would hide the entry
            Messages.showDialog(project, text, title, null, buttons.toTypedArray(), 0, 0, Messages.getInformationIcon())

        /** The platform asks first, and offers the restart afterwards. */
        open fun install(project: Project, ids: Set<PluginId>) = installAndEnable(project, ids, showDialog = true) {}
        open fun openPlugins(project: Project) = ShowSettingsUtil.getInstance().showSettingsDialog(project, "Plugins")
        open fun restart() = ApplicationManager.getApplication().restart()
    }

    companion object {
        private val HEXANA = PluginId.getId("org.jetbrains.hexana")
        private val MCP_SERVER = PluginId.getId("com.intellij.mcpServer")

        internal var ide = Ide()

        private fun hasExtensionPoint(name: String) = ApplicationManager.getApplication().extensionArea.hasExtensionPoint(name)

        /** Whether this IDE could debug at all, with the right plugins. */
        val isPossible: Boolean get() = !ide.isWindows && hasExtensionPoint(ide.client)

        fun plugin(id: PluginId): Plugin = ide.plugin(id)

        /** `null` if nothing is missing that the user could fix. */
        fun of(hexana: Plugin, mcpServer: Plugin, hasPoint: Boolean): DebugSetup? = when (hexana) {
            Plugin.MISSING -> NO_HEXANA
            Plugin.DISABLED -> HEXANA_DISABLED
            Plugin.NOT_LOADED -> when (mcpServer) {
                Plugin.MISSING -> NO_MCP_SERVER
                Plugin.DISABLED -> MCP_SERVER_DISABLED
                else -> RESTART
            }
            Plugin.LOADED -> if (hasPoint) null else TOO_OLD
        }

        /** The same for the IDE as it is now. Also `null` in an untrusted project, so that nothing is installed from there. */
        fun of(project: Project?): DebugSetup? {
            if (project == null || !TrustedProjects.isProjectTrusted(project) || !BloodSettings.instance.state.showsDebugSetup || !isPossible || ide.hasRunner(project)) return null
            return of(plugin(HEXANA), plugin(MCP_SERVER), ide.hasPoint())
        }

        /** Shows what is missing, and does what the user chooses. */
        internal fun show(project: Project, setup: DebugSetup) {
            when (ide.show(project, setup.text, "Set Up Blood Debugging", listOf(setup.button, "Hide This Entry", "Cancel"))) {
                0 -> when (setup) {
                    NO_HEXANA, NO_MCP_SERVER -> ide.install(project, setOf(HEXANA, MCP_SERVER).filterTo(mutableSetOf()) { plugin(it) == Plugin.MISSING })
                    HEXANA_DISABLED, MCP_SERVER_DISABLED, TOO_OLD -> ide.openPlugins(project)
                    RESTART -> ide.restart()
                }
                1 -> BloodSettings.instance.state.showsDebugSetup = false
            }
        }
    }
}

/** Where people look for Debug, as long as there is none: in the menu of the icon next to `main`, and in Find Action. */
class SetUpDebugging : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = DebugSetup.of(e.project) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        // Something may have changed since the menu opened
        DebugSetup.show(project, DebugSetup.of(project) ?: return)
    }
}
