package com.jonnyzzz.blood.features

import com.intellij.codeInsight.TargetElementEvaluatorEx2
import com.intellij.lang.cacheBuilder.DefaultWordsScanner
import com.intellij.lang.cacheBuilder.WordsScanner
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.lang.refactoring.NamesValidator
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodLexer
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.FieldReference
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets
import com.jonnyzzz.blood.psi.title

class SourceUsagesProvider : FindUsagesProvider {
    override fun getWordsScanner(): WordsScanner =
        DefaultWordsScanner(BloodLexer(), TokenSet.create(BloodTokens.IDENTIFIER), BloodTokens.COMMENTS, BloodTokens.STRINGS)

    // Nothing can mention a test
    override fun canFindUsagesFor(element: PsiElement): Boolean = element is NamedElement && element.kind != Kind.TEST
    override fun getHelpId(element: PsiElement): String? = null
    override fun getType(element: PsiElement): String = (element as? NamedElement)?.kind?.title.orEmpty()
    override fun getDescriptiveName(element: PsiElement): String = (element as? NamedElement)?.let(::title).orEmpty()
    override fun getNodeText(element: PsiElement, useFullName: Boolean): String = getDescriptiveName(element)
}

class BloodNamesValidator : NamesValidator {
    override fun isKeyword(name: String, project: Project?): Boolean = !isIdentifier(name, project)
    override fun isIdentifier(name: String, project: Project?): Boolean {
        val lexer = BloodLexer()
        lexer.start(name)
        return lexer.tokenType === BloodTokens.IDENTIFIER && lexer.tokenEnd == name.length
    }
}

/** At the `x` of the pattern `Point { x }`, the variable is meant, and not the field that it is a mention of. */
class SourceTargets : TargetElementEvaluatorEx2() {
    override fun getElementByReference(reference: PsiReference, flags: Int): PsiElement? = (reference as? FieldReference)?.element as? NamedElement
}

/** A namespace is in many files, and a test's name is a text. */
class RenameVeto : Condition<PsiElement> {
    override fun value(element: PsiElement): Boolean = element is NamedElement && (element.kind == Kind.NAMESPACE || element.kind == Kind.TEST)
}

/** Says what else has to change with a declaration, or may be changed by mistake. */
class RenameDeclaration : RenamePsiElementProcessor() {
    override fun canProcessElement(element: PsiElement): Boolean = element is NamedElement && element.kind != Kind.BINDING && element.kind != Kind.TYPE_PARAMETER

    /** The plugin infers types only in simple cases, so a mention may be of something else with that name. */
    override fun findCollisions(element: PsiElement, newName: String, allRenames: Map<out PsiElement, String>, result: MutableList<UsageInfo>) {
        val collisions = result.mapNotNull { usage ->
            val mention = usage.element as? ReferenceElement ?: return@mapNotNull null
            // The `x` of `P { x }` means a variable and a field, and both are right
            val other = targets(mention).takeIf { element in it }?.firstOrNull { it != element } ?: return@mapNotNull null
            object : UnresolvableCollisionUsageInfo(mention, element) {
                override fun getDescription(): String = "'${mention.text}' may also mean ${other.path}, and would be renamed"
            }
        }
        result.addAll(collisions)
    }

    override fun findExistingNameConflicts(element: PsiElement, newName: String, conflicts: MultiMap<PsiElement, String>) {
        if ((element as NamedElement).kind != Kind.FUNCTION || plainName(newName) == element.name) return
        when (element.parent?.parent.elementType) {
            BloodElements.IMPL -> conflicts.putValue(element, "If the trait declares ${element.name}, it has to be renamed there too")
            BloodElements.LAYER -> conflicts.putValue(element, "If the service declares ${element.name}, it has to be renamed there too")
            BloodElements.TRAIT, BloodElements.SERVICE -> conflicts.putValue(element, "What implements ${element.name} isn't renamed with it")
        }
        if (isEntry(element)) conflicts.putValue(element, "package.blood says that the package starts with ${element.path}. Change it there too")
    }
}

/** In `.A(x) | .B(x) => x`, all three are one variable. */
class RenameVariable : RenamePsiElementProcessor() {
    override fun canProcessElement(element: PsiElement): Boolean = element is NamedElement && element.kind == Kind.BINDING

    override fun substituteElementToRename(element: PsiElement, editor: Editor?): PsiElement = twins(element as NamedElement).first()

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        for (twin in twins(element as NamedElement)) allRenames[twin] = newName
    }

    /** Finds where the code would mean another variable, or this one instead of something else. */
    override fun findExistingNameConflicts(element: PsiElement, newName: String, conflicts: MultiMap<PsiElement, String>) {
        val name = plainName(newName)
        val all = twins(element as NamedElement)
        if (name == element.name) return
        val item = generateSequence<PsiElement>(element) { it.parent }.first { it.parent is BloodFile }
        for (mention in PsiTreeUtil.findChildrenOfType(item, ReferenceElement::class.java)) {
            val text = plainName(mention.text)
            if (text != name && text != element.name || back(mention).elementType === BloodTokens.DOT) continue
            val targets = targets(mention)
            if (targets.any { it.kind.isMember }) continue
            if (text == name) {
                val nearer = BloodScope.variables(mention).takeWhile { it.name != name }
                if (nearer.any { it in all }) conflicts.putValue(mention, "$name would be the renamed variable here")
            } else if (targets.any { it in all }) {
                val nearer = BloodScope.variables(mention).takeWhile { it !in all }
                if (nearer.any { it.name == name }) conflicts.putValue(mention, "There is another $name here")
            }
        }
    }

    override fun findReferences(element: PsiElement, searchScope: SearchScope, searchInCommentsAndStrings: Boolean): Collection<PsiReference> =
        super.findReferences(element, LocalSearchScope(element.containingFile), searchInCommentsAndStrings)

    private fun twins(variable: NamedElement): List<NamedElement> {
        val pattern = generateSequence(variable.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it.elementType === BloodElements.PATTERN } ?: return listOf(variable)
        return BloodScope.bindings(pattern).filter { it.name == variable.name }
    }
}
