package com.jonnyzzz.blood.psi

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.ResolveResult
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.impl.source.resolve.ResolveCache
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import java.lang.ref.Reference

/** Finds what a name means. Types are inferred only in simple cases, so a method may have several targets, and it is soft. */
class BloodReference(element: ReferenceElement) : PsiPolyVariantReferenceBase<PsiElement>(element, wholeRange(element), true) {
    // The IDE's cache, and its guard against endless recursion, find a mention's earlier reference by these
    override fun equals(other: Any?): Boolean = other is BloodReference && other.element == element
    override fun hashCode(): Int = element.hashCode()

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> = Nesting.within(element) {
        ResolveCache.getInstance(element.project).resolveWithCaching(this, { reference, _ ->
            PsiElementResolveResult.createResults(BloodScope.resolve(reference.element as ReferenceElement))
        }, true, incompleteCode)
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        val leaf = element.firstChild
        // `$r#if` in a text would be the variable `r`
        if (element.prevSibling.elementType === BloodTokens.HOLE_NAME && newElementName.startsWith("r#")) return replaceHole(element, newElementName)
        if (isShorthand(element)) replaceName(leaf, "${leaf.text}: $newElementName", BloodElements.PATTERN) else replaceName(leaf, newElementName)
        return element
    }
}

/**
 * What `a.b().c` means depends on `a.b()`, and that on `a`, which may be a variable that depends on others. Thousands of these would
 * overflow the stack. But all of them are further up in the function, so past [LIMIT] they are found from the top on, and each finds
 * those before it in the IDE's cache. The cache forgets a reference that nobody else has, so they are kept until then.
 */
private object Nesting {
    private const val LIMIT = 20
    private val depth = ThreadLocal.withInitial { 0 }

    fun <T> within(element: PsiElement, find: () -> T): T {
        val before = depth.get()
        depth.set(before + 1)
        val kept = ArrayList<BloodReference>()
        try {
            if (before == LIMIT) {
                val declaration = generateSequence(element) { it.parent }.first { it.parent is BloodFile || it.parent == null }
                for (earlier in SyntaxTraverser.psiTraverser(declaration).filter(ReferenceElement::class.java)) {
                    if (earlier === element) break
                    ProgressManager.checkCanceled()
                    val reference = earlier.reference as BloodReference
                    kept.add(reference)
                    reference.multiResolve(false)
                }
            }
            return find()
        } finally {
            Reference.reachabilityFence(kept)
            depth.set(before)
        }
    }
}

/** The field that the `x` of `Point { x }` stands for. */
class FieldReference(element: PsiElement) : PsiReferenceBase<PsiElement>(element, wholeRange(element), true) {
    override fun resolve(): PsiElement? = literalOwner(element.parent)?.let { BloodScope.field(it, plainName(element.text)) }

    override fun handleElementRename(newElementName: String): PsiElement {
        val leaf = element.firstChild
        replaceName(leaf, "$newElementName: ${leaf.text}", BloodElements.PATTERN)
        return element
    }
}

internal fun targets(element: PsiElement?): List<NamedElement> =
    (element as? ReferenceElement)?.let { (it.reference as BloodReference).multiResolve(false).mapNotNull { found -> found.element as? NamedElement } }.orEmpty()

object BloodScope {
    private const val MAX_CHOICES = 8
    private const val MAX_PATH = 100
    private const val MAX_ARGUMENTS = 100
    private const val MAX_ALIASES = 20

    fun resolve(element: ReferenceElement): List<PsiElement> {
        val name = plainName(element.text)
        val parent = element.parent
        if (parent.elementType === BloodElements.ATTRIBUTE) return emptyList()
        val before = back(element)
        // The `Line` of `fn Line.total(..)`
        if (parent is NamedElement && element in parent.owners) {
            val path = parent.owners.takeWhile { it !== element }.map { plainName(it.text) } + name
            val absolute = Paths.absolute(Paths.namespace(element), path.joinToString("."))
            return elements(DeclarationIndex.at(absolute, element.project), element).ifEmpty { byPath(path, element) }
        }
        if (before.elementType === BloodTokens.DOT) {
            val dot = before!!
            if (isLeading(dot)) return variants(dot, name)
            return fitting(behindDot(element, dot, name), element)
        }
        if (next(element).elementType === BloodTokens.COLON) label(element, name)?.let { return it }
        return unqualified(element, name)
    }

    /** Whether nothing is in front of the [dot], as in `.Some(1)`. */
    internal fun isLeading(dot: PsiElement): Boolean {
        val before = back(dot) ?: return true
        val isOperand = before is ReferenceElement || before is NamedElement || before.elementType in OPERAND_ENDS || before.elementType === BloodElements.BLOCK ||
            before.elementType === BloodElements.STRING_LITERAL || before.elementType === BloodElements.CONTROL || before.elementType === BloodTokens.KEYWORD && before.text.let { it == "self" || it == "Self" }
        if (!isOperand) return true
        // `match x { .. }` and `.None` on the next line
        return dot.prevSibling !== before && next(dot)?.text?.firstOrNull()?.isUpperCase() == true
    }

    private val OPERAND_ENDS = setOf(BloodTokens.STRING, BloodTokens.CHAR, BloodTokens.NUMBER, BloodTokens.QUESTION, BloodTokens.GT, BloodTokens.GT_GT)

    // Names with nothing in front

    private fun unqualified(element: PsiElement, name: String): List<PsiElement> {
        variable(element, name)?.let { return listOf(it) }
        if (name in BloodWords.PRIMITIVES) return emptyList()
        return byPath(listOf(name), element)
    }

    /** What code in the namespace of [from] means with [path]: something there, or in a namespace around it, or from the prelude, or by its whole path. */
    internal fun byPath(path: List<String>, from: PsiElement): List<NamedElement> {
        val joined = path.joinToString(".")
        var namespace = Paths.namespace(from)
        while (true) {
            val places = DeclarationIndex.at(Paths.join(namespace, joined), from.project)
            // Many files may be in a namespace, and any of them shows what it is
            if (places.isNotEmpty() && places.all { it.declaration.kind == Kind.NAMESPACE }) return elements(DeclarationIndex.nearest(places, from).sortedBy { it.file.path }.take(1), from)
            elements(places.filter { it.declaration.kind != Kind.NAMESPACE }, from).let { if (it.isNotEmpty()) return it }
            if (namespace.isEmpty()) break
            namespace = Paths.parent(namespace)
        }
        val first = DeclarationIndex.prelude(from.project).filter { it.declaration.name == path.first() }
        if (path.size == 1) return elements(first, from)
        // `Vec.new` is `std.Vec.new`
        return first.map { Paths.join(it.declaration.container, joined) }.distinct().flatMap { elements(DeclarationIndex.at(it, from.project), from) }
    }

    /** Those of [places] that are the nearest, if they aren't too many to choose from. */
    private fun elements(places: List<Place>, from: PsiElement): List<NamedElement> =
        DeclarationIndex.nearest(places, from).takeIf { it.size <= MAX_CHOICES }.orEmpty().mapNotNull { it.element(from.manager) }

    // Names behind a dot

    /** A type may have a field and a function of the same name: `a.size` is the field, and `a.size()` calls the function. */
    private fun fitting(found: List<PsiElement>, element: PsiElement): List<PsiElement> {
        if (found.size < 2) return found
        val isCall = isCalled(element)
        val (functions, others) = found.partition { (it as? NamedElement)?.kind == Kind.FUNCTION }
        return if (functions.isEmpty() || others.none { (it as? NamedElement)?.kind == Kind.FIELD }) found else if (isCall) functions else others
    }

    private fun behindDot(element: ReferenceElement, dot: PsiElement, name: String): List<PsiElement> {
        val before = back(dot)!!
        if (before.elementType === BloodTokens.KEYWORD && before.text == "Self") return Types.own(before)?.let { member(it, name, element) }.orEmpty()
        val qualifier = if (before.elementType === BloodTokens.GT || before.elementType === BloodTokens.GT_GT) behindArguments(before) else before
        if (qualifier is ReferenceElement) {
            val path = pathTo(qualifier)
            // Each of its names would look at all before it
            if (path != null && path.size > MAX_PATH) return emptyList()
            if (path != null && !isVariable(path.first())) {
                byPath(path.map { plainName(it.text) } + name, element).let { if (it.isNotEmpty()) return it }
                for (owner in targets(qualifier)) {
                    if (owner.kind == Kind.NAMESPACE) continue
                    val type = if (owner.kind.isType || owner.kind == Kind.TYPE_PARAMETER) BloodType(owner.name.orEmpty(), owner) else Types.of(qualifier)
                    type?.let { member(it, name, element) }.orEmpty().let { if (it.isNotEmpty()) return it }
                }
                // A namespace or a type of a package that isn't here
                if (targets(qualifier).isEmpty()) {
                    val last = plainName(qualifier.text)
                    return elements(DeclarationIndex.named(name, scope(element)) { it.container == last || it.container.endsWith(".$last") }, element)
                }
                return emptyList()
            }
        }
        val type = Types.of(before)
        if (type != null) return member(type, name, element).ifEmpty { ofTraits(name, element) }
        return guess(name, element)
    }

    /** Whether arguments follow, maybe behind type arguments: `a<b, c>(..)`, and not `a < b`. */
    internal fun isCalled(element: PsiElement): Boolean {
        var part = next(element)
        if (part.elementType === BloodTokens.LT) {
            var angles = 0
            for (step in 0..MAX_ARGUMENTS) {
                when (part.elementType) {
                    BloodTokens.LT -> angles++
                    BloodTokens.GT -> angles--
                    BloodTokens.GT_GT -> angles -= 2
                    null, BloodTokens.OPERATOR, BloodTokens.SEMICOLON, BloodTokens.EQ, BloodTokens.KEYWORD -> return false
                }
                part = next(part)
                if (angles <= 0) break
            }
        }
        return part.elementType === BloodElements.BLOCK && part?.firstChild.elementType === BloodTokens.LPAREN
    }

    /** Whether [element] is behind a value whose type isn't known, so that only its name tells what it means. */
    internal fun isGuess(element: ReferenceElement): Boolean {
        val dot = back(element).takeIf { it.elementType === BloodTokens.DOT } ?: return false
        if (BloodScope.isLeading(dot)) return false
        val before = back(dot)
        return !(before is ReferenceElement && targets(before).any { it.kind == Kind.NAMESPACE || it.kind.isType || it.kind == Kind.TYPE_PARAMETER }) && Types.of(before) == null
    }

    /** The types and traits that have a field, or a function if it [isCall], with that [name]. */
    internal fun owners(name: String, isCall: Boolean, from: PsiElement): Set<String> =
        DeclarationIndex.named(name, scope(from)) { it.kind == (if (isCall) Kind.FUNCTION else Kind.FIELD) && it.container.substringAfterLast('.').firstOrNull()?.isUpperCase() == true }
            .mapTo(HashSet()) { it.declaration.container }

    /** Fields and functions of types with that name, if only a few may be meant. */
    private fun guess(name: String, from: PsiElement): List<PsiElement> =
        elements(DeclarationIndex.named(name, scope(from)) { it.kind == Kind.FIELD || it.kind == Kind.FUNCTION && it.container.substringAfterLast('.').firstOrNull()?.isUpperCase() == true }, from)

    /** Functions of traits that a type may implement. Without arguments behind it, the name is a field that isn't known. */
    private fun ofTraits(name: String, from: PsiElement): List<NamedElement> =
        if (next(from).elementType.let { it !== BloodElements.BLOCK && it !== BloodTokens.LT }) emptyList() else elements(DeclarationIndex.named(name, scope(from)) { it.kind == Kind.FUNCTION && !it.isInImpl && it.container.substringAfterLast('.').firstOrNull()?.isUpperCase() == true }, from)
            .filter { it.parent?.parent.elementType === BloodElements.TRAIT }

    private fun scope(from: PsiElement) = GlobalSearchScope.allScope(from.project)

    /** All names of `a.b.c`, up to [last], if they are only names. Of more than [MAX_PATH], only the last ones. */
    internal fun pathTo(last: ReferenceElement): List<ReferenceElement>? {
        val path = ArrayDeque(listOf(last))
        while (path.size <= MAX_PATH) {
            val dot = back(path.first()).takeIf { it.elementType === BloodTokens.DOT } ?: return path
            if (isLeading(dot)) return null
            path.addFirst(back(dot) as? ReferenceElement ?: return null)
        }
        return path
    }

    private fun isVariable(name: PsiElement): Boolean = variable(name, plainName(name.text))?.kind == Kind.BINDING

    /** What a value of [type] has as [name]. Aliases may stand for each other, so it follows only so many: [depth] counts them. */
    internal fun member(type: BloodType, name: String, from: PsiElement, depth: Int = 0, seen: MutableSet<NamedElement> = HashSet()): List<NamedElement> {
        if (depth > MAX_ALIASES) return emptyList()
        for (declaration in Types.declarations(type)) {
            // Two aliases of the same name that stand for each other would double the work with each step
            if (!seen.add(declaration)) continue
            val found = when (declaration.kind) {
                Kind.TYPE_PARAMETER -> bounds(declaration).flatMap { member(BloodType(it.name.orEmpty(), it), name, from, depth + 1, seen) }
                Kind.TYPE_ALIAS -> elements(DeclarationIndex.at(Paths.join(declaration.path, name), from.project), from)
                    .ifEmpty { Types.aliased(declaration)?.let { member(it, name, from, depth + 1, seen) }.orEmpty() }
                else -> {
                    val own = declaration.path
                    elements(DeclarationIndex.at(Paths.join(own, name), from.project), from)
                        .ifEmpty { elements(DeclarationIndex.implementedFor(own, from.project) { it.name == name }, from) }
                }
            }
            if (found.isNotEmpty()) return found
        }
        for (path in Types.library(type)) elements(DeclarationIndex.at("$path.$name", from.project), from).let { if (it.isNotEmpty()) return it }
        return emptyList()
    }

    /** The traits in `T: A + B`. */
    internal fun bounds(parameter: PsiElement): List<NamedElement> {
        val found = mutableListOf<NamedElement>()
        var angles = 0
        for (part in generateSequence(parameter.nextSibling) { it.nextSibling }) {
            when (part.elementType) {
                BloodTokens.LT -> angles++
                BloodTokens.GT, BloodTokens.GT_GT -> if (--angles < 0) break
                BloodTokens.COMMA -> if (angles == 0) break
                BloodElements.REFERENCE -> if (angles == 0 && next(part).elementType !== BloodTokens.DOT) targets(part).filterTo(found) { it.kind == Kind.TRAIT }
            }
        }
        return found
    }

    // Variants and fields

    /** The `.Some` of an enum that is known from the code around, or else of the enums that have one. */
    private fun variants(dot: PsiElement, name: String): List<PsiElement> {
        Types.expected(dot).forEach { type -> member(type, name, dot).let { if (it.isNotEmpty()) return it } }
        val all = DeclarationIndex.named(name, scope(dot)) { it.kind == Kind.VARIANT }
        val common = DeclarationIndex.prelude(dot.project).filter { it.declaration.kind == Kind.ENUM }.mapTo(mutableSetOf()) { it.declaration.run { Paths.join(container, this.name) } }
        // `.Ok` is that of `Result` more often than not
        return all.filter { it.declaration.container in common }.let { if (it.isNotEmpty()) elements(it, dot) else elements(all, dot) }
    }

    fun field(owner: ReferenceElement, name: String): NamedElement? =
        targets(owner).firstNotNullOfOrNull { fieldsByName(it)[name] }

    /** A label for each field of a big struct would else go over all of them each time. */
    private fun fieldsByName(target: NamedElement): Map<String, NamedElement> = CachedValuesManager.getCachedValue(target) {
        CachedValueProvider.Result.create(fields(target).filter { it.name != null }.associateBy { it.name!! }, PsiModificationTracker.MODIFICATION_COUNT)
    }

    /** The fields of a struct, of a variant, or of what a type alias stands for. */
    internal fun fields(target: NamedElement): List<NamedElement> = when (target.kind) {
        Kind.STRUCT, Kind.VARIANT -> body(target)?.children.orEmpty().filterIsInstance<NamedElement>().filter { it.kind == Kind.FIELD }
        Kind.TYPE_ALIAS -> Types.aliased(target)?.let(Types::declarations).orEmpty().filter { it.kind == Kind.STRUCT }.flatMap(::fields)
        else -> emptyList()
    }

    /** The braces with the members of a type, or with the code of a function. */
    fun body(target: PsiElement): PsiElement? =
        generateSequence(target.lastChild) { it.prevSibling }.firstOrNull { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LBRACE }

    /** The `x` of `Point { x: 1 }` or of `move_to(x: 1)`, or nothing if it isn't one. */
    private fun label(element: ReferenceElement, name: String): List<PsiElement>? {
        val block = element.parent
        if (block.elementType !== BloodElements.BLOCK) return null
        // Only a line break may stand between two fields
        if (block.firstChild.elementType === BloodTokens.LBRACE) return literalOwner(block)?.let { listOfNotNull(field(it, name)) }
        if (back(element).elementType.let { it !== BloodTokens.COMMA && it !== BloodTokens.LPAREN }) return null
        if (block.firstChild.elementType !== BloodTokens.LPAREN) return null
        val callee = Types.callee(block) ?: return null
        return targets(callee).flatMap { target ->
            // All labels together are the last argument, and each is a field of it
            val owners = if (target.kind == Kind.FUNCTION) Types.at(Types.parameterTypes(target).lastOrNull())?.let(Types::declarations).orEmpty() else listOf(target)
            owners.mapNotNull { fieldsByName(it)[name] }
        }
    }

    // Variables

    /** The variables, parameters and type parameters that code at [element] can see, the nearest first. */
    fun variables(element: PsiElement): Sequence<NamedElement> = sequence {
        var child = element
        while (child !is BloodFile) {
            val owner = child.parent ?: return@sequence
            if (owner is BloodFile) return@sequence
            for (sibling in scopesBefore(child)) when (sibling.elementType) {
                BloodElements.PATTERN -> if (!isDeclaredFor(sibling, child)) yieldAll(bindings(sibling))
                BloodElements.LET -> firstPattern(sibling)?.let { yieldAll(bindings(it)) }
                BloodElements.PARAMETERS -> sibling.children.filter { it.elementType === BloodElements.PATTERN }.forEach { yieldAll(bindings(it)) }
            }
            // `<M: Model<S>, S>`
            if (owner is NamedElement || owner.elementType === BloodElements.IMPL) {
                yieldAll(scopesIn(owner).filterIsInstance<NamedElement>().filter { it.kind == Kind.TYPE_PARAMETER })
            }
            // `[x for x in xs]`
            if (owner.elementType === BloodElements.BLOCK && child.elementType !== BloodElements.COMPREHENSION && owner.firstChild.elementType === BloodTokens.LBRACKET) {
                for (loop in scopesIn(owner)) if (loop.elementType === BloodElements.COMPREHENSION) firstPattern(loop)?.let { yieldAll(bindings(it)) }
            }
            child = owner
        }
    }

    /**
     * The nearest of the [variables] with this [name]. A function may have thousands of others, and thousands of mentions, so it
     * doesn't go over all of them.
     */
    fun variable(element: PsiElement, name: String): NamedElement? {
        var child = element
        while (child !is BloodFile) {
            val owner = child.parent ?: return null
            if (owner is BloodFile) return null
            val same = bindingsByName(owner)[name]
            if (same != null) {
                val offset = child.textRange.startOffset
                val end = same.binarySearch { it.first.textRange.startOffset.compareTo(offset) }.let { if (it < 0) -it - 1 else it }
                for ((scope, binding) in same.subList(0, end).asReversed()) {
                    if (scope.elementType === BloodElements.TYPE_PARAMETER || scope.elementType === BloodElements.COMPREHENSION) continue
                    if (scope.elementType !== BloodElements.PATTERN || !isDeclaredFor(scope, child)) return binding
                }
                if (owner is NamedElement || owner.elementType === BloodElements.IMPL) same.firstOrNull { it.first.elementType === BloodElements.TYPE_PARAMETER }?.let { return it.second }
                if (owner.elementType === BloodElements.BLOCK && child.elementType !== BloodElements.COMPREHENSION && owner.firstChild.elementType === BloodTokens.LBRACKET) {
                    same.firstOrNull { it.first.elementType === BloodElements.COMPREHENSION }?.let { return it.second }
                }
            }
            child = owner
        }
        return null
    }

    /** The first binding of each name in each of the scopes in [owner], with that scope, in their order. */
    private fun bindingsByName(owner: PsiElement): Map<String, List<Pair<PsiElement, NamedElement>>> {
        if (scopesIn(owner).isEmpty()) return emptyMap()
        return CachedValuesManager.getCachedValue(owner) {
            val found = HashMap<String, MutableList<Pair<PsiElement, NamedElement>>>()
            for (scope in scopesIn(owner)) {
                val bindings = when (scope.elementType) {
                    BloodElements.PATTERN -> bindings(scope)
                    BloodElements.LET, BloodElements.COMPREHENSION -> firstPattern(scope)?.let(::bindings).orEmpty()
                    BloodElements.PARAMETERS -> scope.children.filter { it.elementType === BloodElements.PATTERN }.flatMap(::bindings)
                    BloodElements.TYPE_PARAMETER -> listOf(scope as NamedElement)
                    else -> emptyList()
                }
                for (binding in bindings) {
                    val same = found.getOrPut(binding.name ?: continue) { ArrayList(1) }
                    if (same.lastOrNull()?.first !== scope) same.add(scope to binding)
                }
            }
            CachedValueProvider.Result.create(found, owner.containingFile)
        }
    }

    /** The `x` of `let x = a` and of `for x in a` isn't in scope in `a`, and that of `|x| a` only there. */
    private fun isDeclaredFor(pattern: PsiElement, code: PsiElement): Boolean {
        val owner = pattern.parent
        // First, as a function may have thousands of parameters
        if (owner.elementType === BloodElements.BLOCK) return isBehindPipeClosure(pattern, code)
        if (owner.elementType !== BloodElements.LET && owner.elementType !== BloodElements.COMPREHENSION) return false
        if (firstPattern(owner) !== pattern) return false
        if (owner.elementType === BloodElements.LET) return true
        return generateSequence(next(pattern)) { next(it) }.takeWhile { it.textRange.startOffset < code.textRange.startOffset }.none { it.elementType === BloodTokens.KEYWORD && it.text == "if" }
    }

    /** The next argument in `f(|x| x, y)`. */
    private fun isBehindPipeClosure(pattern: PsiElement, code: PsiElement): Boolean {
        var isInBody = false
        var part = next(pattern)
        while (part != null && part.textRange.startOffset < code.textRange.startOffset) {
            when (part.elementType) {
                // An arm of a `match`, or `{ a, b => .. }`
                BloodTokens.FAT_ARROW, BloodTokens.SEMICOLON -> return false
                // `|f: |A, B| -> C|`
                BloodTokens.COLON -> if (!isInBody && next(part).elementType === BloodTokens.PIPE) part = generateSequence(next(next(part))) { next(it) }.firstOrNull { it.elementType === BloodTokens.PIPE } ?: return false
                BloodTokens.PIPE -> isInBody = true
                BloodTokens.LT -> part = Expressions.typesEnd(part) ?: part
                BloodTokens.COMMA -> if (isInBody) return true
            }
            part = next(part)
        }
        return false
    }

    internal fun firstPattern(owner: PsiElement): PsiElement? = owner.children.firstOrNull { it.elementType === BloodElements.PATTERN }

    internal fun bindings(pattern: PsiElement): Collection<NamedElement> = PsiTreeUtil.findChildrenOfType(pattern, NamedElement::class.java)
}
