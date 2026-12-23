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
    /** For the word `test`, or for the name of a `main`. */
    fun at(leaf: PsiElement): Command? {
        if (leaf.firstChild != null) return null
        val item = leaf.parent as? NamedElement ?: return null
        val isStart = when (item.kind) {
            Kind.TEST -> leaf.elementType === BloodTokens.KEYWORD && (leaf.text == "test" || leaf.text == "prop")
            Kind.FUNCTION -> item.nameIdentifier === leaf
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
