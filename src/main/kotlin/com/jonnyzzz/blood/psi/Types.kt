package com.jonnyzzz.blood.psi

import com.intellij.psi.PsiComment
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.PsiWhiteSpace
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
 * @property inferred finds the type arguments of a value whose type isn't written anywhere, such as `[1u8, 2]`
 */
class BloodType(
    val name: String,
    val mention: PsiElement?,
    val arguments: List<PsiElement> = emptyList(),
    internal val known: Map<PsiElement, BloodType> = emptyMap(),
    private val inferred: ((Int) -> BloodType?)? = null,
) {
    internal val isGeneric get() = arguments.isNotEmpty() || inferred != null

    /** The `u8` of `Vec<u8>`, or the one at [index] of `(A, B)`. */
    fun argument(index: Int = 0): BloodType? = if (inferred != null) inferred.invoke(index) else Types.at(arguments.getOrNull(index), known)

    companion object {
        const val SLICE = "[]"
        const val TEXT = "str"
        const val TUPLE = "()"
        const val BOOL = "bool"
    }
}

/** Finds the types of values, where that takes no more than to follow declarations. */
object Types {
    private const val MAX_DEPTH = 12
    private const val MAX_LISTS = 5

    /** Nobody writes a longer expression, but a generator may. */
    private const val MAX_PARTS = 2000

    /** Of the operands of a sum, or the branches of an `if`, which have the same type. More would take too long where none is known. */
    private const val MAX_TRIED = 2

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
        "simd" -> type.argument()?.let { lane -> listOf("std.simd.${lane.name}x${type.arguments.getOrNull(1)?.text}", "std.simd") }.orEmpty()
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
            BloodElements.STRING_LITERAL -> if (before is ReferenceElement && last.prevSibling === before) ofTagged(before, depth) else BloodType(BloodType.TEXT, null)
            BloodTokens.STRING -> if (last.text.startsWith("r")) BloodType(BloodType.TEXT, null) else if (last.text.startsWith("b")) BloodType(BloodType.SLICE, null) { BloodType("u8", null) } else null
            BloodTokens.CHAR -> number(last)
            BloodTokens.KEYWORD -> when (last.text) {
                "self" -> own(last)
                "true", "false" -> BloodType(BloodType.BOOL, null)
                else -> null
            }
            // The value of an option, or else of what may fail
            BloodTokens.QUESTION -> of(before, depth + 1)?.let { if (it.name == "Option" && !mayFail(before!!)) it.argument() else it }
            BloodTokens.NUMBER -> if (before.elementType === BloodTokens.DOT) {
                val index = last.text.toIntOrNull() ?: return null
                of(back(before), depth + 1)?.takeIf { it.name == BloodType.TUPLE }?.argument(index)
            } else suffix(last)?.let { BloodType(it, null) } ?: number(last)
            BloodElements.BLOCK -> when (last.firstChild.elementType) {
                BloodTokens.LBRACKET -> if (!isOperand(before) || last.prevSibling !== before) ofList(last, depth)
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
                        val inner = values(last)
                        if (inner.size > 1) BloodType(BloodType.TUPLE, null) { ofExpression(inner.getOrNull(it), depth + 1) } else ofExpression(inner.firstOrNull(), depth + 1, true)
                    }
                }
            }
            else -> null
        }
    }

    private fun isOperand(element: PsiElement?) = element is ReferenceElement || element.elementType === BloodElements.BLOCK || element.elementType === BloodTokens.QUESTION ||
        element.elementType === BloodTokens.STRING || element.elementType === BloodElements.STRING_LITERAL ||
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

    internal fun isClosure(block: PsiElement) = generateSequence(block.firstChild) { it.nextSibling }.take(40).any { it.elementType === BloodTokens.FAT_ARROW }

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
        if (callee.text == "clone" && back(callee).elementType === BloodTokens.DOT && !BloodScope.isLeading(back(callee)!!)) receiver(callee, depth).let { type -> if (type != null || targets(back(back(callee))).none { it.kind.isType || it.kind == Kind.NAMESPACE }) return type }
        val target = targets(callee).singleOrNull() ?: return null
        return when (target.kind) {
            Kind.FUNCTION -> at(result(target), known(target, callee, depth))?.takeIf { type -> targets(type.mention).none { it.kind == Kind.TYPE_PARAMETER && it.parent === target } }
            Kind.STRUCT, Kind.VARIANT -> ofConstructor(callee)
            else -> null
        }
    }

    /** Where the type starts that a function returns. */
    fun result(function: PsiElement): PsiElement? = next(function.node.findChildByType(BloodTokens.ARROW)?.psi)

    /** A parameter as it is written in the [source], and on one line as [text], from [first] to [last], and where its [type] starts, which `self` has none of. The [equals] is in front of its default value. */
    internal class Parameter(val source: String, val type: PsiElement?, val first: PsiElement, val last: PsiElement, val equals: PsiElement?) {
        val text: String get() = source.replace(GAP, " ")
        val range: TextRange get() = TextRange(first.textRange.startOffset, last.textRange.endOffset)
        val name: NamedElement? get() = generateSequence(first) { next(it) }.takeWhile { it !== type }.firstNotNullOfOrNull { part -> part as? NamedElement ?: PsiTreeUtil.findChildOfType(part, NamedElement::class.java) }
    }

    internal fun parameters(function: PsiElement): List<Parameter> {
        val brackets = function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS } ?: return emptyList()
        val parameters = ArrayList<Parameter>()
        val code = brackets.text
        var start: PsiElement? = null
        var end: PsiElement? = null
        var type: PsiElement? = null
        var angles = 0
        var isInClosure = false
        var isInDefault = false
        var equals: PsiElement? = null
        fun add() {
            val source = start?.let { code.substring(it.startOffsetInParent, end!!.startOffsetInParent + end!!.textLength) } ?: return
            parameters.add(Parameter(source, type, start!!, end!!, equals))
            start = null
            type = null
            equals = null
            angles = 0
            isInClosure = false
            isInDefault = false
        }
        for (part in generateSequence(next(brackets.firstChild)) { next(it) }) {
            val sign = part.elementType
            if (sign === BloodTokens.RPAREN) break
            // While one types, the next parameter may follow an open `<` or `|`
            if (sign === BloodTokens.COMMA && (!isInClosure && (isInDefault || angles <= 0) || next(part).let { it.elementType === BloodElements.PATTERN && next(it).elementType === BloodTokens.COLON })) {
                add()
                continue
            }
            if (start == null) if (sign === BloodElements.ATTRIBUTE) continue else start = part
            end = part
            when {
                // `f: |u8, u8| -> u8 = |a, b| a`
                isInDefault -> if (sign === BloodTokens.PIPE) isInClosure = !isInClosure && back(part).elementType === BloodTokens.EQ
                sign === BloodTokens.EQ -> {
                    isInDefault = true
                    equals = part
                }
                // The patterns in the `|A, B|` of a type are no parameters
                sign === BloodTokens.PIPE -> isInClosure = !isInClosure
                isInClosure -> {}
                sign === BloodTokens.COLON -> if (type == null) type = next(part)
                sign === BloodTokens.LT -> angles++
                sign === BloodTokens.GT -> angles--
                sign === BloodTokens.GT_GT -> angles -= 2
            }
        }
        add()
        return parameters
    }

    private val GAP = Regex("\\s+")

    /** Where the types of a function's parameters start. */
    internal fun parameterTypes(function: PsiElement): List<PsiElement?> = parameters(function).map { it.type }

    /** What the type parameters of [function] stand for where it is called as `callee<A>(..)` or `a.callee(..)`. */
    private fun known(function: NamedElement, callee: ReferenceElement, depth: Int): Map<PsiElement, BloodType> {
        val parameters = function.children.filter { it is NamedElement && it.kind == Kind.TYPE_PARAMETER }
        if (parameters.isEmpty()) return emptyMap()
        val sign = next(callee)
        val given = if (sign.elementType === BloodTokens.LT) parts(next(sign)) else emptyList()
        val known = HashMap<PsiElement, BloodType>()
        given.zip(parameters).forEach { (type, parameter) -> at(type)?.let { known[parameter] = it } }
        val receiver = receiver(callee, depth)
        if (receiver == null) {
            // `max(a, 1)`
            val values = brackets(callee)?.let(::values) ?: return known
            parameterTypes(function).zip(values).groupBy({ targets(it.first).firstOrNull() }, { it.second }).forEach { (parameter, given) ->
                if (parameter != null && parameter in parameters && parameter !in known) given.asSequence().filter { isIndependent(it) && !isPlain(expression(it), depth) }.take(MAX_TRIED).firstNotNullOfOrNull { ofExpression(it, depth + 1) }?.let { known[parameter] = it }
            }
            return known
        }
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
        if (owner == null || !owner.isGeneric) return emptyMap()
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
                ofBounds(next(sign), depth + 1) ?: ofExpression(next(sign), depth + 1)?.let(::item)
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

    /** Where the type of one parameter of a `|T, mut U| -> R` starts, which the parser takes for a pattern. */
    private fun lambdaParameter(parameter: PsiElement?): PsiElement? =
        if (parameter.elementType === BloodElements.PATTERN) parameter!!.firstChild.let { if (it is PsiWhiteSpace || it is PsiComment) next(it) else it } else parameter

    // Types of expressions with operators. Only numbers have arithmetic, and both sides of it are of one type.

    /**
     * The type of the expression that starts with [first]. A plain number may still get its type from later code, unless [isSettled], as in
     * `(1 + 2).to_u8()`.
     */
    /** The type of the expression from [first] to [last]. A number that the code around may give a type has none. */
    internal fun ofCode(first: PsiElement, last: PsiElement): BloodType? {
        if (first.elementType === BloodElements.CONTROL || first.elementType === BloodTokens.KEYWORD && first.text == "match") return ofExpression(first, 0)
        val parts = generateSequence(first) { next(it) }.take(MAX_PARTS).takeWhile { back(it) !== last }.toList()
        return if (isPlain(parts, 0)) null else ofParts(parts, 0)
    }

    private fun ofExpression(first: PsiElement?, depth: Int, isSettled: Boolean = false): BloodType? {
        if (first == null || depth > MAX_DEPTH) return null
        if (first.elementType === BloodElements.CONTROL) return ofBranches(branches(first), depth)
        val parts = expression(first)
        if (first.elementType === BloodTokens.KEYWORD && first.text == "match") {
            val arms = parts.last().takeIf { it.elementType === BloodElements.BLOCK && it.children.firstOrNull().elementType === BloodElements.ARM } ?: return null
            return ofBranches(arms.children.asSequence().map { arm -> generateSequence(arm.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.FAT_ARROW }?.let(::next)?.let(::inBlock) }, depth)
        }
        if (parts.size == 1 && isCode(first)) return ofExpression(inBlock(first), depth + 1)
        return if (isPlain(parts, depth)) numberIn(parts).takeIf { isSettled } else ofParts(parts, depth)
    }

    private fun ofParts(parts: List<PsiElement>, depth: Int): BloodType? {
        if (parts.isEmpty() || depth > MAX_DEPTH) return null
        // The `<` and `>` of `Vec.new<u8>()` are no operators
        val arguments = HashSet<PsiElement>()
        for (part in parts) if (part.elementType === BloodTokens.LT && part !in arguments) Expressions.typesEnd(part)?.let { end -> generateSequence(part) { next(it) }.takeWhile { it !== end }.forEach(arguments::add).also { arguments.add(end) } }
        val signs = parts.indices.filter { parts[it].elementType in SIGNS && parts[it] !in arguments }
        // A closure
        if (parts[0].elementType === BloodTokens.PIPE || parts[0].text == "||") return null
        val binary = signs.filter { it > 0 && !isPrefixed(parts[it - 1]) }
        binary.firstOrNull { parts[it].text == "??" }?.let { sign ->
            val left = ofParts(parts.subList(0, sign), depth + 1)
            return (if (left?.name == "Option") left.argument() else left) ?: parts.subList(sign + 1, parts.size).takeIf { !isPlain(it, depth) }?.let { ofParts(it, depth + 1) }
        }
        if (binary.any { parts[it].text !in ARITHMETIC && parts[it].text !in COMPARISONS }) return null
        if (parts.any { it.elementType === BloodTokens.KEYWORD && it.text == "is" } || binary.any { parts[it].text.let { sign -> sign == "&&" || sign == "||" } }) return BloodType(BloodType.BOOL, null)
        val comparison = binary.firstOrNull { parts[it].text in COMPARISONS }
        // There, each of the lanes is compared
        if (comparison != null) return if (ofParts(parts.subList(0, comparison), depth + 1)?.name == "simd") null else BloodType(BloodType.BOOL, null)
        if (binary.isEmpty()) return ofOperand(parts, depth)
        return (listOf(-1) + binary + parts.size).zipWithNext { from, to -> parts.subList(from + 1, to) }.asSequence().filter { !isPlain(it, depth) }.take(MAX_TRIED).firstNotNullOfOrNull { ofOperand(it, depth) }
    }

    /** The type of `-a.b(c)?`, which has no other operators than those in front. */
    private fun ofOperand(parts: List<PsiElement>, depth: Int): BloodType? {
        val value = parts.dropWhile { it.elementType === BloodTokens.OPERATOR }
        if (value.isEmpty()) return null
        // Of a vector, it is another vector
        if (parts[0].text == "!") return ofOperand(parts.drop(1), depth + 1)?.let { if (it.name == "simd") it else BloodType(BloodType.BOOL, null) }
        val isTried = value[0].elementType === BloodTokens.KEYWORD && value[0].text == "try"
        if (value.drop(if (isTried) 1 else 0).any { it.elementType === BloodTokens.KEYWORD && it.text !in VALUE_WORDS }) return null
        if (isTried && value.size == 2 && isCode(value[1])) {
            val first = inBlock(value[1])
            // `try { .. } catch { .. }`
            if (next(value[1]).let { it.elementType === BloodTokens.KEYWORD && it?.text == "catch" }) return ofExpression(first, depth + 1)
            // All errors in it have to be of one type
            val question = generateSequence(next(value[1].firstChild)) { next(it) }.take(MAX_PARTS)
                .flatMap { if (it.elementType === BloodElements.LET) generateSequence(it.firstChild) { part -> next(part) }.take(MAX_PARTS) else sequenceOf(it) }.firstOrNull { it.elementType === BloodTokens.QUESTION && mayFail(back(it)!!) } ?: return null
            return result(errorOf(back(question)!!) ?: return null) { ofExpression(first, depth + 1) }
        }
        return if (isTried) ofTried(value.last(), depth + 1) else of(value.last(), depth + 1)
    }

    /** The type of `html"<p>"`, for which the compiler calls `html.begin(..)` and then `finish` of what that returns. */
    private fun ofTagged(tag: ReferenceElement, depth: Int): BloodType? {
        val path = BloodScope.pathTo(tag) ?: return null
        val begin = BloodScope.byPath(path.map { plainName(it.text) } + "begin", tag).singleOrNull { it.kind == Kind.FUNCTION } ?: return null
        val finish = at(result(begin))?.let { BloodScope.member(it, "finish", tag, depth) }?.singleOrNull() ?: return null
        return at(result(finish))
    }

    /** Whether a `?` behind the [call] is for its errors, and leaves an option as it is. */
    private fun mayFail(call: PsiElement): Boolean = call.elementType === BloodElements.BLOCK && callee(call)?.let(::targets)?.singleOrNull()?.let { it.kind == Kind.FUNCTION && errorBlock(it) != null } == true

    /** `try f()` is a `Result`, if `f` fails with one type of errors. */
    private fun ofTried(call: PsiElement, depth: Int): BloodType? = if (mayFail(call)) errorOf(call)?.let { error -> result(error) { of(call, depth) } } else null

    private fun errorOf(call: PsiElement): BloodType? = callee(call)?.let(::targets)?.singleOrNull()?.let(::errors)?.singleOrNull()

    private fun result(error: BloodType, value: () -> BloodType?): BloodType? {
        val result = BloodScope.byPath(listOf("std", "Result"), error.mention ?: return null).singleOrNull() ?: return null
        return BloodType("Result", result) { if (it == 0) value() else error }
    }

    /** `[a, b]`, `[a; 3]` and `[a for b in c]`. */
    private fun ofList(brackets: PsiElement, depth: Int): BloodType? {
        val first = next(brackets.firstChild)?.takeIf { it.elementType !== BloodTokens.RBRACKET } ?: return null
        val isMade = brackets.children.any { it.elementType === BloodElements.COMPREHENSION }
        val list = if (isMade) BloodScope.byPath(listOf("std", "Vec"), brackets).singleOrNull() ?: return null else null
        return BloodType(if (isMade) "Vec" else BloodType.SLICE, list) { if (it == 0) ofExpression(first, depth + 1) else null }
    }

    /** The type of the numbers in `a..b`, or nothing if that is no range. */
    private fun ofBounds(first: PsiElement?, depth: Int): BloodType? {
        val parts = expression(first ?: return null)
        val sign = parts.indexOfFirst { it.elementType === BloodTokens.OPERATOR && it.text.let { sign -> sign == ".." || sign == "..=" } }
        if (sign < 0) return null
        val bounds = listOf(parts.subList(0, sign), parts.subList(sign + 1, parts.size)).filter { !isPlain(it, depth) }
        return if (bounds.isEmpty()) numberIn(parts) else bounds.firstNotNullOfOrNull { ofParts(it, depth + 1) }
    }

    private fun ofBranches(values: Sequence<PsiElement?>, depth: Int): BloodType? = values.filterNotNull().take(MAX_TRIED).firstNotNullOfOrNull { ofExpression(it, depth + 1) }

    /** Where the values of `if a { b } else { c }` start. */
    private fun branches(control: PsiElement): Sequence<PsiElement?> = sequence {
        var branch: PsiElement? = control
        while (branch.elementType === BloodElements.CONTROL && branch!!.firstChild.text == "if") {
            val word = next(branch).takeIf { it.elementType === BloodTokens.KEYWORD && it?.text == "else" } ?: return@sequence
            yield(inBlock(branch.lastChild))
            branch = next(word)
        }
        if (branch != null && isCode(branch)) yield(inBlock(branch))
    }

    /** Where the value of the block [code] starts, or just [code] if it is something else. */
    private fun inBlock(code: PsiElement): PsiElement? = if (!isCode(code)) code else
        generateSequence(back(code.lastChild)) { back(it) }.take(MAX_PARTS).firstOrNull { it.elementType === BloodTokens.SEMICOLON || Expressions.isStart(it) }?.takeIf { it.elementType !== BloodTokens.SEMICOLON && it !== code.firstChild }

    private fun isCode(block: PsiElement) = block.elementType === BloodElements.BLOCK && block.firstChild.elementType === BloodTokens.LBRACE && !isClosure(block)

    /** The parts of the expression that starts with [first]. */
    private fun expression(first: PsiElement): List<PsiElement> {
        val parts = ArrayList<PsiElement>()
        var part: PsiElement? = first
        while (part != null && parts.size < MAX_PARTS) {
            val type = part.elementType
            if (type === BloodTokens.SEMICOLON || type === BloodTokens.COMMA || type in CLOSERS || type === BloodElements.COMPREHENSION) break
            if (type === BloodTokens.KEYWORD && part.text in ENDS) break
            // `f<A, B>(..)` has no comparison
            val end = if (type === BloodTokens.LT) Expressions.typesEnd(part) else null
            if (end == null) parts.add(part)
            part = next(end ?: part)
        }
        return parts
    }

    /** Whether the value that starts at [first] has its type without the call it is given to. That of `.None` comes from the parameter. */
    private fun isIndependent(first: PsiElement) = first.elementType !== BloodTokens.DOT && first.elementType !== BloodElements.BLOCK && first.elementType !== BloodElements.CONTROL &&
        !(first.elementType === BloodTokens.KEYWORD && first.text == "match") && next(first).elementType !== BloodTokens.COLON

    /** The `(..)` behind [callee], maybe with type arguments between them. */
    internal fun brackets(callee: PsiElement): PsiElement? {
        val sign = next(callee)
        return (if (sign.elementType === BloodTokens.LT) Expressions.typesEnd(sign!!)?.let(::next) else sign)?.takeIf { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LPAREN }
    }

    /** What the values in [brackets] start with. */
    private fun values(brackets: PsiElement): List<PsiElement> =
        (listOf(brackets.firstChild) + commas(brackets)).mapNotNull(::next).filter { it.elementType !in CLOSERS && it.elementType !== BloodTokens.COMMA }

    /** Where the values in [brackets] are. */
    internal fun arguments(brackets: PsiElement): List<TextRange> {
        val signs = listOf(brackets.firstChild) + commas(brackets) + brackets.lastChild
        return signs.zipWithNext { before, behind -> next(before)?.takeIf { it !== behind }?.let { TextRange(it.textRange.startOffset, back(behind)!!.textRange.endOffset) } }.filterNotNull()
    }

    /** The commas between the values in [brackets], and not those of `f<A, B>(..)` or `|a, b| a + b`. */
    internal fun commas(brackets: PsiElement): List<PsiElement> {
        val commas = ArrayList<PsiElement>()
        var part = next(brackets.firstChild)
        var isStart = true
        while (part != null && part.elementType !in CLOSERS) {
            val type = part.elementType
            if (type === BloodTokens.COMMA) commas.add(part)
            if (type === BloodTokens.PIPE && isStart) part = generateSequence(next(part)) { next(it) }.firstOrNull { it.elementType === BloodTokens.PIPE } ?: part
            else if (type === BloodTokens.LT) part = Expressions.typesEnd(part) ?: part
            // `move |a, b| a`
            isStart = type === BloodTokens.COMMA || isStart && type === BloodTokens.KEYWORD
            part = next(part)
        }
        return commas
    }

    /** Whether an operator behind [part] belongs to the value behind it, as in `a * -b`. */
    private fun isPrefixed(part: PsiElement) = part.elementType in SIGNS || part.elementType === BloodTokens.KEYWORD && part.text !in VALUES

    /** Whether [parts] are only numbers without a type, as in `2 * (3 + 1)`. */
    private fun isPlain(parts: List<PsiElement>, depth: Int): Boolean = depth <= MAX_DEPTH && parts.withIndex().all { (index, part) ->
        when (part.elementType) {
            BloodTokens.NUMBER -> parts.getOrNull(index - 1).elementType !== BloodTokens.DOT && suffix(part) == null
            BloodTokens.CHAR -> true
            BloodElements.BLOCK -> part.firstChild.elementType === BloodTokens.LPAREN && (index == 0 || isPrefixed(parts[index - 1])) && values(part).singleOrNull().let { it != null && isPlain(expression(it), depth + 1) }
            else -> part.elementType in SIGNS && part.text in ARITHMETIC
        }
    }

    private fun suffix(number: PsiElement): String? = BloodWords.PRIMITIVES.firstOrNull { it != "str" && number.text.endsWith(it) }

    /** What Blood takes a number for that nothing else gives a type. */
    private fun number(number: PsiElement) = BloodType(if (number.elementType === BloodTokens.NUMBER && !number.text.startsWith("0x") && number.text.any { it == '.' || it == 'e' || it == 'E' }) "f64" else "u64", null)

    private fun numberIn(parts: List<PsiElement>): BloodType? =
        generateSequence(parts) { all -> all.firstOrNull { it.elementType === BloodElements.BLOCK }?.let(::values)?.singleOrNull()?.let(::expression) }.take(MAX_DEPTH).firstNotNullOfOrNull { all -> all.firstOrNull { it.elementType === BloodTokens.NUMBER || it.elementType === BloodTokens.CHAR } }?.let(::number)

    private val ENDS = setOf("else", "catch", "if")
    private val VALUES = setOf("self", "Self", "true", "false")
    private val VALUE_WORDS = VALUES + setOf("move", "mut", "view")
    private val SIGNS = setOf(BloodTokens.OPERATOR, BloodTokens.LT, BloodTokens.GT, BloodTokens.GT_GT, BloodTokens.PIPE, BloodTokens.EQ)
    private val COMPARISONS = setOf("==", "!=", "<", "<=", ">", ">=", "&&", "||")
    private val ARITHMETIC = setOf("|", "^", "&", "<<", ">>", "+", "-", "*", "/", "%", "~")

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
        val block = errorBlock(function) ?: return emptyList()
        return parts(next(block.firstChild)).mapNotNull { at(it) }
    }

    private fun errorBlock(function: PsiElement): PsiElement? =
        next(generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.KEYWORD && it.text == "fails" })?.takeIf { it.elementType === BloodElements.BLOCK }

    private val COMPARING = setOf("==", "!=", "??")

    private fun argument(brackets: PsiElement, first: PsiElement): BloodType? {
        val callee = callee(brackets) ?: return null
        val target = targets(callee).singleOrNull() ?: return null
        val index = values(brackets).indexOf(first)
        if (target.kind != Kind.FUNCTION) return at(annotation(BloodScope.fields(target).getOrNull(index) ?: return null))
        return at(parameterTypes(target).getOrNull(if (isMethod(callee)) index + 1 else index) ?: return null, known(target, callee, 0))
    }

    /** Whether [callee] is the `f` of `a.f(..)`, where the value `a` is the first argument, and not that of `std.f(..)` or `A.f(..)`. */
    internal fun isMethod(callee: PsiElement): Boolean {
        val dot = back(callee).takeIf { it.elementType === BloodTokens.DOT } ?: return false
        if (BloodScope.isLeading(dot)) return false
        val owner = back(dot)
        return when (owner.elementType) {
            BloodElements.REFERENCE -> targets(owner!!).let { all ->
                if (all.isEmpty()) receiver(callee, 0) != null else all.any { !it.kind.isType && it.kind != Kind.NAMESPACE && it.kind != Kind.TYPE_PARAMETER }
            }
            BloodTokens.KEYWORD -> owner?.text == "self"
            // `Vec<u8>.new()`
            BloodTokens.GT, BloodTokens.GT_GT -> false
            else -> true
        }
    }

    /** The type of [element], for completion and documentation. */
    fun ofNamed(element: NamedElement): BloodType? = ofDeclaration(element, null, 0)
}
