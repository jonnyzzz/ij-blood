package com.jonnyzzz.blood

import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.lineMarker.ExecutorAction
import com.intellij.execution.runners.ProgramRunner
import com.intellij.icons.AllIcons
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.PluginNode
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapperPeerFactory
import com.intellij.openapi.ui.ExitActionType
import com.intellij.openapi.ui.impl.DialogWrapperPeerFactoryImpl
import com.intellij.openapi.ui.impl.DialogWrapperPeerImpl
import com.intellij.openapi.ui.messages.MessagesService
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.util.ui.UIUtil
import com.jonnyzzz.blood.run.DebugSetup
import com.jonnyzzz.blood.run.DebugSetup.Plugin
import com.jonnyzzz.blood.run.SourceRunConfiguration
import com.jonnyzzz.blood.run.SourceRunConfigurationType
import com.jonnyzzz.blood.run.SourceRunMarkers
import com.jonnyzzz.blood.tool.BloodConfigurable
import com.jonnyzzz.blood.tool.BloodSettings
import java.awt.Container
import java.lang.reflect.Proxy
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JRootPane

/**
 * What the plugin says to those who can't debug yet. `./gradlew check` runs it with four sets of plugins, and `blood.debug.setup` names the state that the
 * IDE is in then. Nothing here installs, opens or restarts anything.
 */
class DebugSetupTest : BasePlatformTestCase() {
    /** The state with the plugins of this run. `null` if Debug is there. */
    private val expected: DebugSetup? = System.getProperty("blood.debug.setup")?.let(DebugSetup::valueOf)

    /** The IDE as it is, or as a test wants it. It notes what it was asked to do. */
    private open class TestIde : DebugSetup.Ide() {
        val done = mutableListOf<String>()
        val dialogs = mutableListOf<List<String>>()
        var answer = CLOSED

        override fun show(project: Project, text: String, title: String, buttons: List<String>): Int {
            dialogs += listOf(title, text) + buttons
            return answer
        }

        override fun install(project: Project, ids: Set<PluginId>) { done += "install ${ids.map { it.idString }.sorted()}" }
        override fun openPlugins(project: Project) { done += "open Plugins" }
        override fun restart() { done += "restart" }
    }

    /** With these plugins, and without a debugger. */
    private class WithPlugins(var hexana: Plugin, var mcpServer: Plugin = Plugin.LOADED, var hasPoint: Boolean = false) : TestIde() {
        override var isWindows = false
        override var client = super.client
        override fun plugin(id: PluginId): Plugin = when (id) {
            HEXANA -> hexana
            MCP_SERVER -> mcpServer
            else -> error("Nobody needs $id")
        }

        override fun hasPoint(): Boolean = hasPoint
        override fun hasRunner(project: Project): Boolean = false
    }

    private lateinit var before: DebugSetup.Ide

    override fun setUp() {
        super.setUp()
        before = DebugSetup.ide
        BloodSettings.instance.state.showsDebugSetup = true
        // Also if a test forgets to choose one, nothing is installed
        DebugSetup.ide = TestIde()
    }

    override fun tearDown() {
        try {
            DebugSetup.ide = before
            BloodSettings.instance.state.showsDebugSetup = true
            TrustedProjects.setProjectTrusted(project, true)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun <T : TestIde> use(ide: T): T = ide.also { DebugSetup.ide = it }

    private val action: AnAction
        get() = ActionManager.getInstance().getAction("com.jonnyzzz.blood.SetUpDebugging") ?: throw AssertionError("The action isn't registered")

    /** As Find Action asks, without a file, or as the menu of the icon does. */
    private fun event(project: Project? = this.project, place: String = ActionPlaces.ACTION_SEARCH): AnActionEvent {
        val context = if (project == null) DataContext.EMPTY_CONTEXT else SimpleDataContext.getProjectContext(project)
        return AnActionEvent.createEvent(context, action.templatePresentation.clone(), place, ActionUiKind.NONE, null)
    }

    private fun isVisible(project: Project? = this.project, place: String = ActionPlaces.ACTION_SEARCH): Boolean {
        val event = event(project, place)
        action.update(event)
        assertEquals(place, event.presentation.isVisible, event.presentation.isEnabled)
        return event.presentation.isVisible
    }

    private fun assertVisible(expected: Boolean, message: String = "") {
        for (place in listOf(ActionPlaces.ACTION_SEARCH, ActionPlaces.EDITOR_GUTTER_POPUP)) assertEquals("$message in $place", expected, isVisible(place = place))
    }

    private fun click() = action.actionPerformed(event())

    private fun element(path: String, text: String): PsiElement {
        val file = myFixture.addFileToProject(path, text.replace("|", ""))
        return file.findElementAt(text.indexOf('|'))!!
    }

    // Which state

    fun testStates() {
        val all = Plugin.entries
        for (mcpServer in all) for (hasPoint in listOf(false, true)) {
            assertEquals(DebugSetup.NO_HEXANA, DebugSetup.of(Plugin.MISSING, mcpServer, hasPoint))
            assertEquals(DebugSetup.HEXANA_DISABLED, DebugSetup.of(Plugin.DISABLED, mcpServer, hasPoint))
            assertEquals(if (hasPoint) null else DebugSetup.TOO_OLD, DebugSetup.of(Plugin.LOADED, mcpServer, hasPoint))
            val waiting = when (mcpServer) {
                Plugin.MISSING -> DebugSetup.NO_MCP_SERVER
                Plugin.DISABLED -> DebugSetup.MCP_SERVER_DISABLED
                Plugin.NOT_LOADED, Plugin.LOADED -> DebugSetup.RESTART
            }
            // Also if the old version, which still runs, has the extension point
            assertEquals(waiting, DebugSetup.of(Plugin.NOT_LOADED, mcpServer, hasPoint))
        }
        assertEquals(6, DebugSetup.entries.size)
    }

    fun testStateHere() {
        assertTrue("the debugger client has another name now", ApplicationManager.getApplication().extensionArea.hasExtensionPoint("com.intellij.platform.dap.debugAdapterSupportProvider"))
        assertEquals(!SystemInfo.isWindows, DebugSetup.isPossible)
        if (SystemInfo.isWindows) return
        assertEquals(expected, DebugSetup.of(project))
        val run = SourceRunConfigurationType().configurationFactories.single().createTemplateConfiguration(project) as SourceRunConfiguration
        run.command = "blood run p.main"
        assertEquals(if (expected == null) "HexanaNativeDebugRunner" else null, ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, run)?.runnerId)
        val (hexana, mcpServer) = when (expected) {
            DebugSetup.HEXANA_DISABLED -> Plugin.DISABLED to Plugin.LOADED
            DebugSetup.MCP_SERVER_DISABLED -> Plugin.NOT_LOADED to Plugin.DISABLED
            else -> Plugin.LOADED to Plugin.LOADED
        }
        assertEquals(hexana, DebugSetup.plugin(HEXANA))
        assertEquals(mcpServer, DebugSetup.plugin(MCP_SERVER))
    }

    fun testWaitsForRestart() {
        // The platform's own record, without what this test notes in it
        val state = InstalledPluginsState()
        ApplicationManager.getApplication().replaceService(InstalledPluginsState::class.java, state, testRootDisposable)
        fun note(id: PluginId, isUpdate: Boolean) = state.onPluginInstall(PluginNode(id), isUpdate, true)

        val unknown = PluginId.getId("com.jonnyzzz.blood.no.such.plugin")
        assertEquals(Plugin.MISSING, DebugSetup.plugin(unknown))
        note(unknown, isUpdate = false)
        assertEquals(Plugin.NOT_LOADED, DebugSetup.plugin(unknown))

        val loaded = PluginId.getId("com.jonnyzzz.blood")
        assertEquals(Plugin.LOADED, DebugSetup.plugin(loaded))
        note(loaded, isUpdate = true)
        assertEquals(Plugin.NOT_LOADED, DebugSetup.plugin(loaded))

        if (expected == DebugSetup.TOO_OLD && !SystemInfo.isWindows) {
            assertEquals(DebugSetup.TOO_OLD, DebugSetup.of(project))
            note(HEXANA, isUpdate = true)
            assertEquals(DebugSetup.RESTART, DebugSetup.of(project))
        }
    }

    // Where it is

    fun testHiddenWhereNothingHelps() {
        val ide = use(WithPlugins(Plugin.MISSING))
        fun assertShown(expected: Boolean, isCheckboxThere: Boolean, message: String) {
            assertEquals(message, if (expected) DebugSetup.NO_HEXANA else null, DebugSetup.of(project))
            assertVisible(expected, message)
            settings { _, panel -> assertEquals(message, isCheckboxThere, checkbox(panel) != null) }
        }
        assertShown(true, isCheckboxThere = true, "nothing wrong")
        ide.isWindows = true
        assertShown(false, isCheckboxThere = false, "Windows")
        ide.isWindows = false
        val client = ide.client
        ide.client = "com.jonnyzzz.blood.no.such.point"
        assertShown(false, isCheckboxThere = false, "no debugger client")
        ide.client = client
        BloodSettings.instance.state.showsDebugSetup = false
        assertShown(false, isCheckboxThere = true, "turned off")
        BloodSettings.instance.state.showsDebugSetup = true
        assertShown(true, isCheckboxThere = true, "nothing wrong again")
        // The debugger is there
        ide.hexana = Plugin.LOADED
        ide.hasPoint = true
        assertShown(false, isCheckboxThere = true, "nothing that the user could fix")
    }

    fun testUntrustedProject() {
        // The IDE as it is, in the runs where it has something to say, and one without Hexana
        for (ide in listOfNotNull(if (expected != null && !SystemInfo.isWindows) TestIde() else null, WithPlugins(Plugin.MISSING))) {
            use(ide)
            assertVisible(true, "trusted")
            TrustedProjects.setProjectTrusted(project, false)
            try {
                assertFalse("still trusted, so this would prove nothing", TrustedProjects.isProjectTrusted(project))
                assertVisible(false, "untrusted")
                // The first button, if there was a dialog
                ide.answer = FIRST
                click()
                assertEmpty(ide.dialogs)
                assertEmpty(ide.done)
            } finally {
                TrustedProjects.setProjectTrusted(project, true)
            }
            assertVisible(true, "trusted again")
        }
    }

    fun testEntry() {
        myFixture.addFileToProject("p/package.blood", "Package { name: \"p\" }")
        val main = element("p/main.blood", "namespace p\npub fn |main() {}\n")
        fun texts(actions: List<AnAction>) = actions.map { it.javaClass.name to it.templatePresentation.text }
        val usual = ExecutorAction.getActions(0).toList()
        fun entries(at: PsiElement): List<AnAction> = SourceRunMarkers().getInfo(at)!!.actions.toList()

        val actions = entries(main)
        assertEquals(texts(usual), texts(actions.take(usual.size)))
        assertEquals(listOf(action), actions.drop(usual.size))
        assertEquals(expected != null && !SystemInfo.isWindows, isVisible(place = ActionPlaces.EDITOR_GUTTER_POPUP))

        // Not where nothing could be debugged
        for ((place, text) in listOf("p/a.blood" to "namespace p.a\n|test \"x\" { assert true }\n", "p/b.blood" to "namespace p.|b\ntest \"x\" { }\n")) assertFalse(place, action in entries(element(place, text)))
        val packageFile = myFixture.findFileInTempDir("p/package.blood").let { psiManager.findFile(it)!! }
        val launchers = PsiTreeUtil.collectElements(packageFile) { it.firstChild == null }.mapNotNull { SourceRunMarkers().getInfo(it) }
        assertTrue("no icon in package.blood, so this would prove nothing", launchers.isNotEmpty())
        assertFalse(launchers.any { action in it.actions })
    }

    fun testFindAction() {
        val presentation = action.templatePresentation
        assertEquals("Set Up Blood Debugging…", presentation.text)
        assertEquals("Says what the IDE needs to debug Blood programs", presentation.description)
        assertEquals(AllIcons.Actions.StartDebugger, presentation.icon)
        assertEquals(ActionUpdateThread.BGT, action.actionUpdateThread)
        assertEquals(expected != null && !SystemInfo.isWindows, isVisible())

        // Whatever plugins this run has
        use(WithPlugins(Plugin.MISSING))
        assertTrue(isVisible())
        assertFalse("without a project", isVisible(project = null))
        BloodSettings.instance.state.showsDebugSetup = false
        assertFalse("turned off", isVisible())
    }

    // What it says and does

    private class Case(val state: DebugSetup, val ide: WithPlugins, val text: String, val button: String, val done: String)

    private fun cases() = listOf(
        Case(DebugSetup.NO_HEXANA, WithPlugins(Plugin.MISSING), "To debug Blood programs, the IDE needs the plugin Hexana, which has a debugger for native programs. " +
            "Hexana itself needs the plugin MCP Server. Debugging works after a restart of the IDE.\n\n" +
            "It also needs lldb-dap, from Xcode or its Command Line Tools on macOS, or from the package lldb on Linux.", "Install Hexana…", "install [org.jetbrains.hexana]"),
        Case(DebugSetup.NO_HEXANA, WithPlugins(Plugin.MISSING, Plugin.MISSING), "To debug Blood programs, the IDE needs the plugin Hexana, which has a debugger for native programs. " +
            "Hexana itself needs the plugin MCP Server. Debugging works after a restart of the IDE.\n\n" +
            "It also needs lldb-dap, from Xcode or its Command Line Tools on macOS, or from the package lldb on Linux.", "Install Hexana…", "install [com.intellij.mcpServer, org.jetbrains.hexana]"),
        // A disabled one isn't missing. It has its own message once Hexana is installed
        Case(DebugSetup.NO_HEXANA, WithPlugins(Plugin.MISSING, Plugin.DISABLED), "To debug Blood programs, the IDE needs the plugin Hexana, which has a debugger for native programs. " +
            "Hexana itself needs the plugin MCP Server. Debugging works after a restart of the IDE.\n\n" +
            "It also needs lldb-dap, from Xcode or its Command Line Tools on macOS, or from the package lldb on Linux.", "Install Hexana…", "install [org.jetbrains.hexana]"),
        Case(DebugSetup.HEXANA_DISABLED, WithPlugins(Plugin.DISABLED), "To debug Blood programs, the IDE needs the plugin Hexana, which is disabled. " +
            "Enable it in Settings | Plugins, together with the plugin MCP Server that it needs, and restart the IDE.", "Open Plugins", "open Plugins"),
        Case(DebugSetup.NO_MCP_SERVER, WithPlugins(Plugin.NOT_LOADED, Plugin.MISSING), "To debug Blood programs, the IDE needs the plugin Hexana. " +
            "Hexana can't start, because it needs the plugin MCP Server, which isn't installed. Debugging works after a restart of the IDE.", "Install MCP Server…", "install [com.intellij.mcpServer]"),
        Case(DebugSetup.MCP_SERVER_DISABLED, WithPlugins(Plugin.NOT_LOADED, Plugin.DISABLED), "To debug Blood programs, the IDE needs the plugin Hexana. " +
            "Hexana can't start, because it needs the plugin MCP Server, which is disabled. Enable it in Settings | Plugins, and restart the IDE.", "Open Plugins", "open Plugins"),
        Case(DebugSetup.TOO_OLD, WithPlugins(Plugin.LOADED), "The running version of Hexana can't debug Blood programs. " +
            "Update it in Settings | Plugins to a version after 0.22, and restart the IDE.", "Open Plugins", "open Plugins"),
        Case(DebugSetup.RESTART, WithPlugins(Plugin.NOT_LOADED), "Hexana starts with the next restart of the IDE. Then you can debug Blood programs.\n\n" +
            "If this message comes again after the restart, Settings | Plugins says why Hexana doesn't start.", "Restart IDE", "restart"),
    )

    fun testDialog() {
        assertEquals(DebugSetup.entries.toSet(), cases().map { it.state }.toSet())
        for (case in cases()) {
            val ide = use(case.ide)
            val name = case.state.name
            assertEquals(name, case.state, DebugSetup.of(project))
            // Nothing happens before the click
            assertVisible(true, name)
            assertEmpty(ide.dialogs)
            assertEmpty(ide.done)

            for (answer in listOf(CANCEL, CLOSED)) {
                ide.answer = answer
                click()
                assertEmpty(ide.done)
                assertVisible(true, name)
            }
            ide.answer = FIRST
            click()
            assertEquals(name, listOf(case.done), ide.done)
            assertEquals(name, List(3) { listOf("Set Up Blood Debugging", case.text, case.button, "Hide This Entry", "Cancel") }, ide.dialogs)
        }

        // The state of the click, and not the one of the menu
        val ide = use(WithPlugins(Plugin.MISSING))
        assertVisible(true)
        ide.hexana = Plugin.NOT_LOADED
        ide.answer = FIRST
        click()
        assertEquals("Restart IDE", ide.dialogs.single()[2])
        assertEquals(listOf("restart"), ide.done)
        ide.hexana = Plugin.LOADED
        ide.hasPoint = true
        click()
        assertEquals("a dialog without a state", 1, ide.dialogs.size)
        assertEquals(listOf("restart"), ide.done)
    }

    /** In the platform's own dialog, which isn't shown. Enter presses the default button, and Space the one with the focus. */
    fun testFocus() {
        val application = ApplicationManager.getApplication()
        // Without a screen, a dialog has no window for round corners, and no root pane, which knows the default button
        Registry.get("ide.popup.rounded.corners").setValue(false, testRootDisposable)
        application.replaceService(DialogWrapperPeerFactory::class.java, object : DialogWrapperPeerFactoryImpl() {
            override fun createPeer(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean, ideModalityType: DialogWrapper.IdeModalityType) =
                object : DialogWrapperPeerImpl(wrapper, project, canBeParent, ideModalityType) {
                    private val root = JRootPane()
                    override fun getRootPane(): JRootPane = root
                    override fun getContentPane(): Container = root.contentPane
                }
        }, testRootDisposable)
        val seen = mutableListOf<List<String?>>()
        val service = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MessagesService::class.java)) { _, _, arguments ->
            val options = arguments.filterIsInstance<Array<*>>().first { it.isArrayOf<String>() }
            val (default, focused) = arguments.filterIsInstance<Int>()
            // Its class is internal
            val dialog = Class.forName("com.intellij.ui.messages.AlertDialog").constructors.single { it.parameterCount == 12 }
                .newInstance(project, null, "text", "title", options, default, focused, AllIcons.General.InformationDialog, null, null, null, emptyArray<ExitActionType>()) as DialogWrapper
            Disposer.register(testRootDisposable, dialog.disposable)
            val enter = dialog.rootPane.defaultButton
            // Only macOS has a preferred one. Elsewhere, the focus goes to the default button, so the choice is checked too
            seen += listOf(enter?.text, ((dialog.preferredFocusedComponent ?: enter) as? JButton)?.text, options.getOrNull(focused) as String?)
            CLOSED
        } as MessagesService
        application.replaceService(MessagesService::class.java, service, testRootDisposable)
        for (setup in DebugSetup.entries) DebugSetup.Ide().show(project, setup.text, "Set Up Blood Debugging", listOf(setup.button, "Hide This Entry", "Cancel"))
        assertEquals(DebugSetup.entries.map { setup -> List(3) { setup.button } }, seen)
    }

    // The setting

    /** Opens the settings as the IDE does. */
    private fun settings(action: (BloodConfigurable, JComponent) -> Unit) {
        val configurable = BloodConfigurable()
        try {
            val component = configurable.createComponent()
            configurable.reset()
            action(configurable, component)
        } finally {
            configurable.disposeUIResources()
        }
    }

    private fun checkbox(panel: JComponent): JCheckBox? = UIUtil.findComponentsOfType(panel, JCheckBox::class.java).singleOrNull { it.text == "Show how to set up debugging" }

    fun testTurnedOff() {
        val ide = use(WithPlugins(Plugin.MISSING))
        assertTrue("it isn't on by default", BloodSettings.Options().showsDebugSetup)
        ide.answer = HIDE
        click()
        assertEquals(1, ide.dialogs.size)
        assertEmpty(ide.done)
        assertFalse("not stored", BloodSettings.instance.state.showsDebugSetup)
        assertVisible(false, "after Hide This Entry")
        click()
        assertEquals("a dialog while it is turned off", 1, ide.dialogs.size)

        settings { configurable, panel ->
            val checkbox = checkbox(panel) ?: throw AssertionError("no checkbox")
            assertFalse(checkbox.isSelected)
            val comments = UIUtil.findComponentsOfType(panel, JEditorPane::class.java).map { it.document.getText(0, it.document.length).replace(Regex("\\s+"), " ").trim() }
            assertTrue("$comments", "Adds an entry to the menu of the icon next to main, as long as debugging isn't set up." in comments)
            checkbox.isSelected = true
            assertTrue(configurable.isModified)
            configurable.apply()
        }
        assertTrue(BloodSettings.instance.state.showsDebugSetup)
        assertVisible(true, "after the checkbox")
    }

    private companion object {
        val HEXANA: PluginId = PluginId.getId("org.jetbrains.hexana")
        val MCP_SERVER: PluginId = PluginId.getId("com.intellij.mcpServer")

        /** What the dialog returns: one of its buttons, or that it was closed, as with Escape. */
        const val FIRST = 0
        const val HIDE = 1
        const val CANCEL = 2
        const val CLOSED = -1
    }
}
