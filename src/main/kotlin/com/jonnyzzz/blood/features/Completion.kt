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
import com.jonnyzzz.blood.psi.EffectIndex
import com.jonnyzzz.blood.psi.Effects
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Members
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.Place
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.behindArguments
import com.jonnyzzz.blood.psi.literalOwner
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/** Completes names, members behind a dot, fields, keywords and attributes. */
class SourceCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val position = parameters.position
        if (position.containingFile !is BloodFile) return
        if (PackageCompletion.isPackage(parameters.originalFile.name)) return PackageCompletion.fill(position, parameters.originalFile.name, result)
        if (position.elementType in SILENT || parameters.originalPosition.elementType === BloodTokens.CHAR) return
        val element = position.parent
        val before = back(element)

        val attribute = PsiTreeUtil.findFirstParent(element) { it.elementType === BloodElements.ATTRIBUTE }
        if (attribute != null) {
            if (element.parent === attribute) return ATTRIBUTES.forEach { result.addElement(LookupElementBuilder.create(it)) }
            if (attribute.children.firstOrNull()?.text == "derive" && before.elementType !== BloodTokens.DOT) {
                DERIVED.forEach { result.addElement(LookupElementBuilder.create(it).withIcon(Kind.TRAIT.icon)) }
            }
        }
        val spot = Spot.at(position)
        if (before.elementType === BloodTokens.DOT) return behindDot(element, before!!, spot.sort, result)
        if (arms(element, null, result)) {
            // `Ordering.Less` instead of `.Less`
            for (type in Types.matched(PsiTreeUtil.findFirstParent(element) { it.elementType === BloodElements.PATTERN }!!)?.let(Types::declarations).orEmpty()) {
                result.addElement(PrioritizedLookupElement.withPriority(byPath(type, type.name!!, Signatures.shortest(type, element), type.kind), 40.0))
            }
            return result.addElement(LookupElementBuilder.create("_").withTailText(" => ", true).withInsertHandler { context, _ -> context.document.insertString(context.tailOffset, " => "); context.editor.caretModel.moveToOffset(context.tailOffset) })
        }
        // A new name. In a block or a pattern, what looks like one may be the start of something else
        if (element is NamedElement && (!element.kind.isLocal || PsiTreeUtil.prevVisibleLeaf(position)?.text.let { it == "let" || it == "for" })) return

        when (spot.sort) {
            Sort.CLAUSE -> {
                spot.clauses.forEachIndexed { index, clause -> result.addElement(PrioritizedLookupElement.withPriority(clause(clause), 50.0 - index)) }
                if (spot.isNewLine) DECLARING.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
                return
            }
            Sort.DECLARATION -> return DECLARING.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
            Sort.PARAMETER -> return listOf("move", "mut").forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
            Sort.SERVICE, Sort.ERROR -> return effects(element, spot.sort, result)
            Sort.FOR -> return result.addElement(LookupElementBuilder.create("for").bold())
            else -> {}
        }
        val isFail = before.elementType === BloodTokens.KEYWORD && before?.text == "fail"
        val words = when {
            spot.sort == Sort.TYPE -> TYPE_WORDS
            spot.sort == Sort.TRAIT -> emptyList()
            isFail -> emptyList()
            spot.part == Part.BEHIND -> return BEHIND_WORDS.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
            spot.part == Part.STATEMENT -> CODE_WORDS - BEHIND_ONLY + if (spot.isBehindBlock) listOf("else", "catch") else emptyList()
            before?.text == "??" -> VALUE_WORDS + LEAVING
            else -> VALUE_WORDS
        }
        val seen = mutableSetOf<String>()
        if (isFail) {
            for (type in Types.expected(element).flatMap(Types::declarations).distinct()) {
                seen.add(type.name!!)
                result.addElement(PrioritizedLookupElement.withPriority(byPath(type, type.name!!, Signatures.shortest(type, element), type.kind) { context -> if (type.kind == Kind.STRUCT) addBraces(context) }, 50.0))
            }
        }
        val isType = spot.sort == Sort.TYPE
        val isTrait = spot.sort == Sort.TRAIT
        if (!isType && !isTrait && fields(element, result)) return
        fun fits(kind: Kind) = if (isTrait) kind == Kind.TRAIT else if (isType) isPlainType(kind) else !isFail || !kind.isType || kind in ERRORS
        for (variable in BloodScope.variables(element)) {
            val name = variable.name ?: continue
            if (isTrait || isType && variable.kind != Kind.TYPE_PARAMETER) continue
            if (seen.add(name)) result.addElement(PrioritizedLookupElement.withPriority(lookup(variable, name), 30.0))
        }
        for (place in Members.around(element)) if (fits(place.declaration.kind) && seen.add(place.declaration.name)) result.addElement(PrioritizedLookupElement.withPriority(lookup(place, element.manager), if (place.declaration.isPrelude) 5.0 else 10.0))
        for (name in DeclarationIndex.containersIn("", element.project)) if (name[0].isLowerCase() && seen.add(name)) result.addElement(LookupElementBuilder.create(name).withIcon(AllIcons.Nodes.Package))
        if (!isTrait && !isFail) BloodWords.PRIMITIVES.forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
        for (word in words) result.addElement(LookupElementBuilder.create(word).bold())
    }

    /** `needs` with its braces, and what goes there right after it. */
    private fun clause(word: String): LookupElement = LookupElementBuilder.create(word).bold().withTailText(if (word in BRACED) " { }" else null, true)
        .withInsertHandler { context, _ -> if (word in BRACED) addBraces(context) }

    /** The services that the code of the function uses or the errors that it can fail with, and then the others. */
    private fun effects(element: PsiElement, sort: Sort, result: CompletionResultSet) {
        val word = if (sort == Sort.SERVICE) "needs" else "fails"
        val block = PsiTreeUtil.findFirstParent(element) { it.elementType === BloodElements.BLOCK }
        // Those that are there already
        val seen = block?.children.orEmpty().filterIsInstance<ReferenceElement>().filter { it !== element && next(it).elementType !== BloodTokens.DOT }.flatMapTo(HashSet()) { mention -> targets(mention).map { it.path } }
        fun add(target: NamedElement, priority: Double) {
            if (!seen.add(target.path)) return
            result.addElement(PrioritizedLookupElement.withPriority(byPath(target, target.name!!, Signatures.shortest(target, element), target.kind).withBoldness(priority > 40).withTypeText(if (priority == 50.0) "used here" else null, true), priority))
        }
        val function = PsiTreeUtil.findFirstParent(element) { it is NamedElement && it.kind == Kind.FUNCTION }
        function?.let { Effects.inBody(it, word) }?.forEach { add(it, 50.0) }
        // `needs { std.sys.Fs }` fails with `std.sys.IoError`, also before there is any code
        if (sort == Sort.ERROR && function != null) for (service in Effects.declared(function, "needs")) {
            DeclarationIndex.members(service.path, element.project).take(MAX_FUNCTIONS).mapNotNull { it.element(element.manager) }.flatMap { Effects.declared(it, word) }.forEach { add(it, 45.0) }
        }
        // What the functions around have is likely right here too
        if (element.containingFile.textLength < MAX_TEXT) for (other in PsiTreeUtil.findChildrenOfType(element.containingFile, NamedElement::class.java).filter { it.kind == Kind.FUNCTION && it !== function }.take(MAX_FUNCTIONS)) Effects.declared(other, word).forEach { add(it, 40.0) }

        val project = element.project
        val namespace = Paths.namespace(element)
        // Those that most signatures have come first
        val counts = EffectIndex.counts(word, project)
        fun byCount(path: String) = 10.0 + 10.0 * (counts[path] ?: 0).let { it / (it + 10.0) }
        if (sort == Sort.SERVICE) for (place in DeclarationIndex.services(project)) {
            val declared = place.declaration
            val path = Paths.join(declared.container, declared.name)
            if (!seen.add(path)) continue
            val isNear = declared.isPrelude || declared.container == namespace
            result.addElement(PrioritizedLookupElement.withPriority(byPath(place, declared.name, if (isNear) declared.name else path, declared.kind), byCount(path) + if (declared.container == namespace) 20.0 else 0.0))
        } else {
            for (place in Members.around(element)) {
                val declared = place.declaration
                if (declared.kind in ERRORS && (!declared.isPrelude || "Err" in declared.name) && seen.add(Paths.join(declared.container, declared.name))) result.addElement(PrioritizedLookupElement.withPriority(lookup(place, element.manager), if (declared.isPrelude) 5.0 else 30.0))
            }
            for ((path, _) in counts.entries.sortedByDescending { it.value }.take(MAX_POPULAR)) {
                val place = DeclarationIndex.at(path, project).firstOrNull { it.declaration.kind in ERRORS } ?: continue
                if (seen.add(path)) result.addElement(PrioritizedLookupElement.withPriority(byPath(place, place.declaration.name, if (place.declaration.isPrelude) place.declaration.name else path, place.declaration.kind), byCount(path)))
            }
        }
        // The list would put `std` in front of `std.sys.IoError`
        if (sort == Sort.ERROR) for (name in DeclarationIndex.containersIn("", project)) if (name[0].isLowerCase() && seen.none { it.startsWith("$name.") }) result.addElement(LookupElementBuilder.create(name).withIcon(AllIcons.Nodes.Package))
    }

    /** `.Some(value) => ` where the next arm of a `match` starts. */
    private fun arms(element: PsiElement, dot: PsiElement?, result: CompletionResultSet): Boolean {
        val pattern = PsiTreeUtil.findFirstParent(element) { it.elementType === BloodElements.PATTERN } ?: return false
        val arm = pattern.parent.takeIf { it.elementType === BloodElements.ARM } ?: return false
        if (pattern.textRange.startOffset != (dot ?: element).textRange.startOffset) return false
        val type = Types.matched(pattern) ?: return false
        var isFound = false
        val used = arm.parent.children.filter { it !== arm && it.elementType === BloodElements.ARM }.mapNotNullTo(HashSet()) { other -> PsiTreeUtil.findChildOfType(other, ReferenceElement::class.java)?.let { plainName(it.text) } }
        for (declaration in Types.declarations(type)) for (place in DeclarationIndex.members(declaration.path, element.project)) {
            val name = place.declaration.name
            if (place.declaration.kind != Kind.VARIANT || name in used) continue
            val fields = place.element(element.manager)?.let(BloodScope::fields).orEmpty().mapNotNull { it.name }
            val rest = if (fields.isEmpty()) "" else fields.joinToString(", ", " { ", " }")
            isFound = true
            result.addElement(PrioritizedLookupElement.withPriority(LookupElementBuilder.create(place, if (dot == null) ".$name" else name).withLookupString(name).withTailText(rest, true).withIcon(Kind.VARIANT.icon).withInsertHandler { context, _ ->
                val behind = context.document.charsSequence.subSequence(context.tailOffset, context.document.textLength).trimStart(' ')
                // An arm that is there already only gets another name
                if (!behind.startsWith("=>") && !behind.startsWith("{") && !behind.startsWith("(")) {
                    context.document.insertString(context.tailOffset, "$rest => ")
                    context.editor.caretModel.moveToOffset(context.tailOffset)
                }
            }, 60.0))
        }
        return isFound
    }

    private fun behindDot(element: PsiElement, dot: PsiElement, sort: Sort, result: CompletionResultSet) {
        fun add(places: List<Place>, priority: Double = 20.0, isMethod: Boolean = false) =
            places.forEach { result.addElement(PrioritizedLookupElement.withPriority(lookup(it, element.manager, isMethod), priority)) }

        if (BloodScope.isLeading(dot)) {
            if (arms(element, dot, result)) return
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
                add(places.filter {
                    when (sort) {
                        Sort.SERVICE -> it.declaration.kind == Kind.SERVICE || it.declaration.kind == Kind.BUNDLE
                        Sort.ERROR -> it.declaration.kind in ERRORS
                        Sort.TYPE -> isPlainType(it.declaration.kind)
                        Sort.TRAIT -> it.declaration.kind == Kind.TRAIT
                        else -> true
                    }
                })
                below.filter { it[0].isLowerCase() }.forEach { result.addElement(LookupElementBuilder.create(it).withIcon(AllIcons.Nodes.Package)) }
                return
            }
        }
        Types.of(before)?.let { add(Members.ofValue(it, element), isMethod = true) }
    }

    /** The fields that `Point { x: 1, <caret> }` still needs. False if no name of a field goes there. */
    private fun fields(element: PsiElement, result: CompletionResultSet): Boolean {
        val block = element.parent
        if (block.elementType !== BloodElements.BLOCK || block.firstChild.elementType !== BloodTokens.LBRACE) return false
        if (back(element).elementType.let { it !== BloodTokens.LBRACE && it !== BloodTokens.COMMA }) return false
        val owner = literalOwner(block) ?: return false
        val used = block.children.filter { it !== element }.mapTo(mutableSetOf()) { plainName(it.text) }
        val all = targets(owner).flatMap(BloodScope::fields)
        for (field in all.filter { it.name !in used }) {
            result.addElement(PrioritizedLookupElement.withPriority(LookupElementBuilder.create(field, "${field.name}: ").withPresentableText(field.name!!).withIcon(field.kind.icon).withTypeText(Members.typeOf(field), true), 40.0))
        }
        return all.isNotEmpty()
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

        /** Shows and inserts the [path]. Both can be typed. */
        private fun byPath(target: Any, name: String, path: String, kind: Kind, later: (InsertionContext) -> Unit = {}): LookupElementBuilder =
            LookupElementBuilder.create(target, name).withLookupString(path).withPresentableText(path).withIcon(kind.icon).withInsertHandler { context, _ ->
                context.document.replaceString(context.startOffset, context.tailOffset, path)
                later(context)
            }

        /** ` { | }`, and shows what goes there. */
        private fun addBraces(context: InsertionContext) {
            val end = context.tailOffset
            context.document.insertString(end, " {  }")
            context.editor.caretModel.moveToOffset(end + 3)
            AutoPopupController.getInstance(context.project).scheduleAutoPopup(context.editor)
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
        internal val DECLARING = listOf("pub", "priv", "fn", "struct", "enum", "trait", "impl", "service", "layer", "const", "type", "test", "namespace", "linear", "extern")
        internal val CODE_WORDS = listOf(
            "assert", "break", "catch", "continue", "defer", "else", "fail", "false", "for", "fork", "if", "in", "is", "let", "loop", "match", "move", "mut",
            "provide", "race", "return", "scope", "self", "Self", "true", "try", "view", "while",
        )
        /** Counted in Blood's own code: what stands behind a value, what only there, and what where a value goes. */
        private val BEHIND_WORDS = listOf("else", "catch", "is", "in", "if", "for")
        private val BEHIND_ONLY = setOf("else", "catch", "is", "in")
        private val VALUE_WORDS = listOf("false", "fork", "if", "loop", "match", "move", "mut", "provide", "race", "scope", "self", "Self", "true", "try", "view")
        private val LEAVING = listOf("break", "continue", "fail", "return")
        /** Blood takes no trait and no service where the type of a value goes. */
        private fun isPlainType(kind: Kind) = kind.isType && kind != Kind.TRAIT && kind != Kind.SERVICE && kind != Kind.BUNDLE
        private val TYPE_WORDS = listOf("Self", "view")
        private val BRACED = setOf("from", "needs", "fails")
        private val ERRORS = setOf(Kind.STRUCT, Kind.ENUM, Kind.TYPE_ALIAS)
        private const val MAX_POPULAR = 40
        private const val MAX_TEXT = 500_000
        private const val MAX_FUNCTIONS = 200
        private val ATTRIBUTES = listOf("budget", "cold", "derive", "export", "inline", "overflow", "prelude", "repr", "target")
        private val DERIVED = listOf("Copy", "Default", "Eq", "Hash", "Ord", "Show")
    }
}
