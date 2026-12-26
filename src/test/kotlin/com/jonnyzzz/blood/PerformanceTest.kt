package com.jonnyzzz.blood

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.IdempotenceChecker
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.targets
import com.jonnyzzz.blood.run.SourceLinks
import java.io.File

/**
 * Four times the text may take some four times as long. What takes quadratic time takes 16 times as long, on a slow computer as on a
 * fast one, so the tests compare the times of two sizes.
 */
class PerformanceTest : BasePlatformTestCase() {
    private val examples = File("src/test/testData/blood").walk().filter { it.extension == "blood" }.sorted().joinToString("\n") { it.readText() }

    override fun setUp() {
        super.setUp()
        // Only tests compute cached values again at random, to compare them, and that takes longer the bigger a file is
        IdempotenceChecker.disableRandomChecksUntil(testRootDisposable)
    }

    private fun example(size: Int): String = examples.repeat(size / examples.length + 1).take(size)

    private fun parse(text: String) {
        val definition = LanguageParserDefinitions.INSTANCE.forLanguage(BloodLanguage)
        val builder = PsiBuilderFactory.getInstance().createBuilder(definition, definition.createLexer(project), text)
        assertEquals(text.length, definition.createParser(project).parse(definition.fileNodeType, builder).textLength)
    }

    /** The best of three times in ms, since other programs only ever make it slower. */
    private fun time(action: () -> Unit): Double = (1..3).minOf {
        val start = System.nanoTime()
        action()
        (System.nanoTime() - start) / 1e6
    }

    private fun checkGrowth(what: String, size: Int, limit: Int, growth: Int = 9, action: (Int) -> Unit) {
        val small = time { action(size) }
        val big = time { action(4 * size) }
        println("Checked $what: ${small.toInt()} ms, and ${big.toInt()} ms for four times as much")
        assertTrue("$what takes $big ms", big < limit)
        // Times this short say little about growth
        if (big > 100) assertTrue("$what takes $small ms, and $big ms for four times as much", big < growth * small)
    }

    /** Blood's biggest file has 0.9 MB. */
    fun testBigFile() = checkGrowth("the parser", 750_000, 10_000) { parse(example(it)) }

    fun testBigFileInEditor() {
        var file = 0
        checkGrowth("highlighting", 50_000, 30_000, 12) {
            myFixture.configureByText("a${file++}.blood", example(it))
            myFixture.doHighlighting()
        }
    }

    fun testRepeatedCode() {
        for (seed in listOf(
            "a ", "a.", "a\n", "@a ", "pub ", "let x = a; ", "let x = a\n", "match x { a => ", "a => b, ", "fn f(x: u8) { x }\n", "|a", "r#\"", "\"\${", "{ a, ", "{ a ", "x is A { ", "if x is A { a } ",
            "<", "a<b, ", "enum E { A }\n", "// a\n", "(", "\"a\" ", "impl A for B { }\n",
        )) checkGrowth("'${seed.trim()}'", 50_000, 10_000) { parse(seed.repeat(it / seed.length)) }
    }

    /** Each mention of a name could go over all that stands in front of it. */
    fun testManyNames() {
        for ((what, code) in listOf<Pair<String, (Int) -> String>>(
            "variables" to { n -> "fn f() {\n" + (0..n).joinToString("") { "    let x$it = x${maxOf(0, it - 1)}\n" } + "}\n" },
            "functions" to { n -> (0..n).joinToString("") { "fn f$it(x: u8) { f${maxOf(0, it - 1)}(x) }\n" } },
            "variants" to { n -> "enum E {\n" + (0..n).joinToString("") { "    A$it,\n" } + "}\nfn f(e: E) {\n    match e {\n" + (0..n).joinToString("") { "        .A$it => $it,\n" } + "    }\n}\n" },
            "fields" to { n -> "struct S {\n" + (0..n).joinToString("") { "    a$it: u8,\n" } + "}\nfn f(s: S) {\n    let t = S { " + (0..n).joinToString { "a$it: s.a$it" } + " }\n}\n" },
        )) {
            var file = 0
            checkGrowth(what, 1500, 30_000) {
                // Without the editor, whose own work grows faster than the text
                val names = PsiTreeUtil.findChildrenOfType(myFixture.configureByText("v${file++}.blood", "namespace n$file\n" + code(it)), ReferenceElement::class.java)
                for (name in names) name.references.forEach { reference -> reference.resolve() }
            }
        }
    }

    /** The type of each value depends on that of the one before. */
    fun testLongChains() {
        val start = System.nanoTime()
        val text = "namespace c\nstruct A { a: A }\nfn A.f(a: A) -> A { a }\nfn g(a: A) {\n    a" + ".f().a".repeat(3000) + "\n" + (1..2000).joinToString("") { "    let a = a.f()\n" } + "}\n"
        for (name in PsiTreeUtil.findChildrenOfType(myFixture.configureByText("c.blood", text), ReferenceElement::class.java)) {
            name.reference.resolve()
            Types.of(name)
        }
        val time = (System.nanoTime() - start) / 1_000_000
        println("Checked long chains: $time ms")
        assertTrue("$time ms", time < 20_000)
    }

    /** With nothing in the cache, and with the small stack that a thread of the IDE has. */
    private fun resolveLast(text: String, name: String): List<String?> {
        val last = PsiTreeUtil.findChildrenOfType(myFixture.configureByText("c.blood", text), ReferenceElement::class.java).last { it.text == name }
        var found: Result<List<String?>>? = null
        val thread = Thread(null, { found = runCatching { ReadAction.computeBlocking<List<String?>, Throwable> { targets(last).map { it.path } } } }, "small stack", 512 * 1024)
        val start = System.nanoTime()
        thread.start()
        thread.join()
        val time = (System.nanoTime() - start) / 1_000_000
        println("Resolved the last $name: $time ms")
        assertTrue("$time ms", time < 10_000)
        return found!!.getOrThrow()
    }

    private val types = "namespace c\nstruct A { a: A }\nfn A.f(a: A) -> A { a }\n"

    fun testEndOfLongChain() =
        assertEquals(listOf("c.A.f"), resolveLast(types + "fn g(a: A) {\n    a" + ".a.f()".repeat(3000) + "\n}\n", "f"))

    fun testEndOfManyVariables() =
        assertEquals(listOf("c.A.f"), resolveLast(types + "fn g(a: A) {\n" + "    let a = a.f()\n".repeat(3000) + "}\n", "f"))

    /** The type of each value is written in another file. Introduce Variable needs it while the user waits. */
    fun testChainThroughFiles() {
        for (i in 0..600) myFixture.addFileToProject("chain/f$i.blood", "namespace n\nstruct T$i { v: u64 }\nfn T$i.go(t: T$i) -> T${i + 1} { }\n")
        val lets = (0..500).joinToString("\n") { "    let a${it + 1} = a$it.go()" }
        val file = myFixture.configureByText("a.blood", "namespace n\nfn f(a0: T0) {\n$lets\n    g(a500.v)\n}\n")
        val end = file.text.indexOf("a500.v") + "a500.v".length
        val start = System.nanoTime()
        val expression = Expressions.around(file, TextRange(end - 1, end)).first { it.text == "a500.v" }
        assertNull(expression.problem)
        assertNotNull(Expressions.place(expression).first)
        val time = (System.nanoTime() - start) / 1_000_000
        println("Checked a chain through 500 files: $time ms")
        assertTrue("$time ms", time < 5_000)
    }

    fun testManyAliases() {
        val aliases = (1..3000).joinToString("") { "type B$it = B${it + 1}\n" }
        resolveLast(types + aliases + "fn g(b: B1) { b.f() }\n", "f")
        // Each stands for the other
        assertEquals(emptyList<String>(), resolveLast(types + "type C = D\ntype D = C\nfn g(c: C) { c.zz() }\n", "zz"))
    }

    /** A name that is no variable is looked for among all the variables. */
    fun testManyVariablesAndCalls() {
        val text = "fn work() {}\nfn f() {\n" + (1..5000).joinToString("") { "    let x$it = 0\n" } + "    work()\n".repeat(5000) + "}\n"
        myFixture.configureByText("c.blood", text)
        val start = System.nanoTime()
        myFixture.doHighlighting()
        val time = (System.nanoTime() - start) / 1_000_000
        println("Highlighted many variables and calls: $time ms")
        assertTrue("$time ms", time < 5_000)
    }

    /** Code in the middle of thousands of parameters, and in a function that has them. */
    fun testCompletionWithManyParameters() {
        fun parameters(name: String) = (1..5000).joinToString { "$name$it: u8" }
        for (text in listOf("fn f(${parameters("a")}, c: <caret>u8, ${parameters("b")}) { }", "fn f(${parameters("a")}) { <caret> }")) {
            myFixture.configureByText("c.blood", text)
            val start = System.nanoTime()
            myFixture.complete(CompletionType.BASIC)
            LookupManager.getInstance(project).hideActiveLookup()
            val time = (System.nanoTime() - start) / 1_000_000
            println("Completed with many parameters: $time ms")
            assertTrue("$time ms", time < 4_000)
        }
    }

    /** Hundreds of files declare the same names, and each uses those of another. */
    fun testManyFilesWithTheSameNames() {
        for (number in 0 until 600) myFixture.addFileToProject("p${number / 50}/m$number.blood", """
            namespace p.m$number
            pub struct Item { id: u64, next: p.m${(number * 7 + 1) % 600}.Item }
            pub trait Show { fn show(x: Self) -> str; }
            pub fn new(id: u64) -> Item { Item { id, next: p.m${(number * 7 + 1) % 600}.new(id) } }
            pub fn Item.size(i: Item) -> u64 { i.id }
            impl Show for Item { fn show(x: Item) -> str { "" } }
            fn main() { let i = new(1); i.next.next.size(); i.show(); i.unknown() }
        """.trimIndent())
        myFixture.configureFromTempProjectFile("p3/m170.blood")
        val start = System.nanoTime()
        myFixture.doHighlighting()
        val names = PsiTreeUtil.findChildrenOfType(myFixture.file, ReferenceElement::class.java)
        assertEquals(listOf("p.m${((170 * 7 + 1) % 600 * 7 + 1) % 600}.Item.size"), targets(names.last { it.text == "size" }).map { it.path })
        assertEquals(1, myFixture.findUsages(PsiTreeUtil.findChildrenOfType(myFixture.file, NamedElement::class.java).first { it.name == "new" }).count { it.file == myFixture.file })
        val time = (System.nanoTime() - start) / 1_000_000
        println("Checked many files with the same names: $time ms")
        assertTrue("$time ms", time < 10_000)
    }

    /** Each type depends on several others, and none is known. */
    fun testUnknownTypes() {
        fun last(line: (Int) -> String) = "fn f(a0: Missing, b0: Missing) {\n" + (1..3000).joinToString("\n", transform = line) + "\n a3000.x()\n (a3000 + b0).x()\n}"
        for ((what, text) in listOf(
            "sums" to last { "let a$it = a${it - 1} + a${it - 1} * a${it - 1}" },
            "branches" to last { "let a$it = if c { a${it - 1} } else if d { a${it - 1} } else { a${it - 1} + 1 }" },
            "arms" to last { "let a$it = match c { 1 => a${it - 1}, 2 => a${it - 1} ?? a${it - 1}, _ => 3 }" },
            "arguments" to "fn m<T>(a: T, b: T) -> T {}\n" + last { "let a$it = m(m(a${it - 1}, a${it - 1}), m(a${it - 1}, b0))" },
            "members" to last { "let a$it = (a${it - 1}.x() + a${it - 1}.y()).z()" },
            "lists" to last { "let a$it = [(a${it - 1}, a${it - 1})][0].1" },
            "a long sum" to "fn f(a: Missing) { let s = ${(1..15_000).joinToString(" + ") { "a.x()" }}\n s.x() }",
            "deep brackets" to "fn f(a: Missing) { let s = ${"(".repeat(2000)}a + 1${")".repeat(2000)}\n s.x() }",
            "a long block" to "fn f(a: Missing) { let s = if a { ${"a.x()\n".repeat(15_000)} a } else { 1 }\n s.x() }",
        )) {
            val file = myFixture.configureByText("a.blood", text)
            // The second time, all would be in the IDE's cache
            val start = System.nanoTime()
            PsiTreeUtil.findChildrenOfType(file, ReferenceElement::class.java).forEach { targets(it) }
            val time = (System.nanoTime() - start) / 1_000_000
            println("$what: $time ms")
            assertTrue("$what: $time ms", time < 5_000)
        }
    }

    fun testLongLineWithoutPlace() {
        val line = "a".repeat(200_000) + ".blood:x\n"
        val start = System.nanoTime()
        assertNull(SourceLinks(project, "/").applyFilter(line, line.length))
        val time = (System.nanoTime() - start) / 1_000_000
        assertTrue("$time ms", time < 1_000)
    }
}
