package com.jonnyzzz.blood.features

import com.intellij.lang.refactoring.RefactoringSupportProvider
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.changeSignature.ChangeSignatureHandler
import com.intellij.refactoring.safeDelete.NonCodeUsageSearchInfo
import com.intellij.refactoring.safeDelete.SafeDeleteProcessor
import com.intellij.refactoring.safeDelete.SafeDeleteProcessorDelegateBase
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteReferenceSimpleDeleteUsageInfo
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.implementedTrait
import com.jonnyzzz.blood.psi.stringValue
import com.jonnyzzz.blood.tool.Toolchain

/** Not for a variable, whose value may matter, nor for a namespace, which has all that follows. */
private fun isDeletable(element: PsiElement): Boolean = element is NamedElement && !element.kind.isLocal && element.kind != Kind.NAMESPACE

/** Whether the package starts with it. `package.blood` has its path as a text, so that is no mention of it. */
internal fun isEntry(element: PsiElement): Boolean {
    if (element !is NamedElement || element.kind != Kind.FUNCTION) return false
    val file = element.containingFile.originalFile.virtualFile ?: return false
    val manifest = Toolchain.root(file)?.findChild("package.blood")?.let(element.manager::findFile) ?: return false
    val path = element.path
    return PsiTreeUtil.collectElements(manifest) { it.elementType === BloodElements.STRING_LITERAL }.any { stringValue(it.text) == path }
}

class SourceRefactoringSupport : RefactoringSupportProvider() {
    override fun isSafeDeleteAvailable(element: PsiElement): Boolean = isDeletable(element)
    override fun getIntroduceVariableHandler(): RefactoringActionHandler = IntroduceVariable()
    override fun getExtractMethodHandler(): RefactoringActionHandler = ExtractFunction()
    override fun getChangeSignatureHandler(): ChangeSignatureHandler = ChangeSignature()
}

class SafeDelete : SafeDeleteProcessorDelegateBase() {
    override fun handlesElement(element: PsiElement): Boolean = isDeletable(element)

    override fun getElementsToSearch(element: PsiElement, module: Module?, allElementsToDelete: Collection<PsiElement>): Collection<PsiElement> = listOf(element)
    override fun getAdditionalElementsToDelete(element: PsiElement, allElementsToDelete: Collection<PsiElement>, askUser: Boolean): Collection<PsiElement>? = null

    override fun findUsages(element: PsiElement, allElementsToDelete: Array<out PsiElement>, result: MutableList<in UsageInfo>): NonCodeUsageSearchInfo {
        fun isInside(place: PsiElement) = allElementsToDelete.any { SafeDeleteProcessor.isInside(place, it) }
        ReferencesSearch.search(element).forEach { reference ->
            if (!isInside(reference.element)) result.add(SafeDeleteReferenceSimpleDeleteUsageInfo(reference.element, element, false))
        }
        return NonCodeUsageSearchInfo(::isInside, element)
    }

    override fun findConflicts(element: PsiElement, allElementsToDelete: Array<out PsiElement>, usages: Array<out UsageInfo>, conflicts: MultiMap<PsiElement, String>) {
        if (isEntry(element)) conflicts.putValue(element, "package.blood says that the package starts with ${(element as NamedElement).path}")
        val owner = element.parent?.parent ?: return
        val needed = when (owner.elementType) {
            BloodElements.IMPL -> "The trait ${implementedTrait(owner) ?: return}"
            BloodElements.LAYER -> "The service of ${(owner as NamedElement).name}"
            else -> return
        }
        conflicts.putValue(element, "$needed may need ${(element as NamedElement).name}")
    }

    override fun preprocessUsages(project: Project, usages: Array<out UsageInfo>): Array<out UsageInfo> = usages
    override fun prepareForDeletion(element: PsiElement) {}

    override fun isToSearchInComments(element: PsiElement): Boolean = false
    override fun setToSearchInComments(element: PsiElement, enabled: Boolean) {}
    override fun isToSearchForTextOccurrences(element: PsiElement): Boolean = false
    override fun setToSearchForTextOccurrences(element: PsiElement, enabled: Boolean) {}
}
