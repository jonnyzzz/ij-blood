// Adapted from Hexana's NativeDebugTestCase.kt, https://github.com/JetBrains/hexana, and changed
// Hexana is by JetBrains, under the Apache License 2.0: see NOTICE.md
package com.jonnyzzz.blood

import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.util.ThrowableRunnable
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.jonnyzzz.blood.run.Debugging
import com.jonnyzzz.blood.run.SourceRunConfiguration
import com.jonnyzzz.blood.run.SourceRunConfigurationType
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumSet
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList

/** Starts Debug as the IDE does, with a script in place of `blood`. */
abstract class DebugTestCase : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    protected val folder: String get() = myFixture.tempDirPath
    private var asyncBefore: String? = null

    override fun setUp() {
        super.setUp()
        // Else a test runs background tasks on its own thread, where nothing could cancel them
        asyncBefore = System.setProperty(ASYNC, "true")
        // Hexana looks for it before the build. Only `RealDebuggerTest` needs the real one
        useLldbDap(script("lldb-dap", "exit 1"))
    }

    override fun tearDown() {
        try {
            asyncBefore.let { if (it == null) System.clearProperty(ASYNC) else System.setProperty(ASYNC, it) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Until the end of the test. */
    protected fun useLldbDap(path: Path) = Registry.get("hexana.native.debugger.lldbDap").setValue(path.toString(), testRootDisposable)

    protected fun script(name: String, text: String): Path =
        Files.writeString(Path.of(folder, name), "#!/bin/sh\n$text\n").also { assertTrue(it.toFile().setExecutable(true)) }

    /** The script writes down what it was asked, and runs [then]. */
    protected fun configuration(then: String, words: String = "run p.main -- one two"): SourceRunConfiguration =
        configurationOf("${script("blood", "echo \"$@\" >> asked\n$then")} $words", folder)

    protected fun configurationOf(command: String, folder: String): SourceRunConfiguration {
        val configuration = SourceRunConfigurationType().configurationFactories.single().createTemplateConfiguration(project) as SourceRunConfiguration
        configuration.name = "Demo"
        configuration.command = command
        configuration.folder = folder
        return configuration
    }

    protected val isStarted: Boolean get() = Files.exists(Path.of(folder, "asked"))

    /** What the script was asked, the last time. */
    protected fun asked(): String = Files.readAllLines(Path.of(folder, "asked")).last()

    /** Where the script was told to put the program. */
    protected fun buildFolder(): Path = Path.of(asked().substringAfter(" -o ")).parent

    protected fun environment(configuration: SourceRunConfiguration): ExecutionEnvironment {
        assertEquals(RUNNER, ProgramRunner.getRunner(DefaultDebugExecutor.EXECUTOR_ID, configuration)?.runnerId)
        val settings = RunManager.getInstance(project).createConfiguration(configuration, configuration.factory!!)
        return ExecutionEnvironmentBuilder.create(DefaultDebugExecutor.getDebugExecutorInstance(), settings).build()
    }

    /** One click on Debug, and what came of it. */
    protected inner class Start(val environment: ExecutionEnvironment) {
        /** [cause] is `null` if there was nothing to say, as after Cancel. */
        @Volatile var isRefused = false
        @Volatile var cause: Throwable? = null
        @Volatile var session: XDebugSession? = null

        val isStarting: Boolean get() = ExecutionManager.getInstance(project).isStarting(environment)

        /** As the user reads it. */
        val text: String? get() = cause?.message?.let(::plain)

        fun waitForEnd(): Start {
            PlatformTestUtil.waitWithEventsDispatching("Debug neither started nor said why", { isRefused || session != null }, BUILD_LIMIT)
            PlatformTestUtil.waitWithEventsDispatching("Debug stays disabled", { !isStarting }, LIMIT)
            return this
        }
    }

    /** The IDE's errors, which it shows in place of throwing them. */
    protected val shown = CopyOnWriteArrayList<String>()

    /** An error that the IDE shows would end a test otherwise. */
    protected fun collectingErrors(action: () -> Unit) = LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            shown += message
            return EnumSet.noneOf(Action::class.java)
        }
    }, ThrowableRunnable<RuntimeException> { action() })

    protected fun start(configuration: SourceRunConfiguration): Start {
        val start = Start(environment(configuration))
        val manager = XDebuggerManager.getInstance(project)
        val before = manager.debugSessions.toSet()
        project.messageBus.connect(testRootDisposable).subscribe(ExecutionManager.EXECUTION_TOPIC, object : ExecutionListener {
            override fun processNotStarted(executorId: String, env: ExecutionEnvironment, cause: Throwable?) {
                if (env !== start.environment) return
                start.cause = cause
                start.isRefused = true
            }

            override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
                if (env === start.environment) start.session = manager.debugSessions.firstOrNull { it !in before }
            }
        })
        start.environment.runner.execute(start.environment)
        return start
    }

    /** Clicks Debug, which has to be refused. */
    protected fun refused(configuration: SourceRunConfiguration): Start {
        lateinit var start: Start
        collectingErrors { start = start(configuration).waitForEnd() }
        assertTrue("a session was started", start.isRefused)
        assertEmpty(XDebuggerManager.getInstance(project).debugSessions)
        return start
    }

    /** Runs [action] as Hexana does the build: in the background, under a progress. */
    protected fun <T> inBackground(action: () -> T): T {
        // The thread would log what the build throws, and that ends a test
        val result = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            runCatching { ProgressManager.getInstance().runProcess<T>({ action() }, EmptyProgressIndicator()) }
        })
        PlatformTestUtil.waitWithEventsDispatching("The build didn't end", { result.isDone }, BUILD_LIMIT)
        return result.get().getOrThrow()
    }

    protected fun build(configuration: SourceRunConfiguration): GeneralCommandLine =
        inBackground { Debugging.build(configuration, ProgressManager.getInstance().progressIndicator) }

    protected companion object {
        const val RUNNER = "HexanaNativeDebugRunner"
        const val ASYNC = "intellij.progress.task.ignoreHeadless"

        /** In seconds. They only end a test that hangs. */
        const val LIMIT = 60
        const val BUILD_LIMIT = 120

        /** Builds a program that the debugger would never start here. */
        const val BUILDS = "for word; do file=\$word; done; printf '#!/bin/sh\\n' > \"\$file\"; chmod +x \"\$file\""

        fun plain(html: String): String = StringUtil.unescapeXmlEntities(html.replace("<br>", "\n"))
    }
}
