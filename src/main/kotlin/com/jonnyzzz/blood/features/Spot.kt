package com.jonnyzzz.blood.features

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.back

/** What may stand at the caret, so that completion leaves out the rest. */
internal enum class Sort {
    /** Behind the parameters or the result of a function, where `needs` and `fails` go. */
    CLAUSE,
    /** In `needs { }`. */
    SERVICE,
    /** In `fails { }`. */
    ERROR,
    TYPE,
    /** What an `impl` is of, and what a type parameter has to have. */
    TRAIT,
    /** Between the two names of an `impl`, where only `for` goes. */
    FOR,
    /** The name of a parameter, which may have `mut` or `move` in front. */
    PARAMETER,
    /** Where declarations go: in a file, a trait or an `impl`. */
    DECLARATION,
    /** In the code of a function or a test. */
    CODE,
    ANY,
}

/** Where in the code of a function. */
internal enum class Part {
    /** At the start of a line or a block. */
    STATEMENT,
    /** Where a value goes. */
    VALUE,
    /** Behind a value, where only an `else`, a `catch`, an `is` and the like go. */
    BEHIND,
}

/** @property clauses those that may still follow, in their order */
internal class Spot(val sort: Sort, val clauses: List<String> = emptyList(), val isNewLine: Boolean = false, val part: Part = Part.VALUE, val isBehindBlock: Boolean = false) {
    companion object {
        /** Blood takes them only in this order. */
        val CLAUSES = listOf("from", "needs", "fails", "requires", "ensures")
        private const val MAX_STEPS = 2_000
        private val OPENING = setOf(BloodTokens.LBRACE, BloodTokens.LPAREN, BloodTokens.LBRACKET)
        private val CLOSING = setOf(BloodTokens.RBRACE, BloodTokens.RPAREN, BloodTokens.RBRACKET)
        private val HEADLESS = setOf("struct", "enum", "trait", "service", "impl", "const", "type", "layer", "namespace", "test", "let", "bundle")
        private val VALUES = setOf(BloodTokens.IDENTIFIER, BloodTokens.NUMBER, BloodTokens.STRING_END, BloodTokens.CHAR, BloodTokens.QUESTION) + CLOSING
        private val STARTING = setOf(BloodTokens.LBRACE, BloodTokens.SEMICOLON, BloodTokens.FAT_ARROW)
        private const val MAX_HEADER = 100
        private val HOLDERS = setOf(BloodElements.TRAIT, BloodElements.SERVICE, BloodElements.IMPL)

        /** The parser can't make much of code that isn't finished, so this goes by the tokens in front of the [name]. */
        fun at(name: PsiElement): Spot {
            // All of `std.sys.Fs` stands where its `std` does
            var first = name
            while (true) {
                val dot = PsiTreeUtil.prevVisibleLeaf(first)?.takeIf { it.elementType === BloodTokens.DOT } ?: break
                first = PsiTreeUtil.prevVisibleLeaf(dot)?.takeIf { it.elementType === BloodTokens.IDENTIFIER } ?: break
            }
            val before = PsiTreeUtil.prevVisibleLeaf(first)
            impl(before)?.let { return Spot(it) }
            if (isBound(before)) return Spot(Sort.TRAIT)
            if (before.elementType === BloodTokens.COMMA && isTypeArgument(before!!)) return Spot(Sort.TYPE)
            when (before.elementType) {
                BloodTokens.ARROW -> return Spot(Sort.TYPE)
                BloodTokens.COLON -> before!!.let { colon ->
                    // The colon of `a: 1` in a literal follows a mention of the field
                    val named = back(colon)
                    if (named is NamedElement || named.elementType === BloodElements.PATTERN || (colon.parent as? NamedElement)?.kind.let { it == Kind.FIELD || it == Kind.CONSTANT }) return Spot(Sort.TYPE)
                }
                BloodTokens.LPAREN, BloodTokens.COMMA -> if (before!!.parent.elementType === BloodElements.PARAMETERS && before.parent.parent is NamedElement) return Spot(Sort.PARAMETER)
                BloodTokens.EQ -> if ((before!!.parent as? NamedElement)?.kind == Kind.TYPE_ALIAS) return Spot(Sort.TYPE)
                BloodTokens.LT -> back(back(first.parent)).let { if (it?.text?.substringAfterLast('.')?.firstOrNull()?.isUpperCase() == true) return Spot(Sort.TYPE) }
            }
            val isNewLine = before == null || '\n' in name.containingFile.text.subSequence(before.textRange.endOffset, first.textRange.startOffset)
            val seen = HashSet<String>()
            var depth = 0
            var hasParameters = false
            var leaf = before
            var steps = 0
            var isInBrackets = false
            while (leaf != null && steps++ < MAX_STEPS) {
                val type = leaf.elementType
                val previous = PsiTreeUtil.prevVisibleLeaf(leaf)
                when {
                    type in CLOSING -> depth++
                    type in OPENING && depth == 0 -> {
                        if (type === BloodTokens.LBRACE && previous?.text == "needs") return Spot(Sort.SERVICE)
                        if (type === BloodTokens.LBRACE && previous?.text == "fails") return Spot(Sort.ERROR)
                        isInBrackets = true
                        break
                    }
                    type in OPENING -> if (--depth == 0) {
                        if (type === BloodTokens.LPAREN) hasParameters = true
                        // The body of another function
                        if (type === BloodTokens.LBRACE && previous?.text !in CLAUSES) break
                    }
                    depth > 0 -> {}
                    leaf.text == "fn" -> {
                        // In `requires a > 1 && `, a value has to follow
                        val hasContract = "requires" in seen || "ensures" in seen
                        val isComplete = before.elementType.let { it in VALUES || it === BloodTokens.KEYWORD && before!!.text !in CLAUSES || !hasContract && (it === BloodTokens.GT || it === BloodTokens.GT_GT) }
                        if (!hasParameters || !isComplete) break
                        val last = CLAUSES.indexOfLast { it in seen }
                        return Spot(Sort.CLAUSE, CLAUSES.filterIndexed { index, _ -> index > last }, isNewLine)
                    }
                    type === BloodTokens.KEYWORD && leaf.text in CLAUSES -> seen.add(leaf.text)
                    leaf.text in HEADLESS || type === BloodTokens.EQ -> break
                }
                leaf = previous
            }
            val isBehindAttribute = before != null && PsiTreeUtil.findFirstParent(before) { it.elementType === BloodElements.ATTRIBUTE }.let { it != null && !PsiTreeUtil.isAncestor(it, name, true) }
            for (parent in generateSequence(name.parent) { it.parent }) {
                if (parent is NamedElement && (parent.kind == Kind.FUNCTION || parent.kind == Kind.TEST)) return code(before, isNewLine)
                if (parent.elementType in HOLDERS) return Spot(if (isNewLine || isBehindAttribute) Sort.DECLARATION else Sort.ANY)
            }
            // At the start of a line, or behind `pub`
            val isStart = isNewLine || isBehindAttribute || before.text.let { it == "pub" || it == "priv" || it == "linear" || it == "extern" }
            return Spot(if (isStart && !isInBrackets) Sort.DECLARATION else Sort.ANY)
        }

        /** Whether [leaf] is the start of a word that may stand there, such as `ne` for `needs` or `stru` for `struct`. */
        fun isUnfinished(leaf: PsiElement): Boolean {
            val word = leaf.text
            if (leaf.elementType !== BloodTokens.IDENTIFIER || !word.all { it in 'a'..'z' }) return false
            val spot = at(leaf)
            val words = if (spot.sort == Sort.CLAUSE) spot.clauses + (if (spot.isNewLine) SourceCompletion.DECLARING else emptyList()) else if (spot.sort == Sort.DECLARATION) SourceCompletion.DECLARING else emptyList()
            return words.any { it.startsWith(word) }
        }

        private fun code(before: PsiElement?, isNewLine: Boolean): Spot {
            val type = before.elementType
            val part = when {
                isNewLine || type in STARTING -> Part.STATEMENT
                // `scope` and the like are no keywords for the lexer everywhere
                type in VALUES && before!!.text !in SourceCompletion.CODE_WORDS -> Part.BEHIND
                else -> Part.VALUE
            }
            return Spot(Sort.CODE, isNewLine = isNewLine, part = part, isBehindBlock = type === BloodTokens.RBRACE)
        }

        /** Behind `T:`, `T: ?` and `T: Eq + ` among the type parameters. */
        private fun isBound(before: PsiElement?): Boolean {
            var leaf = before ?: return false
            var steps = 0
            while (steps++ < MAX_HEADER) {
                val previous = PsiTreeUtil.prevVisibleLeaf(leaf) ?: return false
                val type = leaf.elementType
                if (type === BloodTokens.COLON) return (back(leaf) as? NamedElement)?.kind == Kind.TYPE_PARAMETER
                val isSign = type === BloodTokens.QUESTION || leaf.text == "+"
                // Only those two may be right in front
                if (!isSign && (steps == 1 || type !== BloodTokens.IDENTIFIER && type !== BloodTokens.DOT)) return false
                leaf = previous
            }
            return false
        }

        /** In `Result<T, `, behind the [comma]. */
        private fun isTypeArgument(comma: PsiElement): Boolean {
            var depth = 0
            for (leaf in generateSequence(PsiTreeUtil.prevVisibleLeaf(comma)) { PsiTreeUtil.prevVisibleLeaf(it) }.take(MAX_HEADER)) when (val type = leaf.elementType) {
                BloodTokens.GT -> depth++
                BloodTokens.GT_GT -> depth += 2
                BloodTokens.LT -> if (depth-- == 0) {
                    val owner = PsiTreeUtil.prevVisibleLeaf(leaf) ?: return false
                    return owner.text[0].isUpperCase() && !(owner.parent is NamedElement && owner.parent.firstChild !== owner)
                }
                BloodTokens.LBRACE, BloodTokens.RBRACE, BloodTokens.SEMICOLON, BloodTokens.LPAREN -> if (depth == 0 || type !== BloodTokens.LPAREN) return false
            }
            return false
        }

        /** In `impl<T> Show<T> for Item<T>`, behind [before]. */
        private fun impl(before: PsiElement?): Sort? {
            val header = generateSequence(before) { PsiTreeUtil.prevVisibleLeaf(it) }.take(MAX_HEADER)
                .takeWhile { it.elementType !== BloodTokens.LBRACE && it.elementType !== BloodTokens.RBRACE && it.elementType !== BloodTokens.SEMICOLON }.toList()
            val start = header.indexOfFirst { it.text == "impl" && it.parent.elementType === BloodElements.IMPL }
            if (start < 0) return null
            val words = header.take(start).asReversed()
            var depth = 0
            var hasTrait = false
            var hasFor = false
            words.forEachIndexed { index, word ->
                when {
                    word.elementType === BloodTokens.LT -> depth++
                    word.elementType === BloodTokens.GT -> depth--
                    word.elementType === BloodTokens.GT_GT -> depth -= 2
                    depth > 0 -> {}
                    word.text == "for" -> hasFor = true
                    index > 0 || word.elementType === BloodTokens.IDENTIFIER -> hasTrait = true
                }
            }
            return if (depth > 0) null else if (hasFor) Sort.TYPE.takeIf { before?.text == "for" } else if (hasTrait) Sort.FOR else Sort.TRAIT
        }
    }
}
