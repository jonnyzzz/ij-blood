package com.jonnyzzz.blood.psi

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens

/**
 * A part of the code that has a value. The parser leaves expressions as flat runs, so this groups one of them, by the operator levels in the
 * compiler's `compiler/syntax/parse/expr/grammar.blood`.
 *
 * @property problem why it can't have a name of its own, or `null`
 */
class Expression internal constructor(val first: PsiElement, val last: PsiElement, val problem: String?, internal val parts: List<Expression> = emptyList(), internal val limits: List<Limit> = emptyList()) {
    val range: TextRange get() = TextRange(first.textRange.startOffset, last.textRange.endOffset)
    val text: String get() = first.containingFile.viewProvider.contents.subSequence(range.startOffset, range.endOffset).toString()
}

/** Code in [range] can't be evaluated before the expression around it, for the reason [why]. */
internal class Limit(val range: TextRange, val why: String)

/** Where a `let` for an expression goes. [arm] is a `match` arm whose value needs braces for it. */
class LetPlace(val start: PsiElement, val end: PsiElement, val arm: Boolean)

object Expressions {
    private const val MAX_PARTS = 2000
    private const val MAX_DEPTH = 100

    /** Type arguments and the parameters of a closure are shorter than this. */
    private const val MAX_HEADER = 200

    /** Those with [range] in them, the smallest first. */
    fun around(file: PsiElement, range: TextRange): List<Expression> {
        val found = mutableListOf<Expression>()
        for (part in outwards(file, range)) run(part).forEach { collect(it, range, found) }
        return found.distinctBy { it.range }.sortedBy { it.range.length }
    }

    private fun collect(expression: Expression, range: TextRange, found: MutableList<Expression>) {
        if (!expression.range.contains(range)) return
        found.add(expression)
        expression.parts.forEach { collect(it, range, found) }
    }

    /** The element that [range] starts with, among its siblings, and those around it, up to the function. */
    private fun outwards(file: PsiElement, range: TextRange): Sequence<PsiElement> {
        val leaf = file.findElementAt(range.startOffset) ?: return emptySequence()
        return generateSequence(leaf) { it.parent }.takeWhile { it !is BloodFile && !(it is NamedElement && !it.kind.isLocal) }
            .dropWhile { it.parent.textRange.let { whole -> !whole.contains(range) || whole == range } }
    }

    /** Says where the value of [expression] can be computed before, or why that would change when or whether it is. */
    fun place(expression: Expression): Pair<LetPlace?, String?> {
        val range = expression.range
        for (part in outwards(expression.first.containingFile, range)) {
            val owner = part.parent ?: break
            if (part.elementType === BloodElements.PATTERN || part.elementType === BloodElements.PARAMETERS || part.elementType === BloodElements.ATTRIBUTE) return null to "It is part of a declaration"
            if (owner.elementType === BloodElements.LET && generateSequence(back(part)) { back(it) }.none { it.elementType === BloodTokens.EQ || it.isWord("in") }) return null to "It is part of a declaration"
            if (owner.elementType === BloodElements.BLOCK && owner.firstChild.elementType === BloodTokens.LBRACKET && back(part).elementType === BloodTokens.SEMICOLON) return null to "The length of an array has to be written out"
            for (whole in run(part)) problem(whole, range)?.let { return null to it }
            if (owner.elementType === BloodElements.COMPREHENSION || part.elementType === BloodElements.COMPREHENSION) return null to "It is evaluated for each item of a list"
            if (owner.elementType === BloodElements.BLOCK && owner.children.any { it.elementType === BloodElements.COMPREHENSION }) return null to "It is evaluated for each item of a list"
            if (owner.elementType === BloodElements.CONTROL && !isBlock(part)) {
                if (owner.firstChild.text == "while") return null to "It is evaluated in each round of the loop"
                if (back(owner).isWord("else")) return null to "It is evaluated only if the condition before it is false"
            }
            if (owner.elementType === BloodElements.ARM) {
                if (isBlock(part) && back(part).elementType === BloodTokens.FAT_ARROW) continue
                val arrow = generateSequence(back(part)) { back(it) }.firstOrNull { it.elementType === BloodTokens.FAT_ARROW } ?: return null to "It is evaluated only if the pattern matches"
                val start = next(arrow)!!
                return if (isReordered(start, expression)) null to REORDERED else LetPlace(start, owner.lastChild, true) to null
            }
            if (owner.elementType === BloodElements.BLOCK && owner.firstChild.elementType === BloodTokens.LBRACE) {
                val before = back(owner)
                if (before.elementType === BloodTokens.KEYWORD && before?.text in NO_CODE || before is ReferenceElement && before.text in NO_CODE) return null to "There can be no variable here"
                if (isLiteral(owner)) continue
                val start = generateSequence(part) { back(it) }.take(MAX_PARTS).firstOrNull { isStart(it) } ?: return null to TOO_LONG
                val end = generateSequence(part) { next(it) }.take(MAX_PARTS).firstOrNull { next(it).let { after -> after == null || after.elementType === BloodTokens.RBRACE || after.elementType === BloodTokens.SEMICOLON || isStart(after) } } ?: return null to TOO_LONG
                if (start.isWord("defer") || start.isWord("errdefer")) return null to "It is evaluated at the end of the block"
                return if (isReordered(start, expression)) null to REORDERED else LetPlace(start, end, false) to null
            }
        }
        return null to "There can be no variable here"
    }

    private const val TOO_LONG = "The statement is too long"
    private const val REORDERED = "Code before it in the statement has to run first"

    /**
     * Whether a call in front of [expression] changes a variable that is in it, as in `g(mut s) + s.n`, or the other way round. Also whether
     * the code in front may leave, as in `may()? + 1 / n`, or both use services, so that someone could see the other order.
     */
    private fun isReordered(start: PsiElement, expression: Expression): Boolean {
        val range = expression.range
        val from = start.textRange.startOffset
        if (from == range.startOffset) return false
        val file = expression.first.containingFile
        val front = TextRange(from, range.startOffset)
        if (leaves(file, range).any { it.elementType !== BloodTokens.IDENTIFIER && it.elementType !== BloodTokens.DOT } && leaves(file, front).any { it.elementType === BloodTokens.QUESTION || it.elementType === BloodTokens.KEYWORD && it.text in LEAVING }) return true
        val inside = mentions(file, range)
        val before = mentions(file, front)
        if (usesService(file, range) && usesService(file, front)) return true
        val used = inside.mapTo(HashSet()) { it.text }
        val changedBefore = before.filter { isChanged(it, range.startOffset) }.map { it.text }
        if (changedBefore.any { it in used }) return true
        val changedInside = inside.filter { isChanged(it, range.endOffset) }.mapTo(HashSet()) { it.text }
        // The `v` of `v.push(v.pop())` is only read after the call
        return changedInside.isNotEmpty() && before.any { it.text in changedInside && !isReceiver(it, range) }
    }

    private fun leaves(file: PsiElement, range: TextRange): Sequence<PsiElement> =
        generateSequence(file.findElementAt(range.startOffset)) { PsiTreeUtil.nextLeaf(it) }.takeWhile { it.textRange.startOffset < range.endOffset }.filter { it !is PsiWhiteSpace && it !is PsiComment }

    private fun usesService(file: PsiElement, range: TextRange) = leaves(file, range).map { it.parent }.any { callee ->
        callee is ReferenceElement && (next(callee).elementType === BloodElements.BLOCK || Types.brackets(callee) != null) && targets(callee).any { function -> generateSequence(function.firstChild) { it.nextSibling }.any { it.isWord("needs") } || Implementations.holder(function).elementType === BloodElements.SERVICE }
    }

    /** The variables in [range]. */
    private fun mentions(file: PsiElement, range: TextRange): List<PsiElement> =
        leaves(file, range).map { it.parent }.filter { it is ReferenceElement && back(it).elementType !== BloodTokens.DOT }.toList()

    /** What the calls on [variable] are given, as in `v.lines.push(..)`. */
    internal fun calls(variable: PsiElement): Sequence<Pair<ReferenceElement, PsiElement>> {
        var last: PsiElement = variable
        return generateSequence {
            while (true) {
                val sign = next(last)
                val name = next(sign)
                if (sign.elementType === BloodElements.BLOCK && sign!!.firstChild.elementType !== BloodTokens.LBRACE) last = sign
                else if (sign.elementType === BloodTokens.DOT && name is ReferenceElement) {
                    // Maybe with type arguments, as in `a.f<u8>(..)`
                    val given = next(name)?.takeIf { it.elementType === BloodElements.BLOCK } ?: Types.brackets(name)
                    last = given ?: name
                    if (given != null) return@generateSequence name to given
                } else break
            }
            null
        }
    }

    /** Whether a call that ends before [end] changes or takes [variable]. */
    private fun isChanged(variable: PsiElement, end: Int): Boolean {
        val word = back(variable)
        if ((word.isWord("mut") || word.isWord("move")) && variable.parent.textRange.endOffset <= end) return true
        return calls(variable).any { (callee, given) -> given.textRange.endOffset <= end && changesReceiver(callee) }
    }

    private fun isReceiver(variable: PsiElement, range: TextRange) = calls(variable).any { (_, given) -> given.textRange.contains(range) }

    private fun problem(whole: Expression, range: TextRange): String? {
        if (!whole.range.contains(range)) return null
        whole.limits.firstOrNull { it.range.contains(range) }?.let { return it.why }
        return whole.parts.firstNotNullOfOrNull { problem(it, range) }
    }

    private fun PsiElement?.isWord(text: String) = this != null && elementType === BloodTokens.KEYWORD && this.text == text
    private fun PsiElement?.isSign(text: String) = this != null && elementType === BloodTokens.OPERATOR && this.text == text
    private fun isBlock(element: PsiElement?) = element.elementType === BloodElements.BLOCK && element!!.firstChild.elementType === BloodTokens.LBRACE

    /** `requires` and `ensures` belong to the signature. */
    internal val NO_CODE = setOf("needs", "fails", "from", "requires", "ensures", "provide", "quote", "where")

    /** Whether the braces hold fields, as in `Line { price: 1 }` and `.Line { price }`. */
    internal fun isLiteral(block: PsiElement): Boolean {
        if (isClosure(block) || block.parent.let { it is NamedElement && !it.kind.isLocal } || block.children.firstOrNull().elementType === BloodElements.ARM) return false
        val first = next(block.firstChild)
        return literalOwner(block) != null || first is ReferenceElement && next(first).elementType === BloodTokens.COLON
    }

    private fun isClosure(block: PsiElement) = generateSequence(block.firstChild) { it.nextSibling }.take(100).any { it.elementType === BloodTokens.FAT_ARROW }

    /** Whether a statement starts at [part], as in the parser. */
    internal fun isStart(part: PsiElement): Boolean {
        val before = back(part) ?: return true
        when (before.elementType) {
            BloodTokens.LBRACE, BloodTokens.SEMICOLON, BloodTokens.FAT_ARROW -> return true
            BloodTokens.OPERATOR, BloodTokens.EQ, BloodTokens.ARROW, BloodTokens.COLON, BloodTokens.COMMA, BloodTokens.DOT, BloodTokens.LT, BloodTokens.PIPE -> return false
        }
        if (generateSequence(before.nextSibling) { it.nextSibling }.takeWhile { it !== part }.none { it is PsiWhiteSpace && it.textContains('\n') }) return false
        val behind = part.containingFile.viewProvider.contents.getOrNull(part.textRange.endOffset) ?: '\n'
        return when (part.elementType) {
            BloodTokens.EQ, BloodTokens.FAT_ARROW, BloodTokens.ARROW, BloodTokens.COLON, BloodTokens.COMMA, BloodTokens.LT, BloodTokens.GT, BloodTokens.GT_GT, BloodTokens.QUESTION -> false
            BloodTokens.PIPE -> !behind.isWhitespace()
            BloodTokens.OPERATOR -> when (part.text) {
                "-" -> !behind.isWhitespace()
                "!", "~", "$", "..", "..." -> true
                else -> false
            }
            BloodTokens.DOT -> !(behind in 'a'..'z' || behind == '_')
            BloodTokens.KEYWORD -> part.text != "else" && part.text != "is" && part.text != "catch"
            else -> true
        }
    }

    // Grouping

    /** The expressions among the siblings of [part], up to the next comma or statement. */
    private fun run(part: PsiElement): List<Expression> {
        val owner = part.parent ?: return emptyList()
        if (owner.elementType === BloodElements.STRING_LITERAL || owner.elementType === BloodElements.PATTERN || owner.elementType === BloodElements.PARAMETERS || part is PsiWhiteSpace || part is PsiComment) return emptyList()
        val hasStatements = owner.elementType === BloodElements.BLOCK && owner.firstChild.elementType === BloodTokens.LBRACE
        fun ends(element: PsiElement?) = element == null || element.elementType === BloodTokens.COMMA && !isInHeader(element) || element.elementType === BloodTokens.SEMICOLON
        if (ends(part)) return emptyList()
        val parts = ArrayDeque<PsiElement>()
        parts.add(part)
        while (parts.size < MAX_PARTS && !(hasStatements && isStart(parts.first()))) parts.addFirst(back(parts.first()).takeIf { !ends(it) } ?: break)
        while (parts.size < MAX_PARTS) parts.addLast(next(parts.last()).takeIf { !ends(it) && !(hasStatements && isStart(it!!)) } ?: break)
        // Half of an expression would be grouped in the wrong way
        if (parts.size >= MAX_PARTS) return emptyList()
        // The type in `let a: T = b` and in `fn f() -> T = b`
        if (owner.elementType === BloodElements.LET || owner is NamedElement) {
            val sign = parts.indexOfFirst { it.elementType === BloodTokens.EQ || it.isWord("in") }
            if (sign < 0) return emptyList()
            repeat(sign + 1) { parts.removeFirst() }
        }
        // The label in `P { a: b }`, and the `a` of `P { a }`, which is a label too
        if (parts.size > 1 && parts[0] is ReferenceElement && parts[1].elementType === BloodTokens.COLON) repeat(2) { parts.removeFirst() }
        else if (parts.firstOrNull()?.let { it is ReferenceElement && isShorthand(it) } == true) return emptyList()
        return Grouping(parts.toList()).all()
    }

    /** Whether the [comma] is in the type arguments of `f<A, B>(..)`, or in the parameters of `|a, b| ..`. */
    private fun isInHeader(comma: PsiElement): Boolean {
        for (part in generateSequence(back(comma)) { back(it) }.take(MAX_HEADER)) {
            if (part.elementType === BloodTokens.SEMICOLON) return false
            if (part.elementType === BloodTokens.PIPE) return isOperand(part) && generateSequence(comma) { next(it) }.take(MAX_HEADER).any { it.elementType === BloodTokens.PIPE }
            if (part.elementType === BloodTokens.LT && typesEnd(part)?.let { it.textRange.startOffset > comma.textRange.startOffset } == true) return true
        }
        return false
    }

    /** Whether something new starts at [part], so that a `|` there is no operator. */
    private fun isOperand(part: PsiElement): Boolean = when (back(part).elementType) {
        null, BloodTokens.COMMA, BloodTokens.EQ, BloodTokens.LPAREN, BloodTokens.LBRACE, BloodTokens.LBRACKET, BloodTokens.COLON, BloodTokens.SEMICOLON, BloodTokens.FAT_ARROW, BloodTokens.OPERATOR, BloodTokens.KEYWORD -> true
        else -> isStart(part)
    }

    /** The `>` of the type arguments that start at [open], or `null` if that is an operator, as in the compiler's `expr_type_args_follow`. */
    internal fun typesEnd(open: PsiElement): PsiElement? {
        var angles = 0
        for (part in generateSequence(open) { next(it) }.take(MAX_HEADER)) {
            when (part.elementType) {
                BloodTokens.LT -> angles++
                BloodTokens.GT -> angles--
                BloodTokens.GT_GT -> angles -= 2
                BloodTokens.COMMA, BloodTokens.DOT, BloodTokens.ARROW, BloodTokens.PIPE, BloodTokens.NUMBER, BloodElements.REFERENCE, BloodElements.PARAMETERS -> {}
                BloodElements.BLOCK -> if (part.firstChild.elementType === BloodTokens.LBRACE) return null
                BloodTokens.KEYWORD -> if (part.text !in TYPE_WORDS) return null
                BloodTokens.OPERATOR -> if (part.text != "||") return null
                else -> return null
            }
            if (angles <= 0) {
                val behind = next(part)
                val isEnd = behind == null || behind.elementType === BloodElements.BLOCK || behind.elementType === BloodTokens.DOT || behind.elementType === BloodTokens.COMMA || behind.elementType === BloodTokens.SEMICOLON || behind.elementType === BloodTokens.RPAREN || behind.elementType === BloodTokens.RBRACE || behind.elementType === BloodTokens.RBRACKET
                return part.takeIf { angles == 0 && (isEnd || generateSequence(part.nextSibling) { it.nextSibling }.takeWhile { it !== behind }.any { it.textContains('\n') }) }
            }
        }
        return null
    }

    private val TYPE_WORDS = setOf("fn", "view", "mut", "move", "dyn", "Self", "from")

    private val LEVELS: Map<String, Int> = mapOf(
        "||" to 1, "&&" to 2, "==" to 4, "!=" to 4, "<" to 5, "<=" to 5, ">" to 5, ">=" to 5, "|" to 6, "^" to 7, "&" to 8, "<<" to 9, ">>" to 9, "+" to 10, "-" to 10, "*" to 11, "/" to 11, "%" to 11,
    )
    private const val IS_LEVEL = 3
    private val COMPARISONS = 4..5
    private const val LAST_LEVEL = 12
    private val SIGNS: Set<IElementType?> = setOf(BloodTokens.OPERATOR, BloodTokens.LT, BloodTokens.GT, BloodTokens.GT_GT, BloodTokens.PIPE)

    private val SUFFIX = Regex("[iuf](8|16|32|64|128|size)$")

    private val LEAVING = setOf("return", "break", "continue", "fail")

    private const val NO_VALUE = "It has no value of its own"
    private const val NEEDS_TYPE = "Blood can't tell its type without the code around it"
    private const val BINDS = "Its pattern declares names for the code around it"
    private const val DECIDES = "It is evaluated only if what is on its left doesn't decide"
    private const val HANDLED = "Its errors are handled here"
    private const val IN_CLOSURE = "It is evaluated when the closure is called"
    private const val CHANGES = "It is changed or moved here"
    private const val MAY_FAIL = "It may fail, so its '?' or 'catch' has to come with it"

    private class Grouping(private val parts: List<PsiElement>) {
        private var at = 0
        private var depth = 0
        private val part: PsiElement? get() = parts.getOrNull(at)

        fun all(): List<Expression> {
            val found = mutableListOf<Expression>()
            while (at < parts.size) {
                val start = at
                val value = if (part.elementType === BloodTokens.PIPE || part.isSign("||")) closure() else range()
                if (value != null) found.add(if (value.isUntyped && isInTuple(value.first)) value.with(NEEDS_TYPE) else value)
                if (at == start) at++
            }
            return found
        }

        /** `|a, b| a + b` and `|| 5`. A body in braces has room for a variable. */
        private fun closure(): Expression? {
            val first = parts[at++]
            if (first.elementType === BloodTokens.PIPE) {
                while (part != null && part.elementType !== BloodTokens.PIPE) at++
                if (part == null) return null
                at++
            }
            if (part.elementType === BloodTokens.ARROW) while (part != null && !isBlock(part)) at++
            if (part == null) return null
            if (isBlock(part)) return Expression(first, parts[at++], IN_CLOSURE)
            val body = range() ?: return null
            return Expression(first, body.last, IN_CLOSURE, listOf(body), listOf(Limit(body.range, IN_CLOSURE)))
        }

        /** `a..b`, which only a loop or a slice can have. */
        private fun range(): Expression? {
            val left = default() ?: return null
            if (!part.isSign("..") && !part.isSign("..=")) return left
            at++
            fun bound(value: Expression) = if (value.isUntyped) value.with(NEEDS_TYPE) else value
            val right = default() ?: return bound(left)
            return Expression(left.first, right.last, NO_VALUE, listOf(bound(left), bound(right)))
        }

        /** `a ?? b` and `a catch { .. }`. */
        private fun default(): Expression? {
            if (depth > MAX_DEPTH) return null
            depth++
            try {
                val left = binary(1) ?: return null
                if (part.isSign("??")) {
                    at++
                    // `a ?? return b`
                    val leaves = part?.takeIf { it.elementType === BloodTokens.KEYWORD && it.text in LEAVING }
                    if (leaves != null) at++
                    val value = default()
                    val right = if (leaves != null) Expression(leaves, value?.last ?: leaves, NO_VALUE, listOfNotNull(value)) else value ?: return left
                    return Expression(left.first, right.last, if (leaves != null) left.problem else right.problem.takeIf { left.problem != null }, listOf(if (mayFail(left)) left.with(MAY_FAIL) else left, right), listOfNotNull(Limit(right.range, DECIDES), Limit(left.range, HANDLED).takeIf { mayFail(left) }))
                }
                if (part.isWord("catch") && isBlock(parts.getOrNull(at + 1))) {
                    at += 2
                    return Expression(left.first, parts[at - 1], left.problem, listOf(left.with(MAY_FAIL)), listOf(Limit(left.range, HANDLED)))
                }
                return left
            } finally {
                depth--
            }
        }

        private fun binary(level: Int): Expression? {
            var left = unary() ?: return null
            while (true) {
                val sign = part ?: return left
                if (sign.isWord("is") && level <= IS_LEVEL && parts.getOrNull(at + 1).elementType === BloodElements.PATTERN) {
                    at += 2
                    left = Expression(left.first, parts[at - 1], BINDS.takeIf { PsiTreeUtil.collectElements(parts[at - 1]) { it.elementType === BloodElements.BINDING }.isNotEmpty() }, listOf(left))
                    continue
                }
                val own = if (sign.elementType in SIGNS) LEVELS[sign.text] ?: return left else return left
                if (own < level) return left
                at++
                val right = (if (own < LAST_LEVEL - 1) binary(own + 1) else unary()) ?: return left
                val problem = if (left.isUntyped && right.isUntyped && own in COMPARISONS) NEEDS_TYPE else BINDS.takeIf { left.problem == BINDS || right.problem == BINDS }
                left = Expression(left.first, right.last, problem, listOf(left, right), if (own <= 2) listOf(Limit(right.range, DECIDES)) else emptyList())
            }
        }

        /** The type of a number may come from what is done with the variable, but that of `3 == 3` is `bool`. */
        private val Expression.isUntyped: Boolean
            get() = problem == NEEDS_TYPE || (if (parts.isEmpty()) first === last && first.isPlain else parts.all { it.isUntyped })

        private fun Expression.with(problem: String) = Expression(first, last, problem, parts, limits)

        private fun unary(): Expression? {
            val sign = part ?: return null
            if (sign.isSign("!") || sign.isSign("-") || sign.isSign("~")) {
                at++
                val value = unary() ?: return null
                return Expression(sign, value.last, value.problem, listOf(value))
            }
            if (sign.isWord("move") || sign.isWord("mut")) {
                at++
                val value = chain(true) ?: return null
                return Expression(sign, value.last, CHANGES, listOf(value))
            }
            if (sign.isWord("try") && !isBlock(parts.getOrNull(at + 1))) {
                at++
                val value = chain(false) ?: return null
                return Expression(sign, value.last, value.problem, listOf(value.with(MAY_FAIL)), listOf(Limit(value.range, HANDLED)))
            }
            return chain(false)
        }

        private fun newLineBefore(element: PsiElement) = generateSequence(element.prevSibling) { it.prevSibling }.takeWhile { it is PsiWhiteSpace || it is PsiComment }.any { it.textContains('\n') }

        /** `a.b(c)?`, of which `a` and `a.b(c)` are values too. */
        private fun chain(isPlace: Boolean): Expression? {
            val first = part ?: return null
            // What each step may be cut behind
            val steps = mutableListOf<Expression>()
            var isPath = false
            var isCall = false
            var problem: String? = null
            when {
                first is ReferenceElement -> isPath = true
                first.elementType === BloodTokens.DOT && parts.getOrNull(at + 1) is ReferenceElement -> {
                    at++
                    problem = NEEDS_TYPE
                }
                first.elementType === BloodTokens.CHAR -> problem = NEEDS_TYPE
                first.elementType === BloodElements.STRING_LITERAL || first.elementType === BloodTokens.STRING || first.elementType === BloodTokens.NUMBER -> {}
                first.elementType === BloodTokens.KEYWORD -> when (first.text) {
                    "true", "false" -> {}
                    "self", "Self" -> isPath = true
                    "match" -> {
                        while (part != null && !isArms(part)) at++
                        if (takesType(part ?: return null)) problem = NEEDS_TYPE
                    }
                    else -> return null
                }
                first.elementType === BloodElements.CONTROL -> {
                    if (first.firstChild.text != "if") problem = NO_VALUE
                    while (parts.getOrNull(at + 1).isWord("else") && parts.getOrNull(at + 2) != null) at += 2
                    if (parts[at].elementType === BloodElements.CONTROL) problem = NO_VALUE
                    if (problem == null && parts.subList(parts.indexOf(first), at + 1).any { takesType(it) }) problem = NEEDS_TYPE
                }
                first.elementType === BloodElements.BLOCK -> when (first.firstChild.elementType) {
                    BloodTokens.LBRACE -> problem = NO_VALUE
                    BloodTokens.LPAREN -> if (next(first.firstChild).elementType === BloodTokens.RPAREN) problem = NO_VALUE else if (takesType(first)) problem = NEEDS_TYPE
                    // It may be an array or a `Vec`
                    else -> problem = NEEDS_TYPE
                }
                else -> return null
            }
            var last = parts[at++]
            fun step() = steps.add(Expression(first, last, problem ?: if (isPath) ofPath(last) else null))
            step()
            while (true) {
                val sign = part ?: break
                when {
                    sign.elementType === BloodTokens.DOT && parts.getOrNull(at + 1).let { it is ReferenceElement || it.elementType === BloodTokens.NUMBER } -> {
                        last = parts[at + 1]
                        at += 2
                        isCall = false
                        if (last.elementType === BloodTokens.NUMBER) isPath = false
                    }
                    sign.elementType === BloodTokens.LT -> {
                        val end = typesEnd(sign)?.let { close -> (at..<parts.size).firstOrNull { parts[it] === close } } ?: break
                        cut(steps)
                        last = parts[end]
                        at = end + 1
                        continue
                    }
                    // `html"<p>"`
                    sign.elementType === BloodElements.STRING_LITERAL && last is ReferenceElement && sign.prevSibling === last -> {
                        cut(steps)
                        last = sign
                        at++
                        isPath = false
                        isCall = true
                    }
                    sign.elementType === BloodElements.BLOCK && !newLineBefore(sign) && isPostfix(sign, last) -> {
                        val isIndex = sign.firstChild.elementType === BloodTokens.LBRACKET
                        if (!isIndex) cut(steps)
                        // `Json.read(..)` returns what the code around it wants
                        if (!isIndex && last.prevSibling.elementType === BloodTokens.DOT && targets(back(last.prevSibling)).any { it.kind == Kind.TRAIT } && targets(last).any { !takesSelf(it) }) problem = NEEDS_TYPE
                        if (!isIndex && last is ReferenceElement && changesReceiver(last)) places(steps)
                        last = sign
                        at++
                        isPath = false
                        isCall = !isIndex
                    }
                    sign.elementType === BloodTokens.QUESTION -> {
                        if (steps.isNotEmpty() && isCall) steps[steps.lastIndex] = steps.last().with(MAY_FAIL)
                        last = sign
                        at++
                        isPath = false
                    }
                    else -> break
                }
                step()
            }
            val sign = part
            if (isPlace || sign.elementType === BloodTokens.EQ || sign.elementType === BloodTokens.OPERATOR && sign!!.text.let { it.endsWith("=") && it !in LEVELS && it != "..=" }) places(steps)
            val whole = steps.last()
            return Expression(whole.first, whole.last, whole.problem, steps.dropLast(1))
        }

        /** What is called is no value. */
        private fun cut(steps: MutableList<Expression>) {
            if (steps.isNotEmpty()) steps[steps.lastIndex] = steps.last().with(NO_VALUE)
        }

        /** Only what a call returns is something new. */
        private fun places(steps: MutableList<Expression>) = steps.replaceAll { step ->
            val isNew = step.problem != null || step.last.elementType === BloodElements.BLOCK && step.last.firstChild.elementType !== BloodTokens.LBRACKET || step.last.elementType === BloodTokens.QUESTION
            if (isNew) step else step.with(CHANGES)
        }

        private fun isArms(element: PsiElement?) = isBlock(element) && element!!.firstChild.let(::next).elementType === BloodElements.ARM

        private fun isPostfix(block: PsiElement, last: PsiElement): Boolean {
            if (isArms(block)) return false
            if (block.firstChild.elementType !== BloodTokens.LBRACE) return block.prevSibling === last
            if (block.parent.elementType === BloodElements.CONTROL && block === block.parent.lastChild) return false
            return isClosure(block) || isLiteral(block) || last.elementType === BloodElements.BLOCK && last.firstChild.elementType === BloodTokens.LPAREN
        }
    }

    /** `5`, but not `5u64` and `0x1f_u8`. */
    private val PsiElement.isPlain: Boolean
        get() = elementType === BloodTokens.CHAR || elementType === BloodTokens.NUMBER && !SUFFIX.containsMatchIn(text)

    /** Whether [part] is in `(a, b)`, which may be for anything. */
    private fun isInTuple(part: PsiElement): Boolean {
        val owner = part.parent
        return owner.elementType === BloodElements.BLOCK && owner.firstChild.elementType === BloodTokens.LPAREN && owner.prevSibling !is ReferenceElement && generateSequence(owner.firstChild) { it.nextSibling }.any { it.elementType === BloodTokens.COMMA }
    }

    /** Whether a value in [element], such as the branches of an `if`, is a `.None` or a list. */
    private fun takesType(element: PsiElement, depth: Int = 0): Boolean {
        if (depth > MAX_DEPTH) return true
        val children = generateSequence(element.firstChild) { it.nextSibling }.filter { it !is PsiWhiteSpace && it !is PsiComment }
        return when (element.elementType) {
            BloodElements.CONTROL -> element.lastChild.let { isBlock(it) && takesType(it, depth + 1) }
            BloodElements.ARM -> startsUntyped(children.dropWhile { it.elementType !== BloodTokens.FAT_ARROW }.drop(1).firstOrNull(), depth)
            BloodElements.BLOCK -> when (element.firstChild.elementType) {
                BloodTokens.LPAREN -> children.filter { back(it).let { before -> before.elementType === BloodTokens.LPAREN || before.elementType === BloodTokens.COMMA } }.any { startsUntyped(it, depth) || it.isPlain && isInTuple(it) }
                BloodTokens.LBRACE -> if (element.children.any { it.elementType === BloodElements.ARM }) element.children.any { takesType(it, depth + 1) } else {
                    val last = back(element.lastChild) ?: return false
                    startsUntyped(generateSequence(last) { back(it) }.take(MAX_PARTS).firstOrNull { isStart(it) }, depth)
                }
                else -> false
            }
            else -> false
        }
    }

    private fun startsUntyped(first: PsiElement?, depth: Int): Boolean {
        if (first == null) return false
        if (first.elementType === BloodTokens.DOT || first.elementType === BloodElements.BLOCK && first.firstChild.elementType === BloodTokens.LBRACKET) return true
        if (first.isWord("match")) return generateSequence(next(first)) { next(it) }.firstOrNull { isBlock(it) }?.let { takesType(it, depth + 1) } == true
        return takesType(first, depth + 1)
    }

    /** Whether the function that is called last may fail. */
    private fun mayFail(expression: Expression): Boolean {
        val callee = Types.callee(expression.last.takeIf { it.elementType === BloodElements.BLOCK } ?: return false) ?: return false
        return targets(callee).any { function -> generateSequence(function.firstChild) { it.nextSibling }.any { it.isWord("fails") } }
    }

    private fun takesSelf(function: NamedElement) = function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS }?.let { parameters ->
        PsiTreeUtil.collectElements(parameters) { it.firstChild == null && it.text == "Self" }.isNotEmpty()
    } == true

    private fun changesReceiver(callee: ReferenceElement): Boolean = targets(callee).any { function ->
        function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS }?.let { next(it.firstChild) }.let { it.isWord("mut") || it.isWord("move") || it.elementType === BloodElements.PATTERN && it!!.text.let { text -> text.startsWith("mut ") || text.startsWith("move ") } }
    }

    /** A namespace, a type and a function are no values, and a variable has a name already. */
    private fun ofPath(last: PsiElement): String? {
        val kinds = targets(last).map { it.kind }
        return if (last is ReferenceElement && kinds.isNotEmpty() && kinds.all { it == Kind.FIELD || it == Kind.CONSTANT || it == Kind.VARIANT }) null else NO_VALUE
    }
}
