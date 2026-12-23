package com.jonnyzzz.blood.features

import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.hints.codeVision.ReferencesCodeVisionProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.PsiSearchHelper.SearchCostResult
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import java.util.concurrent.atomic.AtomicInteger

/** Shows `3 usages` above a declaration. */
class UsageCounts : ReferencesCodeVisionProvider() {
    override val id: String get() = "com.jonnyzzz.blood.usages"
    override val relativeOrderings: List<CodeVisionRelativeOrdering> get() = emptyList()

    override fun acceptsFile(file: PsiFile): Boolean = file is BloodFile
    override fun acceptsElement(element: PsiElement): Boolean = element is NamedElement && element.kind in COUNTED

    /** Nothing instead of "no usages": the plugin can't follow every name, so there may be some. */
    override fun getHint(element: PsiElement, file: PsiFile): String? {
        val name = (element as? NamedElement)?.name ?: return null
        val scope = GlobalSearchScope.projectScope(element.project)
        // Finding out what each `new` means takes minutes in a large project
        if (PsiSearchHelper.getInstance(element.project).isCheapEnoughToSearch(name, scope, null) == SearchCostResult.TOO_MANY_OCCURRENCES) return null

        val count = AtomicInteger()
        ReferencesSearch.search(element, scope).forEach(Processor { count.incrementAndGet() <= MAX_COUNT })
        return when (val found = count.get()) {
            0 -> null
            1 -> "1 usage"
            in 2..MAX_COUNT -> "$found usages"
            else -> "$MAX_COUNT+ usages"
        }
    }

    private companion object {
        const val MAX_COUNT = 100
        val COUNTED = Kind.entries.filter { it.isType || it == Kind.FUNCTION || it == Kind.CONSTANT }.toSet()
    }
}
