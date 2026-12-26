package com.jonnyzzz.blood.psi

import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords

/**
 * A type as far as the code says it: by an annotation, a constructor, or what a function returns.
 *
 * @property mention the last name of its path, or its declaration, or nothing for a slice, a tuple or a text
 * @property arguments where each of its type arguments starts
 * @property known what the type parameters in [arguments] stand for
 */
class BloodType(val name: String, val mention: PsiElement?, val arguments: List<PsiElement> = emptyList(), internal val known: Map<PsiElement, BloodType> = emptyMap()) {
    /** The `u8` of `Vec<u8>`, or the one at [index] of `(A, B)`. */
    fun argument(index: Int = 0): BloodType? = Types.at(arguments.getOrNull(index), known)

    companion object {
        const val SLICE = "[]"
        const val TEXT = "str"
        const val TUPLE = "()"
    }
}

/** Finds the types of values, where that takes no more than to follow declarations. */
object Types {
    private const val MAX_DEPTH = 12
    private const val MAX_LISTS = 5

    // Types in the code

    /** The type that is written from [first] on. */
    fun at(first: PsiElement?, known: Map<PsiElement, BloodType> = emptyMap()): BloodType? {
        var part = first
        while (part != null) {
            when {
                part.elementType === BloodElements.BLOCK -> return when (part.firstChild.elementType) {
                    BloodTokens.LBRACKET -> BloodType(BloodType.SLICE, null, parts(next(part.firstChild)), known)
                    BloodTokens.LPAREN -> BloodType(BloodType.TUPLE, null, parts(next(part.firstChild)), known)
                    else -> null
                }
                part is ReferenceElement -> {
                    val sign = next(part)
                    if (sign.elementType === BloodTokens.DOT) {
                        part = next(sign)
                        continue
                    }
                    if (known.isNotEmpty()) targets(part).firstOrNull()?.let(known::get)?.let { return it }
                    return BloodType(plainName(part.text), part, if (sign.elementType === BloodTokens.LT) parts(next(sign)) else emptyList(), known)
                }
                part.elementType === BloodTokens.KEYWORD -> if (part.text == "Self") return own(part) else if (part.text !in TYPE_WORDS) return null
                else -> return null
            }
            part = next(part)
        }
        return null
    }

    private val TYPE_WORDS = setOf("view", "mut", "move", "dyn", "linear")

    /** Where each part of a list starts, such as `A` and `B` in `A, B>`, given its first. */
    fun parts(first: PsiElement?): List<PsiElement> {
        val parts = mutableListOf<PsiElement>()
        var angles = 0
        var isStart = true
        for (part in generateSequence(first) { next(it) }) {
            val type = part.elementType
            if (type in CLOSERS || angles == 0 && (type === BloodTokens.GT || type === BloodTokens.GT_GT)) break
            if (isStart) parts.add(part)
            isStart = type === BloodTokens.COMMA && angles == 0
            if (type === BloodTokens.LT) angles++
            if (type === BloodTokens.GT) angles--
            if (type === BloodTokens.GT_GT) angles -= 2
            if (angles < 0) break
        }
        return parts
    }

    private val CLOSERS = setOf(BloodTokens.RPAREN, BloodTokens.RBRACKET, BloodTokens.RBRACE)

    /** What `Self` means at [element]. */
    fun own(element: PsiElement): BloodType? {
        for (parent in generateSequence(element.parent) { it.parent }.takeWhile { it !is BloodFile }) {
            if (parent.elementType === BloodElements.IMPL) {
                val name = implementedType(parent) ?: return null
                val mention = parent.children.lastOrNull { it is ReferenceElement && plainName(it.text) == name.substringAfterLast('.') }
                return BloodType(name.substringAfterLast('.'), mention)
            }
            if (parent !is NamedElement) continue
            if (parent.kind.isType) return BloodType(parent.name ?: return null, parent)
            // `fn Line.total(self)`
            if (parent.kind == Kind.FUNCTION) parent.owners.lastOrNull()?.let { return BloodType(plainName(it.text), it) }
        }
        return null
    }

    fun declarations(type: BloodType): List<NamedElement> = type.mention.let { if (it is NamedElement) listOf(it) else targets(it) }

    /** What `type A = B` says that `A` is. */
    fun aliased(alias: NamedElement): BloodType? = at(next(generateSequence(alias.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.EQ }))

    /** The namespaces with the functions that a value of a built-in type can be called with. */
    fun library(type: BloodType): List<String> = when (type.name) {
        BloodType.TEXT -> listOf("std.text", "std.str")
        BloodType.SLICE -> if (type.argument()?.name == "u8") listOf("std.bytes", "std.slice") else listOf("std.slice")
        "buf" -> listOf("std.buf")
        in BloodWords.PRIMITIVES -> if (type.name[0] == 'f') listOf("std.${type.name}", "std.math", "std.num") else listOf("std.${type.name}", "std.num", "std.bits")
        else -> emptyList()
    }

    // Types of values

    /** The type of the expression that ends with [last]. */
    fun of(last: PsiElement?, depth: Int = 0): BloodType? {
        if (last == null || depth > MAX_DEPTH) return null
        val before = back(last)
        return when (last.elementType) {
            BloodElements.REFERENCE -> targets(last).singleOrNull()?.let { ofDeclaration(it, receiver(last, depth), depth) }
            BloodElements.STRING_LITERAL -> BloodType(BloodType.TEXT, null)
            BloodTokens.STRING -> if (last.text.startsWith("r")) BloodType(BloodType.TEXT, null) else null
            BloodTokens.KEYWORD -> when (last.text) {
                "self" -> own(last)
                "true", "false" -> BloodType("bool", null)
                else -> null
            }
            // The value of an option, or else of what may fail
            BloodTokens.QUESTION -> of(before, depth + 1)?.let { if (it.name == "Option") it.argument() else it }
            BloodTokens.NUMBER -> if (before.elementType === BloodTokens.DOT) {
                val index = last.text.toIntOrNull() ?: return null
                of(back(before), depth + 1)?.takeIf { it.name == BloodType.TUPLE }?.argument(index)
            } else BloodWords.PRIMITIVES.firstOrNull { it != "str" && last.text.endsWith(it) }?.let { BloodType(it, null) }
            BloodElements.BLOCK -> when (last.firstChild.elementType) {
                BloodTokens.LBRACKET -> if (!isOperand(before) || last.prevSibling !== before) null
                // `a[1..]` is a slice of the same
                else if (generateSequence(last.firstChild) { it.nextSibling }.any { it.elementType === BloodTokens.OPERATOR && it.text.startsWith("..") }) of(before, depth + 1)
                else of(before, depth + 1)?.let(::item)
                BloodTokens.LBRACE -> {
                    val owner = literalOwner(last)
                    if (owner != null) ofConstructor(owner) else callee(last)?.let { ofCall(it, depth) }
                }
                else -> {
                    val callee = callee(last)
                    if (callee != null) ofCall(callee, depth) else if (isOperand(before) && last.prevSibling === before) null else {
                        // `(a)`
                        val inner = parts(next(last.firstChild))
                        if (inner.size == 1) ofExpression(inner[0], depth + 1) else null
                    }
                }
            }
            else -> null
        }
    }

    private fun isOperand(element: PsiElement?) = element is ReferenceElement || element.elementType === BloodElements.BLOCK || element.elementType === BloodTokens.QUESTION ||
        element.elementType === BloodTokens.GT || element.elementType === BloodTokens.GT_GT || element.elementType === BloodTokens.KEYWORD && element?.text == "self"

    /** The `f` of `f(..)`, `f<u8>(..)`, `f { x => .. }` or `f(..) { x => .. }`, given its brackets. */
    internal fun callee(brackets: PsiElement): ReferenceElement? {
        var before = back(brackets)
        val isBrace = brackets.firstChild.elementType === BloodTokens.LBRACE
        if (brackets.prevSibling !== before && !isBrace) return null
        if (isBrace && !isClosure(brackets)) return null
        if (isBrace && before.elementType === BloodElements.BLOCK && before?.firstChild.elementType === BloodTokens.LPAREN) before = back(before)
        if (before.elementType === BloodTokens.GT || before.elementType === BloodTokens.GT_GT) before = behindArguments(before!!)
        return before as? ReferenceElement
    }

    private fun isClosure(block: PsiElement) = generateSequence(block.firstChild) { it.nextSibling }.take(40).any { it.elementType === BloodTokens.FAT_ARROW }

    /** The type of `a` in `a.b`, given the `b`. */
    private fun receiver(member: PsiElement, depth: Int): BloodType? {
        val dot = back(member).takeIf { it.elementType === BloodTokens.DOT } ?: return null
        return if (BloodScope.isLeading(dot)) null else of(back(dot), depth + 1)
    }

    private fun ofConstructor(owner: ReferenceElement): BloodType? {
        val target = targets(owner).singleOrNull() ?: return null
        if (target.kind == Kind.VARIANT) return (target.parent?.parent as? NamedElement)?.let { BloodType(it.name.orEmpty(), it) }
        return at(BloodScope.pathTo(owner)?.first() ?: owner)
    }

    private fun ofCall(callee: ReferenceElement, depth: Int): BloodType? {
        // The compiler has it for each type
        if (callee.text == "clone") receiver(callee, depth)?.let { return it }
        val target = targets(callee).singleOrNull() ?: return null
        return when (target.kind) {
            Kind.FUNCTION -> at(result(target), known(target, callee, depth))
            Kind.STRUCT, Kind.VARIANT -> ofConstructor(callee)
            else -> null
        }
    }

    /** Where the type starts that a function returns. */
    fun result(function: PsiElement): PsiElement? = next(function.node.findChildByType(BloodTokens.ARROW)?.psi)

    /** Where the types of a function's parameters start, by its patterns. The patterns inside a `|T| -> R` type are no parameters. */
    internal fun parameterTypes(function: PsiElement): List<PsiElement?> {
        val parameters = function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS } ?: return emptyList()
        val types = ArrayList<PsiElement?>()
        var isInLambda = false
        var isInDefault = false
        var pattern: PsiElement? = null
        var part = parameters.node.firstChildNode
        while (part != null) {
            val element = part.psi
            val type = part.elementType
            when {
                isInDefault -> {}
                type === BloodTokens.PIPE -> isInLambda = !isInLambda
                isInLambda -> {}
                type === BloodElements.PATTERN -> pattern = element
                type === BloodTokens.COLON && pattern != null -> {
                    types.add(next(element))
                    pattern = null
                }
                type === BloodTokens.EQ && pattern != null -> {
                    types.add(null)
                    pattern = null
                    isInDefault = true
                }
                type === BloodTokens.COMMA -> {
                    if (pattern != null) types.add(null)
                    pattern = null
                }
            }
            if (type === BloodTokens.COMMA && !isInLambda) isInDefault = false
            part = part.treeNext
        }
        if (pattern != null) types.add(null)
        return types
    }

    /** What the type parameters of [function] stand for where it is called as `callee<A>(..)` or `a.callee(..)`. */
    private fun known(function: NamedElement, callee: ReferenceElement, depth: Int): Map<PsiElement, BloodType> {
        val parameters = function.children.filter { it is NamedElement && it.kind == Kind.TYPE_PARAMETER }
        if (parameters.isEmpty()) return emptyMap()
        val sign = next(callee)
        val given = if (sign.elementType === BloodTokens.LT) parts(next(sign)) else emptyList()
        val known = HashMap<PsiElement, BloodType>()
        given.zip(parameters).forEach { (type, parameter) -> at(type)?.let { known[parameter] = it } }
        val receiver = receiver(callee, depth) ?: return known
        val expected = at(parameterTypes(function).firstOrNull()) ?: return known
        targets(expected.mention).firstOrNull()?.takeIf { it in parameters }?.let { known[it] = receiver }
        expected.arguments.forEachIndexed { index, argument ->
            val parameter = targets(argument).firstOrNull()
            if (parameter != null && parameter in parameters) receiver.argument(index)?.let { known.putIfAbsent(parameter, it) }
        }
        return known
    }

    private fun ofDeclaration(target: NamedElement, receiver: BloodType?, depth: Int): BloodType? = when (target.kind) {
        Kind.BINDING -> ofVariable(target, depth)
        Kind.FIELD -> ofField(target, receiver)
        Kind.CONSTANT -> at(annotation(target))
        // `.None`
        Kind.VARIANT -> (target.parent?.parent as? NamedElement)?.let { BloodType(it.name.orEmpty(), it) }
        else -> null
    }

    private fun annotation(target: PsiElement): PsiElement? = next(target.node.findChildByType(BloodTokens.COLON)?.psi)

    /** The type of a field, of a value with the type [owner]. */
    private fun ofField(field: NamedElement, owner: BloodType?): BloodType? = at(annotation(field), arguments(field, owner))

    /** What the type parameters of the type with this [member] stand for in the type [owner]. */
    private fun arguments(member: PsiElement, owner: BloodType?): Map<PsiElement, BloodType> {
        if (owner == null || owner.arguments.isEmpty()) return emptyMap()
        val type = generateSequence(member.parent) { it.parent }.firstOrNull { it is NamedElement && it.kind.isType || it is BloodFile } as? NamedElement ?: return emptyMap()
        val parameters = type.children.filter { it is NamedElement && it.kind == Kind.TYPE_PARAMETER }
        return parameters.withIndex().mapNotNull { (index, parameter) -> owner.argument(index)?.let { parameter to it } }.toMap()
    }

    /** What a list or a slice holds. */
    private fun item(type: BloodType): BloodType? = if (type.name == BloodType.SLICE || type.name in LISTS) type.argument() else null

    private val LISTS = setOf("Vec", "buf", "Set", "OrderedSet", "Deque", "Arena")

    // Types of variables

    private fun ofVariable(variable: NamedElement, depth: Int): BloodType? {
        val pattern = generateSequence(variable.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it.elementType === BloodElements.PATTERN } ?: return null
        val type = matched(pattern, depth) ?: return null
        return inPattern(pattern, variable, type)
    }

    /** The type of what is matched with [pattern]. */
    internal fun matched(pattern: PsiElement, depth: Int = 0): BloodType? {
        val sign = next(pattern)
        val owner = pattern.parent
        val before = back(pattern)
        return when {
            sign.elementType === BloodTokens.COLON -> at(next(sign))
            before.elementType === BloodTokens.KEYWORD && before?.text == "is" -> of(back(before), depth + 1)
            owner.elementType === BloodElements.LET && sign.elementType === BloodTokens.EQ -> ofExpression(next(sign), depth + 1)
            (owner.elementType === BloodElements.LET || owner.elementType === BloodElements.COMPREHENSION) && sign.elementType === BloodTokens.KEYWORD && sign?.text == "in" ->
                ofExpression(next(sign), depth + 1)?.let(::item)
            // `match a { b => .. }`
            owner.elementType === BloodElements.ARM -> of(back(owner.parent), depth + 1)
            owner.elementType === BloodElements.BLOCK -> closureParameter(owner, pattern, depth)
            else -> null
        }
    }

    /** The type of the `x` of `list.map { x => .. }`, by what the function takes. */
    private fun closureParameter(closure: PsiElement, pattern: PsiElement, depth: Int): BloodType? {
        val callee = callee(closure) ?: return null
        val function = targets(callee).singleOrNull()?.takeIf { it.kind == Kind.FUNCTION } ?: return null
        val pipe = parameterTypes(function).lastOrNull()?.takeIf { it.elementType === BloodTokens.PIPE } ?: return null
        val index = closure.children.filter { it.elementType === BloodElements.PATTERN }.indexOf(pattern)
        return at(lambdaParameter(parts(next(pipe)).getOrNull(index)), known(function, callee, depth))
    }

    /** Where the type of one parameter of a `|T, U| -> R` starts, as the parser wraps it in a pattern that also holds `mut`. */
    private fun lambdaParameter(parameter: PsiElement?): PsiElement? {
        if (parameter == null || parameter.elementType !== BloodElements.PATTERN) return parameter
        return generateSequence(parameter.firstChild) { it.nextSibling }.firstOrNull { it.text.isNotBlank() && it.elementType !== BloodTokens.KEYWORD }
    }

    /** The type of the expression that starts with [first], unless an operator makes it something else. */
    private fun ofExpression(first: PsiElement?, depth: Int): BloodType? {
        var last: PsiElement? = null
        for (part in generateSequence(first) { next(it) }) {
            val type = part.elementType
            if (type === BloodTokens.SEMICOLON || type === BloodTokens.COMMA || type in CLOSERS) break
            if (type === BloodTokens.KEYWORD) {
                if (part.text == "else" || part.text == "catch" || part.text == "if") break
                if (part.text !in VALUE_WORDS) return null
            }
            if (type === BloodTokens.OPERATOR) {
                if (part.text == "??") return of(last, depth + 1)?.let { if (it.name == "Option") it.argument() else it }
                return null
            }
            if (type === BloodTokens.EQ || type === BloodElements.CONTROL || type === BloodTokens.PIPE) return null
            last = part
        }
        return of(last, depth + 1)
    }

    private val VALUE_WORDS = setOf("move", "mut", "self", "Self", "true", "false", "view")

    /** The type of [variable] in [pattern], such as `.Some((a, _))`, that is matched with a [type]. */
    private fun inPattern(pattern: PsiElement, variable: PsiElement, type: BloodType): BloodType? {
        val path = generateSequence(variable) { it.parent }.takeWhile { it !== pattern }.toList().asReversed()
        var current: BloodType? = type
        for ((level, part) in path.withIndex()) {
            if (part === variable) break
            current = slot(part, path[level + 1], current ?: return null)
        }
        return current
    }

    /** The type of the part of [brackets] with [inner], where a value of the type [whole] is matched with the brackets and the name in front. */
    private fun slot(brackets: PsiElement, inner: PsiElement, whole: BloodType): BloodType? {
        if (brackets.firstChild.elementType === BloodTokens.LBRACKET) return item(whole)
        var label: String? = null
        var index = 0
        var isInSlot = true
        for (part in generateSequence(back(inner)) { back(it) }) {
            if (part.elementType === BloodTokens.COMMA) {
                index++
                isInSlot = false
            }
            if (isInSlot && part.elementType === BloodTokens.COLON) label = back(part)?.text
        }
        val owner = back(brackets) as? ReferenceElement ?: return if (whole.name == BloodType.TUPLE) whole.argument(index) else null
        val target = BloodScope.member(whole, plainName(owner.text), owner).firstOrNull { it.kind == Kind.VARIANT } ?: targets(owner).singleOrNull() ?: return null
        val fields = BloodScope.fields(target)
        val known = arguments(fields.firstOrNull() ?: target.firstChild, whole)
        if (brackets.firstChild.elementType === BloodTokens.LBRACE) {
            val name = plainName(label ?: inner.text)
            return at(annotation(fields.firstOrNull { it.name == name } ?: return null), known)
        }
        if (fields.isNotEmpty()) return at(annotation(fields.getOrNull(index) ?: return null), known)
        val types = target.children.firstOrNull { it.elementType === BloodElements.BLOCK } ?: return null
        return at(parts(next(types.firstChild)).getOrNull(index), known)
    }

    // What the code around expects

    /** The types that a value that starts with [first] may be of, the likeliest first. */
    fun expected(first: PsiElement, lists: Int = 0): Sequence<BloodType> = sequence {
        val outer = generateSequence(first.parent) { it.parent }.takeWhile { it !is BloodFile }
        val pattern = outer.firstOrNull { it.elementType === BloodElements.PATTERN || it is NamedElement }
        if (pattern.elementType === BloodElements.PATTERN) {
            val whole = matched(pattern!!) ?: return@sequence
            val path = generateSequence(first) { it.parent }.takeWhile { it !== pattern }.toList().asReversed()
            var current: BloodType? = whole
            for (level in 0 until path.size - 1) current = current?.let { slot(path[level], path[level + 1], it) }
            current?.let { yield(it) }
            return@sequence
        }
        val before = back(first)
        val owner = first.parent
        // `[.A, .B]`
        if (owner.elementType === BloodElements.BLOCK && owner.firstChild.elementType === BloodTokens.LBRACKET && before.elementType.let { it === BloodTokens.LBRACKET || it === BloodTokens.COMMA }) {
            if (lists < MAX_LISTS) expected(owner, lists + 1).filter { it.name == BloodType.SLICE || it.name == "Vec" }.forEach { list -> list.argument()?.let { yield(it) } }
            return@sequence
        }
        when (before.elementType) {
            BloodTokens.OPERATOR -> if (before!!.text in COMPARING) of(back(before))?.let { yield(it) }
            BloodTokens.EQ -> {
                val sign = if (owner.elementType === BloodElements.BLOCK) null else
                    generateSequence(back(before)) { back(it) }.takeWhile { it.elementType !== BloodTokens.COMMA }.firstOrNull { it.elementType === BloodTokens.COLON }
                (if (sign != null) at(next(sign)) else of(back(before)))?.let { yield(it) }
            }
            BloodTokens.COLON -> targets(back(before)).firstOrNull()?.let { (if (it.kind == Kind.FIELD) ofField(it, null) else ofDeclaration(it, null, 0))?.let { type -> yield(type) } }
            BloodTokens.LPAREN, BloodTokens.COMMA -> if (owner.firstChild.elementType === BloodTokens.LPAREN) argument(owner, first)?.let { yield(it) }
        }
        val function = outer.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION } ?: return@sequence
        if (before.elementType === BloodTokens.KEYWORD && before?.text == "fail") {
            errors(function).forEach { yield(it) }
            return@sequence
        }
        at(result(function))?.let { yield(it) }
    }

    /** The types in the `fails { .. }` of [function]. */
    private fun errors(function: PsiElement): List<BloodType> {
        val word = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.KEYWORD && it.text == "fails" }
        val block = next(word)?.takeIf { it.elementType === BloodElements.BLOCK } ?: return emptyList()
        return parts(next(block.firstChild)).mapNotNull { at(it) }
    }

    private val COMPARING = setOf("==", "!=", "??")

    private fun argument(brackets: PsiElement, first: PsiElement): BloodType? {
        val callee = callee(brackets) ?: return null
        val target = targets(callee).singleOrNull() ?: return null
        val index = parts(next(brackets.firstChild)).indexOf(first)
        if (target.kind != Kind.FUNCTION) return at(annotation(BloodScope.fields(target).getOrNull(index) ?: return null))
        // The value in front of the dot is the first argument
        val dot = back(callee).takeIf { it.elementType === BloodTokens.DOT }
        val isMethod = dot != null && !BloodScope.isLeading(dot) && targets(back(dot)).let { all -> all.isEmpty() || all.any { !it.kind.isType && it.kind != Kind.NAMESPACE } } && receiver(callee, 0) != null
        return at(parameterTypes(target).getOrNull(if (isMethod) index + 1 else index) ?: return null, known(target, callee, 0))
    }

    /** The type of [element], for completion and documentation. */
    fun ofNamed(element: NamedElement): BloodType? = ofDeclaration(element, null, 0)
}
