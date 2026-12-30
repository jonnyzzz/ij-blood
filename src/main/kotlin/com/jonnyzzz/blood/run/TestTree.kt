package com.jonnyzzz.blood.run

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.filters.UrlFilter
import com.intellij.execution.process.KillableProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Place
import java.io.OutputStream

private const val FRAMEWORK = "Blood"

class TestTree : TestRuns {
    override fun state(configuration: SourceRunConfiguration, words: List<String>): RunProfileState = RunProfileState { executor, _ ->
        val process = TestProcess(configuration, words)
        val properties = TestProperties(configuration, executor, words)
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole(FRAMEWORK, process, properties) as SMTRunnerConsoleView
        console.addMessageFilter(SourceLinks(configuration.project, configuration.workingFolder))
        console.addMessageFilter(UrlFilter(configuration.project))
        val rerun = properties.createRerunFailedTestsAction(console)
        rerun.setModelProvider { console.resultsViewer }
        DefaultExecutionResult(console, process).apply { setRestartActions(rerun) }
    }
}

private class TestProperties(private val source: SourceRunConfiguration, executor: Executor, private val words: List<String>) : SMTRunnerConsoleProperties(source, FRAMEWORK, executor) {
    init {
        isIdBasedTestTree = true
        isPrintTestingStartedTime = false
    }

    override fun getTestLocator(): SMTestLocator = TestLocator

    override fun createRerunFailedTestsAction(console: ConsoleView): AbstractRerunFailedTestsAction = object : AbstractRerunFailedTestsAction(console) {
        init {
            init(this@TestProperties)
        }

        override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile? {
            val prefix = TestUrls.test(source.workingFolder, "")
            val names = getFailedTests(project).mapNotNull { it.locationUrl }.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            if (names.isEmpty()) return null
            return object : MyRunProfile(source) {
                override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState = TestTree().state(source, Commands.forTests(words, names))
            }
        }
    }
}

object TestLocator : SMTestLocator {
    override fun getLocation(protocol: String, path: String, project: Project, scope: GlobalSearchScope): List<Location<*>> {
        if (DumbService.isDumb(project)) return emptyList()
        val folder = path.substringBefore("::")
        val name = path.substringAfter("::")
        val places = when (protocol) {
            TestUrls.TEST -> DeclarationIndex.tests(name, project)
            TestUrls.NAMESPACE -> DeclarationIndex.at(name, project).filter { it.declaration.kind == Kind.NAMESPACE }
            else -> return emptyList()
        }
        val manager = PsiManager.getInstance(project)
        return inFolder(places, folder).mapNotNull { it.element(manager) }.map { PsiLocation(it) }
    }

    /** Two packages may have a namespace of the same name. */
    fun inFolder(places: List<Place>, folder: String): List<Place> = places.filter { VfsUtilCore.isEqualOrAncestor("file://$folder", it.file.url) }.ifEmpty { places }
}

/**
 * Runs `blood test`, and tells the IDE about the tests. Blood is asked for the names first, and then runs all of them at once,
 * as it does in a terminal. It says nothing before the last one has ended: [ISSUE] is about that.
 */
class TestProcess(private val configuration: SourceRunConfiguration, private val words: List<String>) : ProcessHandler() {
    private class Node(val name: String, val id: Int, val parent: Int, val url: String)

    private val list = line("--list", "--json")
    private val run = line("--json")

    @Volatile
    private var current: ProcessHandler? = null

    @Volatile
    private var isStopped = false
    private var lastId = 0

    private fun line(vararg more: String): GeneralCommandLine = configuration.line(words + more).withCharset(Charsets.UTF_8)

    override fun startNotify() {
        super.startNotify()
        ApplicationManager.getApplication().executeOnPooledThread {
            val code = try {
                runTests()
            } catch (problem: ExecutionException) {
                say(problem.localizedMessage + "\n", ProcessOutputTypes.STDERR)
                1
            } catch (problem: Throwable) {
                logger<TestProcess>().error(problem)
                1
            }
            notifyProcessTerminated(code)
        }
    }

    private fun runTests(): Int {
        say(run.commandLineString + "\n", ProcessOutputTypes.SYSTEM)
        val (listCode, listText) = ask(list)
        if (isStopped) return listCode
        val listed = TestReport.parse(listText)
        if (listed == null || listed.tests.isEmpty()) {
            listed?.refusals?.forEach { say(it + "\n", ProcessOutputTypes.STDERR) } ?: say(listText, ProcessOutputTypes.STDOUT)
            return listCode
        }
        val nodes = nodes(listed.tests.map { it.name })
        for ((suite, tests) in nodes) {
            say(node("suiteTreeStarted", suite))
            for (test in tests.values) say(node("suiteTreeNode", test))
            say(node("suiteTreeEnded", suite))
        }
        say(ServiceMessageBuilder("treeEnded"))
        // The IDE hides tests that didn't start, and Blood doesn't tell which one runs
        for (suite in nodes.keys) say(node("testSuiteStarted", suite))
        say((if (listed.tests.size == 1) "Blood runs the test, and reports the result at the end" else "Blood runs ${listed.tests.size} tests, and reports the results when all of them have ended") + ".\nLive results need a change in Blood: $ISSUE\n\n", ProcessOutputTypes.STDOUT)

        val (code, text) = ask(run)
        if (isStopped) return code
        val report = TestReport.parse(text)
        if (report == null) {
            say(text, ProcessOutputTypes.STDOUT)
            return code
        }
        report.refusals.forEach { say(it + "\n", ProcessOutputTypes.STDERR) }
        val results = report.tests.associate { it.name to it.result }
        // The code may have changed since the list
        val listedNames = listed.tests.mapTo(HashSet()) { it.name }
        val late = nodes(report.tests.map { it.name }.filter { it !in listedNames })
        for (suite in late.keys) say(node("testSuiteStarted", suite))
        for ((suite, tests) in nodes.entries + late.entries) {
            for ((name, test) in tests) tell(test, results[name])
            say(ServiceMessageBuilder.testSuiteFinished(suite.name).addAttribute("nodeId", suite.id.toString()))
        }
        val cached = results.values.count { it?.isCached == true }
        if (cached > 0) say("Blood ran ${report.executed ?: results.values.count { it != null && !it.isCached && !it.isRefused }} of the tests, and took $cached from its cache. Set BLOOD_NO_VERDICT_CACHE=1 to run all of them.\n", ProcessOutputTypes.STDOUT)
        return code
    }

    private fun tell(test: Node, result: TestReport.Result?) {
        fun ServiceMessageBuilder.forTest() = addAttribute("nodeId", test.id.toString())
        // Before the IDE hears of the end, and draws the icons
        configuration.project.service<CachedTests>().put(test.url, result?.isCached == true)
        say(node("testStarted", test))
        if (result == null) say(ServiceMessageBuilder.testIgnored(test.name).addAttribute("message", "Blood didn't run it").forTest())
        else {
            if (result.out.isNotEmpty()) say(ServiceMessageBuilder.testStdOut(test.name).addAttribute("out", result.out).forTest())
            if (result.err.isNotEmpty()) say(ServiceMessageBuilder.testStdErr(test.name).addAttribute("out", result.err).forTest())
            if (result.problem != null) {
                val failed = ServiceMessageBuilder.testFailed(test.name).addAttribute("message", result.problem).addAttribute("details", if (result.rerun.isEmpty()) "" else "Rerun: ${result.rerun}")
                if (result.isRefused) failed.addAttribute("error", "true")
                else TestReport.comparison(result.problem)?.let { failed.addAttribute("type", "comparisonFailure").addAttribute("actual", it.actual).addAttribute("expected", it.expected) }
                say(failed.forTest())
            }
        }
        say(ServiceMessageBuilder.testFinished(test.name).forTest())
    }

    /** The tests by their namespaces. A name may have dots of its own, so the code has to tell where it begins. */
    private fun nodes(names: List<String>): Map<Node, Map<String, Node>> {
        val project = configuration.project
        val folder = configuration.workingFolder
        val spaces = HashMap<String, String>()
        for (some in names.chunked(100)) spaces += ReadAction.nonBlocking<Map<String, String>> {
            if (project.isDisposed || DumbService.isDumb(project)) return@nonBlocking emptyMap()
            some.mapNotNull { name -> TestLocator.inFolder(DeclarationIndex.tests(name, project), folder).firstOrNull()?.let { name to it.declaration.container } }.toMap()
        }.executeSynchronously()
        return names.groupBy { spaces[it] ?: SPACE.find(it)?.groupValues?.get(1).orEmpty() }.entries.associate { (space, tests) ->
            val suite = Node(space.ifEmpty { "tests" }, ++lastId, 0, TestUrls.namespace(folder, space))
            suite to tests.associateWith { Node(if (space.isEmpty()) it else it.removePrefix("$space."), ++lastId, suite.id, TestUrls.test(folder, it)) }
        }
    }

    private fun node(message: String, node: Node) = ServiceMessageBuilder(message).addAttribute("name", node.name).addAttribute("nodeId", node.id.toString())
        .addAttribute("parentNodeId", node.parent.toString()).addAttribute("locationHint", node.url)

    private fun say(message: ServiceMessageBuilder) = say("$message\n", ProcessOutputTypes.STDOUT)
    private fun say(text: String, type: Key<*>) = notifyTextAvailable(text, type)

    /** What it prints, after its end. What it says besides, such as about a download, is shown at once. */
    private fun ask(line: GeneralCommandLine): Pair<Int, String> {
        val process = KillableProcessHandler(line)
        val text = StringBuilder()
        var isTooLong = false
        process.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, type: Key<*>) {
                if (ProcessOutputType.isStdout(type)) {
                    if (isTooLong) return
                    text.append(event.text)
                    if (text.length <= MAX_OUTPUT) return
                    isTooLong = true
                    text.setLength(0)
                    say("Blood was stopped, since the tests print more than ${MAX_OUTPUT / 1_000_000} million characters. Run fewer of them at once, or run them in a terminal\n", ProcessOutputTypes.STDERR)
                    process.destroyProcess()
                } else if (ProcessOutputType.isStderr(type)) say(event.text, type)
            }
        })
        current = process
        process.startNotify()
        if (isStopped) process.destroyProcess()
        process.waitFor()
        return (process.exitCode ?: 1) to text.toString()
    }

    /** The thread that waits for `blood` tells about the end. */
    override fun destroyProcessImpl() {
        isStopped = true
        current?.destroyProcess()
    }

    override fun detachProcessImpl() {
        isStopped = true
        current?.detachProcess()
        notifyProcessDetached()
    }

    override fun detachIsDefault(): Boolean = false
    override fun getProcessInput(): OutputStream? = null

    companion object {
        /** All of it has to be in memory, and takes some times as much there. */
        private const val MAX_OUTPUT = 50_000_000
        const val ISSUE = "https://github.com/anomalyco/blood/issues/5811"

        /** All that may be a namespace. */
        private val SPACE = Regex("""^([A-Za-z_]\w*+(?:\.[A-Za-z_]\w*+(?=\.))*+)\.""")
    }
}
