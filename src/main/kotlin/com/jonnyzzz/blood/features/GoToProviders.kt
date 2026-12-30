package com.jonnyzzz.blood.features

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.navigation.getRelatedItemsPopup
import com.intellij.icons.AllIcons
import com.intellij.navigation.GotoRelatedItem
import com.intellij.navigation.GotoRelatedProvider
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.ui.awt.RelativePoint
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Effects
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Providers
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.targets
import com.jonnyzzz.blood.psi.title
import javax.swing.Icon

/** From code that uses a service to what provides it. There may be many, such as a layer for `main` and one for each test. */
object ProviderItems {
    private val PROVIDED = setOf(Kind.SERVICE, Kind.LAYER, Kind.BUNDLE)

    /** What the name at [leaf] is about: all in a `needs`, or a service, one of its functions, a layer or a bundle. */
    fun subjects(leaf: PsiElement): List<NamedElement> {
        if (leaf.elementType === BloodTokens.KEYWORD) return if (leaf.text == "needs") Effects.declared(leaf.parent, "needs").filter { it.kind in PROVIDED }.distinct() else emptyList()
        val name = leaf.parent
        val meant = if (name is ReferenceElement) targets(name) else if (name is NamedElement && name.nameIdentifier === leaf) listOf(name) else emptyList()
        return meant.mapNotNull { target ->
            if (target.kind != Kind.FUNCTION) target else Implementations.holder(target)?.takeIf { it.elementType === BloodElements.SERVICE } as? NamedElement
        }.filter { it.kind in PROVIDED }.distinct()
    }

    fun find(subjects: List<NamedElement>, from: PsiElement): List<GotoRelatedItem> = subjects.flatMap { subject ->
        val found = Providers.of(subject, from)
        val name = title(subject)
        val sites = if (found.isCut) "The first ${Providers.MAX_SITES} places that provide $name" else "Places that provide $name"
        found.layers.map { Item(it, title(it), "Layers of $name", it.kind.icon) } + found.bundles.map { Item(it, title(it), "Bundles with $name", it.kind.icon) } + found.sites.map { site ->
            val around = PsiTreeUtil.getParentOfType(site, NamedElement::class.java)
            Item(site, (around?.let { if (it.kind == Kind.TEST) "test \"${it.name}\"" else title(it) } ?: site.containingFile.name) + ": " + shortened(site.parent.text), sites, around?.kind?.icon ?: AllIcons.Nodes.Services)
        }
    }

    private fun shortened(block: String): String = "provide " + block.replace(SPACES, " ").let { if (it.length > MAX_TEXT) it.take(MAX_TEXT) + "…" else it }

    private class Item(element: PsiElement, private val text: String, group: String, private val picture: Icon) : GotoRelatedItem(element, group) {
        private val place = element.containingFile.let { file -> file.name + (file.viewProvider.document?.let { ":" + (it.getLineNumber(element.textOffset) + 1) } ?: "") }
        override fun getCustomName(): String = text
        override fun getCustomContainerName(): String = place
        override fun getCustomIcon(): Icon = picture
    }

    private const val MAX_TEXT = 60
    private val SPACES = Regex("\\s+")
}

/** **Navigate | Related Symbol**. */
class RelatedProviders : GotoRelatedProvider() {
    override fun getItems(context: PsiElement): List<GotoRelatedItem> {
        if (context.containingFile !is BloodFile || DumbService.isDumb(context.project)) return emptyList()
        // Behind a name, the caret is at what follows
        val leaf = listOfNotNull(context, PsiTreeUtil.prevLeaf(context)).firstOrNull { ProviderItems.subjects(it).isNotEmpty() } ?: return emptyList()
        return ProviderItems.find(ProviderItems.subjects(leaf), leaf)
    }
}

/** An icon at each `needs` and each service. Only a click searches. */
class ProviderMarkers : LineMarkerProvider {
    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        val isSubject = when (element.elementType) {
            BloodTokens.KEYWORD -> element.text == "needs"
            BloodTokens.IDENTIFIER -> (element.parent as? NamedElement)?.let { it.kind == Kind.SERVICE && it.nameIdentifier === element } == true
            else -> false
        }
        if (!isSubject || DumbService.isDumb(element.project)) return null
        val subjects = ProviderItems.subjects(element).ifEmpty { return null }
        val tooltip = "Go to what provides " + subjects.joinToString(", ") { title(it) }
        return LineMarkerInfo(element, element.textRange, AllIcons.Nodes.Services, { tooltip }, { event, place ->
            if (place.isValid) {
                val items = Implementations.search(place) { ProviderItems.find(ProviderItems.subjects(place), place) }
                when (items.size) {
                    0 -> FileEditorManager.getInstance(place.project).selectedTextEditor?.let { HintManager.getInstance().showInformationHint(it, "Nothing in this project provides it") }
                    1 -> items.single().navigate()
                    else -> getRelatedItemsPopup(items, "Providers").show(RelativePoint(event))
                }
            }
        }, GutterIconRenderer.Alignment.RIGHT, { tooltip })
    }
}
