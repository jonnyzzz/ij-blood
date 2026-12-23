package com.jonnyzzz.blood.features

import com.intellij.icons.AllIcons
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.Sorter
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.Language
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.editor.Editor
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.elementType
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider
import com.intellij.util.Processor
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodLanguage
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.implementedTrait
import com.jonnyzzz.blood.psi.implementedType
import com.jonnyzzz.blood.psi.title
import javax.swing.Icon

// The structure view

class StructureViewFactory : PsiStructureViewFactory {
    override fun getStructureViewBuilder(file: PsiFile): StructureViewBuilder = object : TreeBasedStructureViewBuilder() {
        override fun createStructureViewModel(editor: Editor?): StructureViewModel = StructureModel(file, editor)
    }
}

private class StructureModel(file: PsiFile, editor: Editor?) :
    StructureViewModelBase(file, editor, StructureElement(file)), StructureViewModel.ElementInfoProvider {
    init {
        withSuitableClasses(NamedElement::class.java)
        withSorters(Sorter.ALPHA_SORTER)
    }

    override fun isAlwaysShowsPlus(element: StructureViewTreeElement): Boolean = false
    override fun isAlwaysLeaf(element: StructureViewTreeElement): Boolean = false
}

private class StructureElement(private val element: PsiElement) : StructureViewTreeElement, ItemPresentation {
    override fun getValue(): Any = element
    override fun getPresentation(): ItemPresentation = this
    override fun getChildren(): Array<TreeElement> = structureChildren(element).map(::StructureElement).toTypedArray()

    override fun getPresentableText(): String? = when (element) {
        is PsiFile -> element.name
        is NamedElement -> title(element)
        else -> implTitle(element)
    }

    override fun getIcon(unused: Boolean): Icon? = when (element) {
        is NamedElement -> element.kind.icon
        is PsiFile -> element.getIcon(0)
        else -> AllIcons.Nodes.Class
    }

    override fun navigate(requestFocus: Boolean) {
        (element as? Navigatable)?.navigate(requestFocus)
    }

    override fun canNavigate(): Boolean = (element as? Navigatable)?.canNavigate() == true
    override fun canNavigateToSource(): Boolean = canNavigate()
}

internal fun implTitle(impl: PsiElement): String =
    listOfNotNull("impl", implementedTrait(impl)?.let { "$it for" }, implementedType(impl)).joinToString(" ")

internal fun structureChildren(element: PsiElement): List<PsiElement> {
    if (element is NamedElement && element.kind !in OWNERS) return emptyList()
    val scope = if (element is PsiFile) element else BloodScope.body(element) ?: return emptyList()
    return scope.children.filter { it is NamedElement && !it.kind.isLocal || it.elementType === BloodElements.IMPL }
}

private val OWNERS = setOf(Kind.STRUCT, Kind.ENUM, Kind.TRAIT, Kind.SERVICE, Kind.LAYER, Kind.VARIANT)

class SourceBreadcrumbs : BreadcrumbsProvider {
    override fun getLanguages(): Array<Language> = arrayOf(BloodLanguage)
    override fun acceptElement(element: PsiElement): Boolean =
        element.elementType === BloodElements.IMPL || element is NamedElement && !element.kind.isLocal && element.kind != Kind.NAMESPACE

    override fun getElementInfo(element: PsiElement): String = if (element is NamedElement) title(element) else implTitle(element)
}

// Go to Symbol and Go to Class

abstract class DeclarationContributor(private val accepts: (Kind) -> Boolean) : ChooseByNameContributorEx {
    override fun processNames(processor: Processor<in String>, scope: GlobalSearchScope, filter: IdFilter?) {
        FileBasedIndex.getInstance().processAllKeys(DeclarationIndex.NAME, { !DeclarationIndex.isName(it) || processor.process(it) }, scope, filter)
    }

    override fun processElementsWithName(name: String, processor: Processor<in NavigationItem>, parameters: FindSymbolParameters) {
        for (element in DeclarationIndex.find(name, parameters.project, parameters.searchScope) { accepts(it.kind) }) {
            if (!processor.process(element)) return
        }
    }
}

class SymbolContributor : DeclarationContributor({ it != Kind.NAMESPACE })

class TypeContributor : DeclarationContributor({ it.isType })
