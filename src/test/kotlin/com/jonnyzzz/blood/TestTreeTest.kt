package com.jonnyzzz.blood

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.openapi.components.service
import com.intellij.psi.util.PsiTreeUtil
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.run.CachedTests
import com.jonnyzzz.blood.run.SourceRunMarkers
import com.jonnyzzz.blood.run.Commands
import com.jonnyzzz.blood.run.SourceRunConfiguration
import com.jonnyzzz.blood.run.SourceRunConfigurationType
import com.jonnyzzz.blood.run.TestProcess
import com.jonnyzzz.blood.run.TestReport
import com.jonnyzzz.blood.run.TestUrls
import java.nio.file.Files
import java.nio.file.Path

/** The tree of tests, with a script in place of `blood`. */
class TestTreeTest : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    private val folder get() = myFixture.tempDirPath

    private fun choice(name: String, stop: String?, more: String = "", refusal: String = "") =
        """{"name":"$name","refusal":"$refusal","observation":${if (stop == null) "null" else """{"stop":"$stop","detail":"","rerun":"","stdout":"","stderr":""$more}"""}}"""

    private fun report(vararg choices: String, refusals: String = "", code: Int = 0) = """{"choices":[${choices.joinToString(",")}],"refusals":[$refusals],"exit_code":$code}"""

    /** Prints [listed] for `--list` and [result] otherwise, and writes down what it was asked. */
    private fun stub(listed: String, result: String, before: String = "", code: Int = 0): SourceRunConfiguration {
        Files.writeString(Path.of(folder, "listed"), listed)
        Files.writeString(Path.of(folder, "result"), result)
        val blood = Files.writeString(Path.of(folder, "blood"), "#!/bin/sh\necho \"$@\" >> asked\ncase \"$*\" in *--list*) cat listed;; *) $before cat result; exit $code;; esac\n")
        assertTrue(blood.toFile().setExecutable(true))
        val configuration = SourceRunConfigurationType().configurationFactories.single().createTemplateConfiguration(project) as SourceRunConfiguration
        configuration.name = "Tests"
        configuration.command = "$blood test ."
        configuration.folder = folder
        return configuration
    }

    private fun environment(configuration: SourceRunConfiguration): ExecutionEnvironment = ExecutionEnvironmentBuilder(project, DefaultRunExecutor.getRunExecutorInstance()).runProfile(configuration).build()

    private fun run(configuration: SourceRunConfiguration, check: (SMTRunnerConsoleView) -> Unit) {
        val environment = environment(configuration)
        val result = configuration.getState(environment.executor, environment).execute(environment.executor, environment.runner)!!
        val console = result.executionConsole as SMTRunnerConsoleView
        try {
            result.processHandler.startNotify()
            PlatformTestUtil.waitWithEventsDispatching("It didn't end", { result.processHandler.isProcessTerminated && !root(console).isInProgress }, 20)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            check(console)
        } finally {
            Disposer.dispose(console)
        }
    }

    private fun root(console: SMTRunnerConsoleView): SMTestProxy.SMRootTestProxy = console.resultsViewer.testsRootNode

    private fun tree(node: SMTestProxy): String = node.children.joinToString(", ") { child ->
        child.name + (if (child.isSuite) "(" + tree(child) + ")" else if (child.isIgnored) " ignored" else if (child.isPassed) " passed" else if (child.isDefect) " failed" else " unknown")
    }

    private fun asked() = Files.readAllLines(Path.of(folder, "asked"))

    fun testCachedTests() {
        if (SystemInfo.isWindows) return
        myFixture.addFileToProject("package.blood", "Package { name: \"c\" }\n")
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("c.blood", "namespace c\ntest \"old\" { }\ntest \"new\" { }\n").virtualFile)
        fun cached(name: String, isCached: Boolean) = choice(name, "Complete").dropLast(1) + ""","cached":$isCached}"""
        fun icons(): List<javax.swing.Icon?> = PsiTreeUtil.findChildrenOfType(myFixture.file, NamedElement::class.java).filter { it.kind == Kind.TEST }.map { SourceRunMarkers().getInfo(PsiTreeUtil.getDeepestFirst(it))?.icon ?: SourceRunMarkers().getInfo(it.nameIdentifier!!)?.icon }
        val listed = report(choice("c.old", null), choice("c.new", null))
        run(stub(listed, report(cached("c.old", true), cached("c.new", false)))) { console ->
            assertEquals("c(old passed, new passed)", tree(root(console)))
            assertEquals(listOf(true, false), root(console).allTests.filter { it.isLeaf }.map { TestUrls.test(folder, "c." + it.name) in project.service<CachedTests>() })
        }
        assertSame(SourceRunMarkers.CACHED, icons()[0])
        assertNotSame(SourceRunMarkers.CACHED, icons()[1])
        // It runs again after a change
        run(stub(listed, report(cached("c.old", false), cached("c.new", true)))) { }
        assertNotSame(SourceRunMarkers.CACHED, icons()[0])
        assertSame(SourceRunMarkers.CACHED, icons()[1])
        // As after the project is opened again
        val saved = com.intellij.util.xmlb.XmlSerializer.serialize(project.service<CachedTests>().state)
        val loaded = CachedTests().apply { loadState(com.intellij.util.xmlb.XmlSerializer.deserialize(saved, CachedTests.Saved::class.java)) }
        assertEquals(listOf(false, true), listOf("c.old", "c.new").map { TestUrls.test(folder, it) in loaded })
    }

    fun testTree() {
        if (SystemInfo.isWindows) return
        // One name with a dot, which only the code can tell from a namespace
        myFixture.addFileToProject("a.blood", "namespace p.r#test\ntest \"a.b works\" { }\ntest \"no\" { }\ntest \"bad\" { }\ntest \"differs\" { }\n")
        val listed = arrayOf("p.test.a.b works", "p.test.no", "p.test.differs", "p.test.bad", "q.later").map { choice(it, null) }.toTypedArray()
        val result = report(choice("p.test.a.b works", "Complete"), choice("p.test.no", "Failed", ""","detail":"a.blood:3: 1 != 2\n'|]\n","stderr":"seen""""),
            choice("p.test.differs", "Failed", ""","detail":"blood failure: assert failed in p:p.test.differs (a.blood:5)\n\"'a|'\" != \"b\"\n""""),
            choice("p.test.bad", null, refusal = "no such name"), choice("q.later", null), code = 1)
        run(stub(report(*listed), result, code = 1)) { console ->
            assertEquals("p.test(a.b works passed, no failed, differs failed, bad failed), q(later ignored)", tree(root(console)))
            assertEquals(5, console.resultsViewer.totalTestCount)
            assertEquals(listOf("test . --list --json", "test . --json"), asked())
            val tests = root(console).allTests.filterIsInstance<SMTestProxy>()
            assertTrue(tests.single { it.name == "no" }.errorMessage!!.contains("1 != 2\n'|]"))
            assertNull(tests.single { it.name == "no" }.diffViewerProvider)
            assertEquals("'a|' to b", tests.single { it.name == "differs" }.diffViewerProvider!!.run { "$right to $left" })
            val scope = com.intellij.psi.search.GlobalSearchScope.allScope(project)
            fun at(name: String) = tests.single { it.name == name }.getLocation(project, scope)?.psiElement as NamedElement?
            assertEquals("a.b works", at("a.b works")!!.name)
            assertEquals("p.test", at("p.test")!!.name)
            assertNull(at("later"))
        }
    }

    /** The code may change after the list. */
    fun testNotListed() {
        if (SystemInfo.isWindows) return
        run(stub(report(choice("p.a", null)), report(choice("p.a", "Complete"), choice("p.b", "Failed"), code = 1), code = 1)) { console ->
            assertEquals("p(a passed), p(b failed)", tree(root(console)))
        }
    }

    /** The IDE would run out of memory. */
    fun testEndlessOutput() {
        if (SystemInfo.isWindows) return
        val configuration = stub(report(choice("p.a", null)), "", "exec yes 0123456789012345678901234567890123456789012345678901234567890123456789;")
        val text = StringBuffer()
        val process = TestProcess(configuration, configuration.words())
        process.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, type: Key<*>) { text.append(event.text) }
        })
        process.startNotify()
        PlatformTestUtil.waitWithEventsDispatching("It didn't end", { process.isProcessTerminated }, 60)
        assertTrue(text.toString(), "Blood was stopped" in text)
        assertTrue(text.length < 10_000)
    }

    /** While Blood runs, the names are there already, and why there is nothing else. */
    fun testWhileRunning() {
        if (SystemInfo.isWindows) return
        val configuration = stub(report(choice("p.a", null)), report(choice("p.a", "Complete")), "while [ ! -e go ]; do sleep 0.05; done;")
        val text = StringBuffer()
        val process = TestProcess(configuration, configuration.words())
        process.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, type: Key<*>) { text.append(event.text) }
        })
        process.startNotify()
        PlatformTestUtil.waitWithEventsDispatching("It doesn't say why it is silent", { TestProcess.ISSUE in text }, 20)
        assertTrue("suiteTreeNode name='a'" in text)
        assertFalse("testStarted " in text)
        Files.writeString(Path.of(folder, "go"), "")
        PlatformTestUtil.waitWithEventsDispatching("It didn't end", { process.isProcessTerminated }, 20)
        assertTrue("testFinished name='a'" in text)
    }

    fun testStop() {
        if (SystemInfo.isWindows) return
        val configuration = stub(report(choice("p.a", null)), "", "touch started; exec sleep 60;")
        val process = TestProcess(configuration, configuration.words())
        process.startNotify()
        PlatformTestUtil.waitWithEventsDispatching("It didn't start", { Files.exists(Path.of(folder, "started")) }, 20)
        process.destroyProcess()
        PlatformTestUtil.waitWithEventsDispatching("It didn't stop", { process.isProcessTerminated }, 20)
    }

    /** Code with an error has no tests to list, and an unknown answer is shown as it is. */
    fun testNoTree() {
        if (SystemInfo.isWindows) return
        for ((answer, shown) in listOf(report(refusals = """{"name":"request","why":"a.blood:1:1: no"}""", code = 2) to "a.blood:1:1: no", "what is --json?" to "what is --json?")) {
            Files.deleteIfExists(Path.of(folder, "asked"))
            val configuration = stub(answer, "")
            val text = StringBuffer()
            val process = TestProcess(configuration, configuration.words())
            process.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, type: Key<*>) { text.append(event.text) }
            })
            process.startNotify()
            PlatformTestUtil.waitWithEventsDispatching("It didn't end", { process.isProcessTerminated }, 20)
            assertTrue(text.toString(), shown in text)
            assertEquals(1, asked().size)
        }
    }

    fun testReport() {
        for (other in listOf("", "null", "[]", "3", "{", "{}", """{"choices":3}""", """{"choices":[3]}""", """{"choices":[{}],"exit_code":"x"}""")) assertNull(other, TestReport.parse(other))
        val timeout = TestReport.parse(report(choice("a", "Timeout")))!!.tests.single().result!!
        assertEquals("Timeout", timeout.problem)
    }

    /** With the messages of Blood 0.0.23 and 0.0.26. */
    fun testComparison() {
        val head = "blood failure: assert failed in eq:eq.t (a.blood:12)\n"
        fun parts(problem: String) = TestReport.comparison(problem)?.let { it.actual to it.expected }
        assertEquals("3" to "4", parts("${head}3 != 4"))
        assertEquals("3" to "4", parts("printed 1 != 2\n${head}3 != 4\n"))
        assertEquals("a != b" to "c", parts("$head\"a != b\" != \"c\"\n"))
        assertEquals("one\ntwo\n" to "one\nthree\n", parts("$head\"one\ntwo\n\" != \"one\nthree\n\"\n"))
        assertEquals("" to "c", parts("$head\"expect: \" != \"expect: c\""))
        assertEquals("expect: a" to "c", parts("$head\"expect: a\" != \"c\""))
        for (other in listOf(head, "", "1 != 2", "${head}3 >= 2", "${head}3 == 3", "$head\"a\" != \"b\" != \"c\"", "$head\"", "${head}1 != 2 != 3", "blood trap: 1 != 2",
            "${head}expect mismatch at a.blood:25:\n--- expected\n+++ actual\n@@ -1 +1 @@\n-a != b\n+c")) assertNull(other, parts(other))
    }

    fun testCommands() {
        fun isForTree(command: String) = Commands.isForTree(command.split(" "))
        for (command in listOf("blood test", "blood test a.blood -k x --exact", "/x/bin/blood test .", "C:\\x\\blood.exe test .")) assertTrue(command, isForTree(command))
        for (command in listOf("blood", "blood run test", "echo test", "blood test --json", "blood test --list", "blood test --format=tty", "blood test --trace x")) assertFalse(command, isForTree(command))
        assertEquals("blood test p.a p.b --release --seed 3 -x", Commands.forTests("blood test src/a.blood -k one --exact --release --tag=slow --seed 3 --skip-tag big -x".split(" "), listOf("p.a", "p.b")).joinToString(" "))
        assertEquals("blood-test:///p::a.b", TestUrls.test("/p", "a.b"))
    }
}
