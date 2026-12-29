package com.jonnyzzz.blood.tool

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName

/** Errors about a name that the compiler doesn't know. It only says where the expression with it starts. */
internal object UnknownNames {
    private const val MAX_STEPS = 300
    private val UNBOUND = Regex("unbound_name: ([\\w.#]+)(?: is not bound)?(?:; did you mean (.+)\\?)?")
    private val MEMBER = Regex("(?:unknown_field|dot_call): no (?:method )?`\\.?(\\w+)`? .*")
    private val OR = Regex(", (?:or )?| or ")
    private val NAME = Regex("[\\w.#]+")

    /** The name itself, and not the `std` or the variable in front. */
    fun range(message: String, file: PsiFile, offset: Int): TextRange? {
        val first = file.findElementAt(offset)?.parent as? ReferenceElement ?: return null
        UNBOUND.matchEntire(message)?.let { found ->
            val names = found.groupValues[1].split('.')
            val path = generateSequence(first) { name -> next(name)?.takeIf { it.elementType === BloodTokens.DOT }?.let(::next) as? ReferenceElement }.take(names.size).toList()
            return if (path.map { plainName(it.text) } == names.map(::plainName)) TextRange(first.textRange.startOffset, path.last().textRange.endOffset) else null
        }
        val member = MEMBER.matchEntire(message)?.groupValues?.get(1) ?: return null
        return generateSequence<PsiElement>(first) { next(it) }.take(MAX_STEPS)
            .takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT || it.elementType === BloodTokens.QUESTION || it.elementType === BloodElements.BLOCK && it.firstChild.elementType !== BloodTokens.LBRACE }
            .zipWithNext().firstOrNull { (dot, name) -> dot.elementType === BloodTokens.DOT && plainName(name.text) == member }?.second?.textRange
    }

    /** The names that the compiler suggests. */
    fun suggested(message: String): List<String> = UNBOUND.matchEntire(message)?.groupValues?.get(2)?.split(OR).orEmpty().filter(NAME::matches)
}

/** Puts the [name] that the compiler suggests in place of the one that it doesn't know, which starts at [offset]. */
class UseName(private val message: String, private val name: String, private val offset: () -> Int?) : IntentionAction, PriorityAction {
    override fun getText(): String = "Change to '$name'"
    override fun getFamilyName(): String = "Change to a name that exists"
    override fun startInWriteAction(): Boolean = true
    override fun getPriority(): PriorityAction.Priority = PriorityAction.Priority.HIGH
    private fun range(file: PsiFile?): TextRange? = offset()?.let { UnknownNames.range(message, file ?: return null, it) }
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = range(file) != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val range = range(file) ?: return
        val document = file!!.viewProvider.document ?: return
        val isNear = Paths.parent(name).let { it.isNotEmpty() && it == file.findElementAt(range.startOffset)?.let(Paths::namespace) }
        document.replaceString(range.startOffset, range.endOffset, if (isNear) name.substringAfterLast('.') else name)
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }
}
