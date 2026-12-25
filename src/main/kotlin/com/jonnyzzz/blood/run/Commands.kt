package com.jonnyzzz.blood.run

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.intellij.util.execution.ParametersListUtil
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.tool.Toolchain

/** What runs a place in the code. */
class Command(val title: String, val line: String, val folder: VirtualFile)

object Commands {
    /** Whether it runs tests in the usual way. What the user has asked to be printed otherwise stays as it is. */
    fun isForTree(words: List<String>): Boolean = words.size > 1 && words[1] == "test" && words[0].substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe") == "blood" &&
        words.none { it in OWN_OUTPUT || it.startsWith("--format") }

    /** The same command for these tests only, by their whole names. */
    fun forTests(words: List<String>, names: List<String>): List<String> {
        val others = mutableListOf<String>()
        var i = 2
        while (i < words.size) {
            val word = words[i++]
            when {
                word in CHOOSING_BY_VALUE -> i++
                word in CHOOSING || !word.startsWith("-") || CHOOSING_BY_VALUE.any { word.startsWith("$it=") } -> {}
                else -> {
                    others += word
                    if (word in WITH_VALUE && i < words.size) others += words[i++]
                }
            }
        }
        return words.take(2) + names + others
    }

    private val OWN_OUTPUT = setOf("--json", "--list", "--last", "--trace", "--help", "-h")
    private val CHOOSING = setOf("--exact", "--failed", "--all-reaching")
    private val CHOOSING_BY_VALUE = setOf("-k", "--tag", "--skip-tag")
    private val WITH_VALUE = setOf("--seed", "--seeds", "--fuzz", "--replay", "--trials", "--shrink-probes", "--engine", "--timeout", "--slowest", "--db", "--slot", "--color")

    /** For the word `test`, for the name of a `main`, or for the namespace of a file with tests. */
    fun at(leaf: PsiElement): Command? {
        if (leaf.firstChild != null) return null
        val item = leaf.parent as? NamedElement ?: return null
        val isStart = when (item.kind) {
            Kind.TEST -> leaf.elementType === BloodTokens.KEYWORD && (leaf.text == "test" || leaf.text == "prop")
            Kind.FUNCTION, Kind.NAMESPACE -> item.nameIdentifier === leaf
            else -> false
        }
        return if (isStart) of(item) else null
    }

    /** For the test or the `main` around a place. */
    fun around(element: PsiElement): Command? {
        if (element is BloodFile) return ofFile(element)
        val item = generateSequence(element) { it.parent }.takeWhile { it !is BloodFile }.lastOrNull() as? NamedElement ?: return null
        return of(item)
    }

    private fun of(item: NamedElement): Command? {
        val (root, path) = place(item) ?: return null
        val name = item.name ?: return null
        return when (item.kind) {
            Kind.TEST -> Command("Test ${name.take(60)}", command("test", path, *(if (name.startsWith("-")) arrayOf("-k=$name") else arrayOf("-k", name)), "--exact"), root)
            Kind.FUNCTION -> if (name == "main" && item.owners.isEmpty() && item.parent is BloodFile && item.container.isNotEmpty()) Command("Run ${item.path}", command("run", item.path), root) else null
            Kind.NAMESPACE -> ofFile(item.containingFile as BloodFile)
            else -> null
        }
    }

    private fun ofFile(file: BloodFile): Command? {
        val (root, path) = place(file) ?: return null
        if (file.children.none { it is NamedElement && it.kind == Kind.TEST }) return null
        return Command("Tests in ${file.name}", command("test", path), root)
    }

    private fun place(element: PsiElement): Pair<VirtualFile, String>? {
        val file = element.containingFile.originalFile.virtualFile ?: return null
        val root = Toolchain.root(file) ?: return null
        return root to (Toolchain.argument(file, root) ?: return null)
    }

    private fun command(vararg words: String) = ParametersListUtil.join("blood", *words)
}
