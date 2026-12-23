package com.jonnyzzz.blood

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.title
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random

/** Code is broken most of the time that it is typed, and none of that may fail, lose text or hang. */
class BrokenInputTest : BasePlatformTestCase() {
    private val examples = File("src/test/testData/blood").walk().filter { it.extension == "blood" }.sorted().toList()

    /** On a thread of its own, with a stack like that of the IDE's threads, so that the test ends even if the parser doesn't. */
    private fun <T> within(seconds: Long, what: String, action: () -> T): T {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "broken input").apply { isDaemon = true } }
        val start = System.nanoTime()
        try {
            return executor.submit(Callable(action)).get(seconds, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            throw AssertionError("It takes over $seconds s: $what")
        } catch (e: ExecutionException) {
            throw AssertionError("${e.cause}: $what", e.cause)
        } finally {
            val time = (System.nanoTime() - start) / 1_000_000
            if (time > 1000) println("Checked in $time ms: $what")
            executor.shutdownNow()
        }
    }

    private fun parse(text: String) {
        val definition = LanguageParserDefinitions.INSTANCE.forLanguage(BloodLanguage)
        val tree = ApplicationManager.getApplication().runReadAction(Computable {
            val builder = PsiBuilderFactory.getInstance().createBuilder(definition, definition.createLexer(project), text)
            definition.createParser(project).parse(definition.fileNodeType, builder)
        })
        if (tree.text != text) throw AssertionError("The tree has other text")
    }

    fun testTruncated() {
        for (file in examples) {
            val text = file.readText()
            val step = maxOf(1, text.length / 60)
            within(60, "${file.name}, cut") {
                for (end in 0..text.length step step) {
                    parse(text.substring(0, end))
                    parse(text.substring(end))
                }
            }
        }
    }

    fun testDamaged() {
        val pieces = listOf(
            "(", ")", "{", "}", "[", "]", "\"", "\"\"\"", "'", "\${", "$", "|", "||", "=>", "->", ".", "..", "::", "<", ">", ">>", "@", "@#1", "#!", ";", ",", ":", "=", "\n", "\t",
            "\u0000", "\uD83D", "let ", "match ", "fn ", "impl ", "test ", "is ", "catch {", "for ", "in ", "namespace ", "service ", "r#", "r#\"", "b\"", "0x", "//", "\\", "?",
        )
        for (file in examples) {
            val text = file.readText()
            val random = Random(text.length)
            repeat(80) { round ->
                val damaged = StringBuilder(text)
                repeat(1 + round % 6) {
                    val at = random.nextInt(damaged.length)
                    when (random.nextInt(3)) {
                        0 -> damaged.insert(at, pieces.random(random))
                        1 -> damaged.delete(at, minOf(damaged.length, at + 1 + random.nextInt(30)))
                        else -> damaged.setCharAt(at, damaged[random.nextInt(damaged.length)])
                    }
                }
                within(20, "${file.name}, round $round") { parse(damaged.toString()) }
            }
        }
    }

    private val seeds = listOf(
        "(", "{", "[", ")", "}", "|", "|| ", "|a", "|a|", "\"", "\"\"\"", "\"\${", "\"\${a ", "\"\${\"", "'", "r#\"", "b\"", "$", "@", "@a(", "@a ", "<", "a<", ">>", "fn f(", "fn f<", "fn f() {", "fn a.",
        "impl A {", "impl A for ", "namespace a ", "match x {", "match x { a => ", "a => b, ", "a => b\n", "let x = ", "let (", "let x = a; ", "let x = a\n", "if x is .Some(", "x is A { ", "is ",
        "if a { ", "if a ", "for x in ", "[x for x in ", "loop (", "catch { ", "try { ", "struct A { a: ", "enum E { A { ", "a.", ".a", ".A", "a\n", "a ", "- ", "{ a, ", "{ a => ", "{ (a, ", "test \"a\" {", "pub ",
        "linear ", "service ", "service S { ", "else ", "fails { ", "ensures { r => ", "x: ", "...", ";", ",", "=", "\\", "\u0000", "é", "// a\n", "/// a\n", "1.", "1_",
    )

    /** Each is of some 100 KB, so what takes quadratic time takes too long, and what recurses for each piece fails. */
    fun testExtreme() {
        for (seed in seeds) within(20, "'${seed.trim()}' again and again") { parse(seed.repeat(100_000 / seed.length)) }
        within(20, "a long match") { parse("fn f() { match x { " + "A => 1,\n".repeat(20_000) + "} }") }
        within(20, "a long word") { parse("a".repeat(1_000_000)) }
        within(20, "a long string") { parse("fn f() { \"" + "a ".repeat(500_000)) }
    }

    fun testEditorOnExtremeCode() {
        for ((number, seed) in listOf(
            "a ", "a.", "a\n", ".A(", "let x = a; ", "let x = x\n", "fn f(x: u8) { x }\n", "match x { a => ", "@a ", "{ a => ", "\"\${a ", "enum E { A { ", "if x is .Some(x) && ", "namespace a\nfn f() { f() }\n", "x: ", "[x for x in ",
        ).withIndex()) {
            myFixture.configureByText("a$number.blood", seed.repeat(20_000 / seed.length))
            val start = System.nanoTime()
            myFixture.doHighlighting()
            val time = (System.nanoTime() - start) / 1_000_000
            println("Checked highlighting of '${seed.trim()}': $time ms")
            assertTrue("'${seed.trim()}' takes $time ms", time < 10_000)
        }
    }

    /** All that the editor does with a file, at some places where typing may have come to. */
    fun testEditorOnBrokenCode() {
        for (name in listOf("tour.blood", "concurrency.blood", "memfs.blood", "idioms.blood")) {
            val text = File("src/test/testData/blood/$name").readText()
            myFixture.configureByText(name, text)
            for (part in 1..12) {
                val end = text.length * part / 13
                WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.setText(text.substring(0, end)) }
                myFixture.editor.caretModel.moveToOffset(end)
                val start = System.nanoTime()
                myFixture.doHighlighting()
                myFixture.complete(CompletionType.BASIC)
                LookupManager.getInstance(project).hideActiveLookup()
                val model = (LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(myFixture.file) as TreeBasedStructureViewBuilder).createStructureViewModel(null)
                model.root.children.forEach { it.children }
                Disposer.dispose(model)
                myFixture.breadcrumbsAtCaret
                val seconds = (System.nanoTime() - start) / 1_000_000_000
                assertTrue("$name, cut at $end, takes $seconds s", seconds < 10)
            }
        }
    }

    // What is broken stays where it is

    private fun declarations(text: String): Pair<String, Int> {
        val file = myFixture.configureByText("a.blood", text)
        return file.children.filterIsInstance<NamedElement>().joinToString(" ", transform = ::title) to PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java).size
    }

    fun testItemsAfterBrokenCode() {
        for (body in listOf("let x = (a", "f(a, [b, {", "match a { .Some(x) => ", "if a {", "let", "x.", "f(|a", "a is", "for x in", "a }", "a )", "\"\${b(\"", "struct", "@")) {
            val (names, errors) = declarations("fn first() {\n    $body\n}\n\npub fn A.second(a: u8) -> u8 { a }\n\ntest \"third\" { assert true }\n")
            if ("\"" !in body) assertEquals(body, "first A.second third", names)
            assertTrue("$body: $errors errors", errors < 6)
        }
    }

    fun testErrors() {
        fun errors(text: String) = PsiTreeUtil.findChildrenOfType(myFixture.configureByText("a.blood", text), PsiErrorElement::class.java).map { it.errorDescription }
        assertEquals(listOf("'}' expected"), errors("fn f() {\n    a\n"))
        assertEquals(listOf("Unexpected ')'"), errors("fn f() { a) }"))
        assertEquals(listOf("'fn' is a keyword: write r#fn to name it"), errors("fn fn() {}").take(1))
        assertEquals(listOf("Blood has no block comments: start each line with //"), errors("fn f() { /* a */ }").take(1))
        assertEquals(listOf("The string has no end"), errors("fn f() { \"a }"))
        assertEquals(emptyList<String>(), errors("fn f() { let r#fn = \"\${g { x => x }}\" }"))
    }

    /** Nobody has to indent what is in the braces. */
    fun testUnindentedMembers() {
        for (code in listOf("trait T {\nfn read(x: Self);\nfn go(x: Self);\n}\nfn next() {}\n", "impl T for A {\npub fn read(x: Self) {}\n}\n", "struct A {\npub x: u8\npriv y: u8\n}\n")) {
            val file = myFixture.configureByText("a.blood", code)
            assertEmpty(code, PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
        }
    }

    fun testCommasInTypes() {
        fun names(code: String) = PsiTreeUtil.findChildrenOfType(myFixture.configureByText("a.blood", code), NamedElement::class.java).map { it.name }
        assertEquals(listOf("H", "a", "b"), names("struct H { a: Pair<u8, u8>, b: Map<u8, Vec<Pair<u8, u8>>> }"))
        assertEquals(listOf("f", "a", "b"), names("fn f(a: Pair<u8, u8>, b: u8) {}"))
        assertEquals(listOf("H", "a", "b"), names("struct H { a: bool = 1 < 2, b: u8 }"))
        // One that isn't closed yet
        assertEquals(listOf("H", "a", "b"), names("struct H { a: Pair<u8, b: u8 }"))
    }
}
