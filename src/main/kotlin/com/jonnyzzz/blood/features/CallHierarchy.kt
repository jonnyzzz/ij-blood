package com.jonnyzzz.blood.features

import com.intellij.ide.hierarchy.CallHierarchyBrowserBase
import com.intellij.ide.hierarchy.HierarchyBrowser
import com.intellij.ide.hierarchy.HierarchyNodeDescriptor
import com.intellij.ide.hierarchy.HierarchyProvider
import com.intellij.ide.hierarchy.HierarchyTreeStructure
import com.intellij.ide.util.treeView.AlphaComparator
import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.util.CompositeAppearance
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.ui.PopupHandler
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.targets
import java.util.Comparator
import javax.swing.JTree

/** Who calls a function, and what it calls. */
class CallHierarchyProvider : HierarchyProvider {
    /** The function that is named at the caret, or else the one around it. */
    override fun getTarget(context: DataContext): PsiElement? {
        val file = CommonDataKeys.PSI_FILE.getData(context) as? BloodFile
        val offset = CommonDataKeys.EDITOR.getData(context)?.caretModel?.offset
        if (file == null || offset == null) return (CommonDataKeys.PSI_ELEMENT.getData(context) as? NamedElement)?.takeIf { it.kind == Kind.FUNCTION }
        val places = listOfNotNull(file.findElementAt(offset), if (offset > 0) file.findElementAt(offset - 1) else null)
        for (leaf in places) (leaf.parent as? ReferenceElement)?.let(::targets)?.firstOrNull { it.kind == Kind.FUNCTION }?.let { return it }
        return places.firstNotNullOfOrNull { leaf -> generateSequence(leaf) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION && it.name != null } }
    }

    override fun createHierarchyBrowser(target: PsiElement): HierarchyBrowser = CallHierarchyBrowser(target.project, target)

    override fun browserActivated(browser: HierarchyBrowser) = (browser as CallHierarchyBrowser).showCallers()
}

private class CallHierarchyBrowser(project: Project, function: PsiElement) : CallHierarchyBrowserBase(project, function) {
    fun showCallers() = changeView(getCallerType())

    override fun getElementFromDescriptor(descriptor: HierarchyNodeDescriptor): PsiElement? = descriptor.psiElement
    override fun isApplicableElement(element: PsiElement): Boolean = element is NamedElement && element.kind == Kind.FUNCTION
    override fun getComparator(): Comparator<NodeDescriptor<*>> = AlphaComparator.getInstance()

    override fun createTrees(trees: MutableMap<in String, in JTree>) {
        val menu = ActionManager.getInstance().getAction(IdeActions.GROUP_CALL_HIERARCHY_POPUP) as ActionGroup
        for (type in listOf(getCallerType(), getCalleeType())) trees[type] = createTree(false).also { PopupHandler.installPopupMenu(it, menu, ActionPlaces.CALL_HIERARCHY_VIEW_POPUP) }
    }

    override fun createHierarchyTreeStructure(type: String, element: PsiElement): HierarchyTreeStructure? =
        if (element is NamedElement) CallTree(element, type == getCallerType(), currentScopeType) else null
}

/** The calls between functions: [isCallers] says in which direction. */
internal class CallTree(function: NamedElement, private val isCallers: Boolean, private val scopeType: String) :
    HierarchyTreeStructure(function.project, CallNode(function.project, null, function, emptyList())) {
    override fun buildChildren(node: HierarchyNodeDescriptor): Array<Any> {
        val function = node.psiElement as? NamedElement ?: return emptyArray()
        // It is above already, so one knows what follows
        if (generateSequence(node.parentDescriptor) { it.parentDescriptor }.any { (it as? HierarchyNodeDescriptor)?.psiElement == function }) return emptyArray()
        val calls = if (isCallers) Calls.to(function, getSearchScope(scopeType, function)) else Calls.from(function).filterKeys { isInScope(function, it, scopeType) }
        return calls.map { (other, places) -> CallNode(myProject, node, other, places) }.toTypedArray()
    }
}

/** A function, with the [places] of the calls between it and the one above. */
internal class CallNode(project: Project, parent: NodeDescriptor<*>?, element: NamedElement, places: List<PsiElement>) : HierarchyNodeDescriptor(project, parent, element, parent == null), Navigatable {
    private val first = places.firstOrNull()?.let(SmartPointerManager::createPointer)
    private val count = places.size

    override fun update(): Boolean {
        var isChanged = super.update()
        val element = psiElement as? NamedElement ?: return invalidElement()
        val before = myHighlightedText
        myHighlightedText = CompositeAppearance()
        val presentation = element.presentation
        myHighlightedText.ending.addText(presentation.presentableText.orEmpty())
        if (count > 1) myHighlightedText.ending.addText("  $count usages", getUsageCountPrefixAttributes())
        myHighlightedText.ending.addText("  (${presentation.locationString})", getPackageNameAttributes())
        myName = myHighlightedText.text
        installIcon(element.getIcon(0), isChanged)
        if (before != myHighlightedText) isChanged = true
        return isChanged
    }

    /** Goes to the call, as in the other languages. */
    override fun navigate(requestFocus: Boolean) {
        val place = first?.element ?: psiElement ?: return
        OpenFileDescriptor(place.project, place.containingFile.virtualFile, place.textOffset).navigate(requestFocus)
    }

    override fun canNavigate(): Boolean = (first?.element ?: psiElement) != null
    override fun canNavigateToSource(): Boolean = canNavigate()
}

internal object Calls {
    /** What has the calls of [function], and its places. One of a trait or a service is also called where someone calls what implements it, and the other way round. */
    fun to(function: NamedElement, scope: SearchScope): Map<NamedElement, List<PsiElement>> {
        val found = LinkedHashMap<NamedElement, MutableList<PsiElement>>()
        val seen = HashSet<PsiElement>()
        for (meant in listOf(function) + Implementations.declared(function) + Implementations.of(function)) for (reference in ReferencesSearch.search(meant, scope).findAll()) {
            ProgressManager.checkCanceled()
            val place = reference.element
            if (seen.add(place)) found.getOrPut(owner(place) ?: continue) { ArrayList() }.add(place)
        }
        // The search has no order
        found.values.forEach { places -> places.sortBy { it.textRange.startOffset } }
        return found.entries.sortedWith(compareBy({ it.key.path }, { it.key.containingFile.name }, { it.key.textRange.startOffset })).associate { it.key to it.value }
    }

    /** The functions whose names are in the code of [function], with or without a call, as in `each(xs, print)`. */
    fun from(function: NamedElement): Map<NamedElement, List<PsiElement>> {
        val found = LinkedHashMap<NamedElement, MutableList<PsiElement>>()
        val code = BloodScope.body(function) ?: return found
        for (mention in PsiTreeUtil.findChildrenOfType(code, ReferenceElement::class.java)) {
            ProgressManager.checkCanceled()
            // A guess would show functions that have nothing to do with it
            if (back(mention).elementType === BloodTokens.DOT && BloodScope.isGuess(mention)) continue
            targets(mention).firstOrNull { it.kind == Kind.FUNCTION }?.let { found.getOrPut(it) { ArrayList() }.add(mention) }
        }
        return found
    }

    /** The function, test or constant around [place]. An `impl` has functions of its own. */
    private fun owner(place: PsiElement): NamedElement? =
        generateSequence(place.parent) { it.parent }.takeWhile { it !is BloodFile }.filterIsInstance<NamedElement>().firstOrNull { !it.kind.isLocal && it.kind != Kind.NAMESPACE && it.elementType !== BloodElements.IMPL }
}
