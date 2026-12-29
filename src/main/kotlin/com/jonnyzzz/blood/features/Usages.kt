package com.jonnyzzz.blood.features

import com.intellij.codeInsight.TargetElementEvaluatorEx2
import com.intellij.find.findUsages.FindUsagesHandler
import com.intellij.find.findUsages.FindUsagesHandlerFactory
import com.intellij.lang.cacheBuilder.DefaultWordsScanner
import com.intellij.lang.cacheBuilder.WordsScanner
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.lang.refactoring.NamesValidator
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.ReferencesSearch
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
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.FieldReference
import com.jonnyzzz.blood.psi.ImplElement
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets
import com.jonnyzzz.blood.psi.title
import com.jonnyzzz.blood.tool.Toolchain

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

/** A namespace is in many files, a test's name is a text, and an `impl` has a name only for lists. */
class RenameVeto : Condition<PsiElement> {
    override fun value(element: PsiElement): Boolean = element is ImplElement || element is NamedElement && (element.kind == Kind.NAMESPACE || element.kind == Kind.TEST)
}

/** Finds the usages of what implements a function of a trait or of a service together with those of the function. */
class FindImplementedUsages : FindUsagesHandlerFactory() {
    override fun canFindUsages(element: PsiElement): Boolean =
        element is NamedElement && element.kind == Kind.FUNCTION && Implementations.holder(element).let { it is NamedElement && it.kind != Kind.LAYER }

    override fun createFindUsagesHandler(element: PsiElement, forHighlightUsages: Boolean): FindUsagesHandler = object : FindUsagesHandler(element) {
        override fun getSecondaryElements(): Array<PsiElement> =
            if (forHighlightUsages) PsiElement.EMPTY_ARRAY else Implementations.search(element) { Implementations.of(element as NamedElement).toTypedArray() }
    }
}

/** Renames a function of a trait or a service together with all that implement it, and says what the new name would break. */
class RenameDeclaration : RenamePsiElementProcessor() {
    override fun canProcessElement(element: PsiElement): Boolean = element is NamedElement && element.kind != Kind.BINDING && element.kind != Kind.TYPE_PARAMETER

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        if ((element as NamedElement).kind != Kind.FUNCTION || Implementations.holder(element) == null) return
        for (other in Implementations.search(element) { Implementations.family(element) }) allRenames[other] = newName
    }

    /** Looks at each mention: it may mean something else already, or with the new name. */
    override fun findCollisions(element: PsiElement, newName: String, allRenames: Map<out PsiElement, String>, result: MutableList<UsageInfo>) {
        val name = plainName(newName)
        val isMember = isMember(element as NamedElement)
        val renamed = allRenames.keys.filterIsInstance<NamedElement>().mapTo(HashSet()) { it.container }
        val called by lazy(LazyThreadSafetyMode.NONE) { BloodScope.owners(element.name.orEmpty(), true, element) - renamed }
        val read by lazy(LazyThreadSafetyMode.NONE) { BloodScope.owners(element.name.orEmpty(), false, element) - renamed }
        val collisions = result.mapNotNull { usage ->
            val mention = usage.element as? ReferenceElement ?: return@mapNotNull null
            // The plugin infers types only in simple cases. The `x` of `P { x }` means a variable and a field, and both are right
            val other = targets(mention).takeIf { element in it }?.firstOrNull { it !in allRenames }
            val problem = when {
                other != null -> "'${mention.text}' may also mean ${other.path}, and would be renamed"
                // There may be too many to show them all
                isMember && targets(mention).contains(element) && BloodScope.isGuess(mention) ->
                    (if (BloodScope.isCalled(mention)) called else read).minOrNull()?.let { "'${mention.text}' may also mean $it.${element.name}, and would be renamed" }
                isMember || name == element.name || back(mention).elementType === BloodTokens.DOT -> null
                BloodScope.variable(mention, name) != null -> "'$name' is a variable here, and would be meant instead"
                else -> BloodScope.byPath(listOf(name), mention).firstOrNull { it.container.startsWith(element.container + ".") }?.let { "'$name' means ${it.path} here" }
            } ?: return@mapNotNull null
            object : UnresolvableCollisionUsageInfo(mention, element) {
                override fun getDescription(): String = problem
            }
        }
        result.addAll(collisions)
    }

    override fun findExistingNameConflicts(element: PsiElement, newName: String, conflicts: MultiMap<PsiElement, String>, allRenames: Map<PsiElement, String>) {
        val name = plainName(newName)
        if (name == (element as NamedElement).name) return
        for (renamed in allRenames.keys + element) if (renamed is NamedElement) {
            if (renamed.kind == Kind.FUNCTION) {
                notInProject(renamed)?.let { conflicts.putValue(renamed, it) }
                val holder = Implementations.holder(renamed) as? NamedElement
                if (holder?.attribute("deriver") != null) conflicts.putValue(renamed, "The code that derives ${renamed.container} may have the name ${renamed.name} in a text. Change it there too")
                if (holder != null && holder.kind != Kind.LAYER && holder.attribute("derive") != null) conflicts.putValue(renamed, "What ${renamed.container} derives may have names made of ${renamed.name}. Change them too")
                if (holder != null && holder.kind != Kind.LAYER) inGenerators(renamed).forEach { conflicts.putValue(it, "This text may mean ${renamed.path}") }
                if (isEntry(renamed)) conflicts.putValue(renamed, "package.blood says that the package starts with ${renamed.path}. Change it there too")
            }
            val layer = Implementations.holder(renamed)?.takeIf { it.elementType === BloodElements.LAYER }
            for (variable in layer?.let { Implementations.inLayer(it, name) }.orEmpty()) if (variable.kind == Kind.BINDING) conflicts.putValue(variable, "The layer has a variable $name already")
            for (other in taken(renamed, name)) if (other !in allRenames) conflicts.putValue(other, "${other.path} exists already")
            if (!isMember(renamed)) captured(renamed, name).forEach { conflicts.putValue(it, "'$name' would mean the renamed ${renamed.kind.title} here") }
        }
        if (element.kind.isType && name in BloodWords.PRIMITIVES) conflicts.putValue(element, "$name is a type of Blood")
    }

    /** Whether code can use it only behind a dot or as a label. */
    private fun isMember(element: NamedElement) = element.kind.isMember || element.parent !is BloodFile || element.owners.isNotEmpty()

    /** Says so if the trait or service of [function] can't be renamed with it. */
    private fun notInProject(function: NamedElement): String? {
        val holder = Implementations.holder(function) ?: return null
        Implementations.declared(function).firstOrNull { !Implementations.isInProject(it) }?.let { return "${it.path} isn't in this project, and keeps its name" }
        val unknown = Implementations.contracts(holder).firstOrNull { targets(it).isEmpty() } ?: return null
        return "${unknown.text} wasn't found. If it declares ${function.name}, that keeps its name"
    }

    /** The texts with the name of [function] in code that makes code. */
    private fun inGenerators(function: NamedElement): List<PsiElement> {
        val found = mutableListOf<PsiElement>()
        val name = function.name ?: return found
        val root = Toolchain.root(function.containingFile.originalFile.virtualFile ?: return found)
        PsiSearchHelper.getInstance(function.project).processElementsWithWord({ element, _ ->
            if (element.elementType === BloodElements.STRING_LITERAL && element.text == "\"$name\"" && "std.meta" in element.containingFile.text && Toolchain.root(element.containingFile.virtualFile) == root) found.add(element)
            true
        }, GlobalSearchScope.projectScope(function.project), name, UsageSearchContext.ANY, true)
        return found.distinct()
    }

    /** What has the path already that [element] would get. A field and a function may have the same name. */
    private fun taken(element: NamedElement, name: String): List<NamedElement> {
        val root = Toolchain.root(element.containingFile.originalFile.virtualFile ?: return emptyList())
        return DeclarationIndex.at(Paths.join(element.container, name), element.project)
            .filter { it.declaration.kind != Kind.NAMESPACE && (it.declaration.kind == Kind.FIELD) == (element.kind == Kind.FIELD) }
            // Programs next to each other may each have a `main`
            .filter { Toolchain.root(it.file) == root }
            .mapNotNull { it.element(element.manager) }.filter { it != element }
    }

    /** Mentions of something further out, such as of the library's `print`, that would mean [element] with that [name]. */
    private fun captured(element: NamedElement, name: String): List<PsiElement> {
        val container = element.container
        val outer = BloodScope.byPath(listOf(name), element).filter { it.container != container }
        if (outer.isEmpty() || container.isEmpty()) return emptyList()
        val scope = GlobalSearchScope.filesScope(element.project, DeclarationIndex.filesIn(container, element.project))
        return outer.flatMap { ReferencesSearch.search(it, scope).findAll() }.map { it.element }.filter { mention ->
            val namespace = Paths.namespace(mention)
            back(mention).elementType !== BloodTokens.DOT && (namespace == container || namespace.startsWith("$container."))
        }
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
        for (other in Implementations.layerOf(element)?.let { Implementations.inLayer(it, name) }.orEmpty()) conflicts.putValue(other, "The layer has $name already")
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
