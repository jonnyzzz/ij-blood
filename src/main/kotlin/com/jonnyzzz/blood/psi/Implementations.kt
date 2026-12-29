package com.jonnyzzz.blood.psi

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens

/** What a trait or a service declares, and the functions of an `impl` or a `layer` that implement it. */
object Implementations {
    /** The trait, service, `impl` or `layer` that has [function] in its braces. */
    fun holder(function: PsiElement): PsiElement? =
        function.parent?.parent?.takeIf { it.elementType.let { type -> type === BloodElements.TRAIT || type === BloodElements.SERVICE || type === BloodElements.IMPL || type === BloodElements.LAYER } }

    /** The mentions of the trait of an `impl`, or of the services of a `layer`. */
    fun contracts(holder: PsiElement): List<ReferenceElement> = when (holder.elementType) {
        BloodElements.IMPL -> listOfNotNull(implementedTraitMention(holder))
        BloodElements.LAYER -> services(holder)
        else -> emptyList()
    }

    /** `S` and `b.T` in `layer L(x: u8): S, b.T needs { .. } { .. }`. */
    private fun services(layer: PsiElement): List<ReferenceElement> {
        val found = mutableListOf<ReferenceElement>()
        var isBehindColon = false
        var angles = 0
        for (part in generateSequence(layer.firstChild) { it.nextSibling }) {
            when (part.elementType) {
                BloodTokens.COLON -> isBehindColon = true
                BloodTokens.LT -> angles++
                BloodTokens.GT -> angles--
                BloodTokens.GT_GT -> angles -= 2
                BloodTokens.KEYWORD, BloodTokens.EQ, BloodTokens.SEMICOLON -> if (isBehindColon) break
                BloodElements.BLOCK -> if (isBehindColon) break
                BloodElements.REFERENCE -> if (isBehindColon && angles == 0) {
                    // Of a path, the last name is the service
                    if (back(part).elementType === BloodTokens.DOT) found.removeLastOrNull()
                    found.add(part as ReferenceElement)
                }
            }
        }
        return found
    }

    /** The functions with the [name] in the braces of [holder]. */
    private fun functions(holder: PsiElement, name: String?): List<NamedElement> =
        BloodScope.body(holder)?.children.orEmpty().filterIsInstance<NamedElement>().filter { it.kind == Kind.FUNCTION && it.name == name }

    /** The layer whose parameter or `let` [variable] is, and not one of its functions'. */
    fun layerOf(variable: PsiElement): PsiElement? =
        generateSequence(variable.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it is NamedElement }?.takeIf { it.elementType === BloodElements.LAYER }

    /** What [layer] has with that [name]: its functions, parameters and `let`s share their names. */
    fun inLayer(layer: PsiElement, name: String): List<NamedElement> =
        functions(layer, name) + PsiTreeUtil.findChildrenOfType(layer, NamedElement::class.java).filter { it.kind == Kind.BINDING && it.name == name && layerOf(it) == layer }

    /** What declares [function]: itself in a trait or a service, or what it implements. */
    fun declared(function: NamedElement): List<NamedElement> {
        val holder = holder(function) ?: return emptyList()
        if (holder is NamedElement && holder.kind != Kind.LAYER) return listOf(function)
        return contracts(holder).flatMap(::targets).filter { it.kind == Kind.TRAIT || it.kind == Kind.SERVICE }.flatMap { functions(it, function.name) }
    }

    /**
     * All in the project that implement [declared], a function of a trait or a service. They have its name, and the index knows
     * those at once, while a trait such as `Eq` may have mentions in thousands of files.
     */
    fun of(declared: NamedElement, scope: GlobalSearchScope = GlobalSearchScope.projectScope(declared.project)): List<NamedElement> {
        val contract = holder(declared) ?: return emptyList()
        val name = declared.name ?: return emptyList()
        return DeclarationIndex.named(name, scope) { it.kind == Kind.FUNCTION }.mapNotNull { place ->
            ProgressManager.checkCanceled()
            place.element(declared.manager)?.takeIf { function -> holder(function)?.let(::contracts).orEmpty().any { contract in targets(it) } }
        }
    }

    /** The `impl`s of a trait or the layers of a service that have at least one of its functions. Others can only be found by reading all code. */
    fun ofContract(contract: NamedElement, scope: GlobalSearchScope): Set<PsiElement> =
        BloodScope.body(contract)?.children.orEmpty().filterIsInstance<NamedElement>().filter { it.kind == Kind.FUNCTION }.flatMap { of(it, scope) }.mapNotNullTo(linkedSetOf(), ::holder)

    /** [function] with all that have to have the same name. A library can't be changed, so it isn't a part of that. */
    fun family(function: NamedElement): Set<NamedElement> {
        val family = linkedSetOf(function)
        for (declared in declared(function)) if (isInProject(declared)) {
            family.add(declared)
            family.addAll(of(declared))
        }
        return family
    }

    fun isInProject(element: PsiElement): Boolean {
        val file = element.containingFile?.originalFile?.virtualFile ?: return false
        return ProjectFileIndex.getInstance(element.project).isInContent(file)
    }

    /** A search may take long, and the IDE asks for some of them on its main thread. */
    fun <T> search(element: PsiElement, find: () -> T): T =
        if (ApplicationManager.getApplication().isDispatchThread) ActionUtil.underModalProgress(element.project, "Looking for Implementations", find) else find()
}
