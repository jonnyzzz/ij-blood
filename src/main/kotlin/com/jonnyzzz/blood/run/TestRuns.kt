package com.jonnyzzz.blood.run

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.execution.configurations.RunProfileState
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import java.util.concurrent.ConcurrentHashMap

/** The tree of tests. The IDE has it in a plugin of its own, so nothing else may use its classes. */
interface TestRuns {
    fun state(configuration: SourceRunConfiguration, words: List<String>): RunProfileState

    companion object {
        val instance: TestRuns? get() = ApplicationManager.getApplication().getService(TestRuns::class.java)
    }
}

/** What the IDE remembers a test by, to go to it and to show at its icon how it ended. */
object TestUrls {
    const val TEST = "blood-test"
    const val NAMESPACE = "blood-namespace"

    fun test(folder: String, path: String) = "$TEST://$folder::$path"
    fun namespace(folder: String, path: String) = "$NAMESPACE://$folder::$path"
}

/** The tests whose last result is from Blood's cache, by their URLs. The IDE remembers only how a test ended. */
@Service(Service.Level.PROJECT)
@State(name = "BloodCachedTests", storages = [Storage(StoragePathMacros.CACHE_FILE)])
class CachedTests : PersistentStateComponent<CachedTests.Saved> {
    class Saved {
        var urls: MutableList<String> = ArrayList()
    }

    private val urls = ConcurrentHashMap.newKeySet<String>()

    override fun getState(): Saved = Saved().also { it.urls.addAll(urls.sorted()) }

    override fun loadState(state: Saved) {
        urls.clear()
        urls.addAll(state.urls)
    }

    operator fun contains(url: String): Boolean = url in urls

    fun put(url: String, isCached: Boolean) {
        if (isCached) urls.add(url) else urls.remove(url)
    }
}

/** What `blood test --json` says. It is a single object, so there is none before the last test has ended. */
class TestReport(val tests: List<Test>, val refusals: List<String>, val exitCode: Int, val executed: Int? = null) {
    /** [name] has the namespace in front, and [result] is `null` for a test that didn't run. */
    class Test(val name: String, val result: Result?)

    /** [problem] is `null` for a test that passed, and [isRefused] says that the compiler didn't accept it. [isCached] is one that didn't run now, since it passed before with the same code. */
    class Result(val problem: String?, val isRefused: Boolean, val rerun: String, val out: String, val err: String, val isCached: Boolean = false)

    /** The two sides of an `assert a == b` that failed. By convention, the expected one is on the right. */
    class Comparison(val actual: String, val expected: String)

    companion object {
        private const val FAILURE = "blood failure: assert failed in "

        /** Blood says `1 != 2` or `"a" != "b"` behind the line with the place, and nothing for lists and structs. */
        fun comparison(problem: String): Comparison? {
            val start = problem.lastIndexOf(FAILURE)
            if (start < 0 || start > 0 && problem[start - 1] != '\n') return null
            val values = problem.substring(start).substringAfter('\n', "").trimEnd('\n')
            val isText = values.length > 1 && values.startsWith('"') && values.endsWith('"')
            if (!isText && '\n' in values) return null
            // A text may have the sign in it, and then nothing tells which one is meant
            val (actual, expected) = values.split(if (isText) "\" != \"" else " != ").takeIf { it.size == 2 && (isText || it.none(String::isBlank)) } ?: return null
            if (!isText) return Comparison(actual, expected)
            // `std.test.expect` puts this in front of both
            val label = if (actual.startsWith("\"expect: ") && expected.startsWith("expect: ")) "expect: " else ""
            return Comparison(actual.drop(1).removePrefix(label), expected.dropLast(1).removePrefix(label))
        }

        /** `null` if it is something else, such as a message of a version that knows no `--json`. */
        fun parse(text: String): TestReport? = try {
            val report = JsonParser.parseString(text) as? JsonObject
            val choices = report?.getAsJsonArray("choices")
            if (choices == null) null else {
                val tests = choices.map { it.asJsonObject }.map { Test(it.string("name"), result(it)) }
                val names = tests.mapTo(HashSet()) { it.name }
                // Those of a test are with the test
                val refusals = report.getAsJsonArray("refusals")?.map { it.asJsonObject }.orEmpty().filter { it.string("name") !in names }
                    .map { if (it.string("name") == "request") it.string("why") else "${it.string("name")}: ${it.string("why")}" }
                TestReport(tests, refusals, report["exit_code"]?.asInt ?: 0, report["executed"]?.asInt)
            }
        } catch (_: JsonParseException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: ClassCastException) {
            null
        } catch (_: NumberFormatException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

        private fun result(choice: JsonObject): Result? {
            val refusal = choice.string("refusal")
            if (refusal.isNotEmpty()) return Result(refusal, true, "", "", "")
            val seen = choice["observation"] as? JsonObject ?: return null
            val stop = seen.string("stop")
            val problem = if (stop == "Complete") null else seen.string("detail").trimEnd().ifEmpty { stop }
            return Result(problem, false, seen.string("rerun"), seen.string("stdout"), seen.string("stderr"), choice["cached"]?.takeIf { it.isJsonPrimitive }?.asBoolean == true)
        }

        private fun JsonObject.string(name: String): String = this[name]?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    }
}
