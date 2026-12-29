package com.jonnyzzz.blood.features

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupElementRenderer
import com.intellij.icons.AllIcons
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Members
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Place
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.behindArguments
import com.jonnyzzz.blood.psi.literalOwner
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/** Completes names, members behind a dot, fields, keywords and attributes. */
class SourceCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val position = parameters.position
        if (position.containingFile !is BloodFile || position.elementType in SILENT || parameters.originalPosition.elementType === BloodTokens.CHAR) return
        val element = position.parent
        val before = back(element)

        val attribute = PsiTreeUtil.findFirstParent(element) { it.elementType === BloodElements.ATTRIBUTE }
        if (attribute != null) {
            if (element.parent === attribute) return ATTRIBUTES.forEach { result.addElement(LookupElementBuilder.create(it)) }
            if (attribute.children.firstOrNull()?.text == "derive" && before.elementType !== BloodTokens.DOT) {
                DERIVED.forEach { result.addElement(LookupElementBuilder.create(it).withIcon(Kind.TRAIT.icon)) }
            }
        }
        if (before.elementType === BloodTokens.DOT) return behindDot(element, before!!, result)
        // A new name. In a block or a pattern, what looks like one may be the start of something else
        if (element is NamedElement && (!element.kind.isLocal || PsiTreeUtil.prevVisibleLeaf(position)?.text.let { it == "let" || it == "for" })) return

        fields(element, result)
        val seen = mutableSetOf<String>()
        for (variable in BloodScope.variables(element)) {
            val name = variable.name ?: continue
            if (seen.add(name)) result.addElement(PrioritizedLookupElement.withPriority(lookup(variable, name), 30.0))
        }
        for (place in Members.around(element)) if (seen.add(place.declaration.name)) result.addElement(PrioritizedLookupElement.withPriority(lookup(place, element.manager), if (place.declaration.isPrelude) 5.0 else 10.0))
        for (name in DeclarationIndex.containersIn("", element.project)) if (name[0].isLowerCase() && seen.add(name)) result.addElement(LookupElementBuilder.create(name).withIcon(AllIcons.Nodes.Package))
        BloodWords.PRIMITIVES.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
        KEYWORDS.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
    }

    private fun behindDot(element: PsiElement, dot: PsiElement, result: CompletionResultSet) {
        fun add(places: List<Place>, priority: Double = 20.0, isMethod: Boolean = false) =
            places.forEach { result.addElement(PrioritizedLookupElement.withPriority(lookup(it, element.manager, isMethod), priority)) }

        if (BloodScope.isLeading(dot)) {
            val types = Types.expected(dot).toList()
            return add(types.flatMap(Types::declarations).distinct().flatMap { DeclarationIndex.members(it.path, element.project) }.filter { it.declaration.kind == Kind.VARIANT })
        }
        val before = back(dot)!!
        val qualifier = if (before.elementType === BloodTokens.GT || before.elementType === BloodTokens.GT_GT) behindArguments(before) else before
        val path = (qualifier as? ReferenceElement)?.let(BloodScope::pathTo)
        if (path != null) {
            val meaning = targets(path.last())
            val isValue = meaning.any { it.kind == Kind.BINDING || it.kind == Kind.FIELD || it.kind == Kind.CONSTANT || it.kind == Kind.VARIANT }
            if (!isValue) {
                val (places, below) = Members.behind(path, element)
                add(places)
                below.filter { it[0].isLowerCase() }.forEach { result.addElement(LookupElementBuilder.create(it).withIcon(AllIcons.Nodes.Package)) }
                return
            }
        }
        Types.of(before)?.let { add(Members.ofValue(it, element), isMethod = true) }
    }

    /** The fields that `Point { x: 1, <caret> }` still needs. */
    private fun fields(element: PsiElement, result: CompletionResultSet) {
        val block = element.parent
        if (block.elementType !== BloodElements.BLOCK || block.firstChild.elementType !== BloodTokens.LBRACE) return
        if (back(element).elementType.let { it !== BloodTokens.LBRACE && it !== BloodTokens.COMMA }) return
        val owner = literalOwner(block) ?: return
        val used = block.children.filter { it !== element }.mapTo(mutableSetOf()) { plainName(it.text) }
        for (field in targets(owner).flatMap(BloodScope::fields).filter { it.name !in used }) {
            result.addElement(PrioritizedLookupElement.withPriority(LookupElementBuilder.create(field, "${field.name}: ").withPresentableText(field.name!!).withIcon(field.kind.icon).withTypeText(Members.typeOf(field), true), 40.0))
        }
    }

    /** The type may take long to find, so that comes later and only for what is on the screen. */
    private fun lookup(variable: NamedElement, name: String): LookupElement =
        LookupElementBuilder.create(variable, name).withIcon(variable.kind.icon).withExpensiveRenderer(object : LookupElementRenderer<LookupElement>() {
            override fun renderElement(element: LookupElement, presentation: LookupElementPresentation) {
                presentation.itemText = name
                presentation.icon = variable.kind.icon
                presentation.setTypeText(variableType(variable))
                presentation.isTypeGrayed = true
            }
        })

    private fun variableType(variable: NamedElement): String? = if (variable.kind == Kind.BINDING) Types.ofNamed(variable)?.name?.takeIf { it[0].isLetter() } else null

    companion object {
        /** It shows what the index knows. The rest needs the file that declares it, so that comes later and only for what is on the screen. */
        fun lookup(place: Place, manager: PsiManager, isMethod: Boolean = false): LookupElement {
            val declaration = place.declaration
            return LookupElementBuilder.create(place, declaration.name).withIcon(declaration.kind.icon).withTypeText(declaration.container, true)
                .withExpensiveRenderer(object : LookupElementRenderer<LookupElement>() {
                    override fun renderElement(element: LookupElement, presentation: LookupElementPresentation) {
                        presentation.itemText = declaration.name
                        presentation.icon = declaration.kind.icon
                        val source = place.element(manager)
                        presentation.setTailText(source?.let { Members.parameters(it, isMethod) }, true)
                        presentation.typeText = source?.let(Members::typeOf) ?: declaration.container
                    }
                })
                .withInsertHandler { context, _ -> if (declaration.kind == Kind.FUNCTION) addParentheses(context, place, isMethod) }
        }

        private fun addParentheses(context: InsertionContext, place: Place, isMethod: Boolean) {
            val end = context.tailOffset
            val next = context.document.charsSequence.getOrNull(end)
            if (next == '(' || next == '<' || next == '{') return
            context.document.insertString(end, "()")
            val hasMore = place.element(PsiManager.getInstance(context.project))?.let { Members.parameters(it, isMethod) != "()" } ?: true
            context.editor.caretModel.moveToOffset(if (hasMore) end + 1 else end + 2)
            if (hasMore) AutoPopupController.getInstance(context.project).autoPopupParameterInfo(context.editor, null)
        }

        private val SILENT = setOf(
            BloodTokens.LINE_COMMENT, BloodTokens.DOC_COMMENT, BloodTokens.STRING, BloodTokens.CHAR, BloodTokens.ESCAPE, BloodTokens.NUMBER, BloodTokens.STRING_START, BloodTokens.STRING_END,
        )
        private val KEYWORDS = listOf(
            "assert", "break", "catch", "const", "continue", "defer", "else", "ensures", "enum", "extern", "fail", "fails", "false", "fn", "for", "fork",
            "if", "impl", "in", "is", "layer", "let", "linear", "loop", "match", "move", "mut", "namespace", "needs", "priv", "provide", "pub", "race",
            "requires", "return", "scope", "self", "Self", "service", "struct", "test", "trait", "true", "try", "type", "view", "where", "while",
        )
        private val ATTRIBUTES = listOf("budget", "cold", "derive", "export", "inline", "overflow", "prelude", "repr", "target")
        private val DERIVED = listOf("Copy", "Default", "Eq", "Hash", "Ord", "Show")
    }
}
