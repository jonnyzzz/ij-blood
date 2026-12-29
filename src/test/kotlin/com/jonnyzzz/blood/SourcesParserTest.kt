package com.jonnyzzz.blood

import com.intellij.lang.ASTNode
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ForkJoinPool
import kotlin.io.path.name
import kotlin.io.path.readText

/** Runs the parser on Blood's sources: it may find no errors, and has to find each declaration at the start of a line. */
class SourcesParserTest : BasePlatformTestCase() {
    fun testParser() {
        val files = Sources.files
        val times = ConcurrentHashMap<Path, Long>()
        val pool = ForkJoinPool(6)
        val problems = pool.submit(Callable {
            files.parallelStream().map { file ->
                val text = file.readText()
                val start = System.nanoTime()
                val tree = ApplicationManager.getApplication().runReadAction(Computable { parse(text) })
                times[file] = (System.nanoTime() - start) / 1_000_000
                problem(tree, text, file.name == "package.blood" || file.name == "workspace.blood" || file.parent.name == "migrations")?.let { "$file: $it" }
            }.filter { it != null }.toList()
        }).get()
        pool.shutdown()
        println("Checked ${files.size} files with the parser, ${problems.size} with problems")
        times.entries.sortedByDescending { it.value }.take(5).forEach { println("Checked slowest ${it.value} ms ${it.key}") }
        problems.forEach { println("PROBLEM $it") }
        assertEmpty(problems.filterNot { Sources.isBroken(it!!) })
    }

    private fun parse(text: String): ASTNode {
        val definition = LanguageParserDefinitions.INSTANCE.forLanguage(BloodLanguage)
        val builder = PsiBuilderFactory.getInstance().createBuilder(definition, definition.createLexer(null), text)
        return definition.createParser(null).parse(definition.fileNodeType, builder).also(::expand)
    }

    /** Reads the tree, which is lazy. */
    private fun expand(node: ASTNode) {
        node.getChildren(null)
    }

    private fun problem(tree: ASTNode, text: String, isManifest: Boolean): String? {
        val nodes = ArrayDeque<ASTNode>(listOf(tree))
        val items = mutableSetOf<Int>()
        while (nodes.isNotEmpty()) {
            val node = nodes.removeLast()
            fun here(what: String): String {
                val line = text.lastIndexOf('\n', (node.startOffset - 1).coerceAtLeast(0)) + 1
                return "$what at line ${text.substring(0, node.startOffset).count { it == '\n' } + 1}: '${text.substring(line).lineSequence().first().take(110)}'"
            }
            if (node.elementType === TokenType.ERROR_ELEMENT) return here((node as? PsiErrorElement)?.errorDescription ?: "error")
            if (node.treeParent === tree) {
                items.add(node.startOffset)
                if (!isManifest && (node.elementType === BloodElements.REFERENCE || node.elementType === BloodElements.BLOCK)) return here("code outside of declarations")
            }
            // An `impl` has functions, and not only their code
            if (node.elementType === BloodTokens.KEYWORD && node.text == "fn" && node.treeNext?.text?.startsWith("(") != true && node.treeParent.elementType === BloodElements.BLOCK && node.treeParent.treeParent.elementType !== BloodElements.BLOCK) return here("function in code")
            nodes.addAll(node.getChildren(null))
        }
        for (start in ITEM.findAll(text).map { it.range.first }) if (start !in items) {
            // In a string of several lines, or behind attributes
            val leaf = tree.findLeafElementAt(start) ?: continue
            if (leaf.elementType in BloodTokens.STRINGS) continue
            var top: ASTNode = leaf
            while (top.treeParent !== tree) top = top.treeParent
            if (!text.substring(top.startOffset, start).lines().all { it.isBlank() || it.startsWith("@") || it.startsWith("//") || it.startsWith(" ") || it.startsWith(")") || it.startsWith("]") })
                return "missed declaration at line ${text.substring(0, start).count { it == '\n' } + 1}: '${text.substring(start).lineSequence().first().take(110)}'"
        }
        return null
    }

    private companion object {
        val ITEM = Regex("(?m)^(?:pub |priv )?(?:fn|struct|enum|const|namespace|test|type|trait|impl|service|layer|linear|extern) ?.*$")
    }
}
