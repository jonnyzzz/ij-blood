package com.jonnyzzz.blood

import com.intellij.lexer.LexerBase
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.jonnyzzz.blood.BloodTokens as T

/**
 * Splits text into tokens, by the compiler's `compiler/syntax/parse/lex.blood`.
 *
 * A string has holes with code, such as `"$name"` and `"${f("nested")}"`, and that may have strings again. The stack of what is
 * open doesn't fit into the lexer's state, so the state only says whether there is any: the editor starts again where it is 0.
 *
 * It never looks ahead for the end of a string, so any text takes linear time.
 */
class BloodLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var limit = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var type: IElementType? = null
    private var tokenState = 0

    /** [QUOTED] or [BLOCK] for a string, or else the number of open braces in a hole. */
    private var open = IntArray(8)
    private var size = 0

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        limit = endOffset
        tokenEnd = startOffset
        size = 0
        advance()
    }

    override fun getState(): Int = tokenState
    override fun getTokenType(): IElementType? = type
    override fun getTokenStart(): Int = tokenStart
    override fun getTokenEnd(): Int = tokenEnd
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = limit

    override fun advance() {
        tokenStart = tokenEnd
        tokenState = if (size == 0) 0 else 1
        type = when {
            tokenStart >= limit -> null
            size > 0 && open[size - 1] < 0 -> inString(open[size - 1] == BLOCK)
            else -> code()
        }
    }

    private fun push(what: Int) {
        if (size == open.size) open = open.copyOf(size * 2)
        open[size++] = what
    }

    private fun at(index: Int): Char = if (index < limit) buffer[index] else '\u0000'

    private fun token(type: IElementType, end: Int): IElementType {
        tokenEnd = minOf(end, limit)
        return type
    }

    private fun inString(isBlock: Boolean): IElementType {
        var i = tokenStart
        while (i < limit) {
            val c = buffer[i]
            val found = when {
                c == '"' && !isBlock -> T.STRING_END to 1
                c == '"' && at(i + 1) == '"' && at(i + 2) == '"' -> T.STRING_END to 3
                c == '\\' -> T.ESCAPE to escapeLength(i)
                c == '$' && at(i + 1) == '$' -> T.ESCAPE to 2
                c == '$' && at(i + 1) == '{' -> T.HOLE_OPEN to 2
                c == '$' && isNameStart(at(i + 1)) -> T.HOLE_NAME to 1
                else -> null
            }
            if (found == null) {
                i++
                continue
            }
            if (i > tokenStart) break
            when (found.first) {
                T.STRING_END -> size--
                T.HOLE_OPEN -> push(0)
                T.HOLE_NAME -> push(NAME_HOLE)
            }
            return token(found.first, i + found.second)
        }
        return token(T.STRING, i)
    }

    private fun escapeLength(start: Int): Int = when (at(start + 1)) {
        'x' -> 2 + (0..1).takeWhile { at(start + 2 + it).isHex() }.size
        'u' -> {
            var i = start + 2
            if (at(i) == '{') {
                i++
                while (i < start + 12 && (at(i).isHex() || at(i) == '+')) i++
                if (at(i) == '}') i++
            }
            i - start
        }
        // A line break isn't a part of an escape
        '\n', '\r' -> 1
        else -> 2
    }

    private fun code(): IElementType {
        val start = tokenStart
        val c = buffer[start]
        if (size > 0 && open[size - 1] == NAME_HOLE) {
            size--
            return token(T.IDENTIFIER, wordEnd(start))
        }
        return when {
            isSpace(c) -> {
                var end = start + 1
                while (end < limit && isSpace(buffer[end])) end++
                token(TokenType.WHITE_SPACE, end)
            }
            isNameStart(c) -> word(c)
            c in '0'..'9' -> number()
            c == '"' -> {
                val isBlock = at(start + 1) == '"' && at(start + 2) == '"'
                push(if (isBlock) BLOCK else QUOTED)
                token(T.STRING_START, start + if (isBlock) 3 else 1)
            }
            c == '\'' -> char()
            // In a hole, the rest of the line has the end of the string, and comments aren't allowed
            c == '/' && at(start + 1) == '/' && size == 0 -> token(if (at(start + 2) == '/') T.DOC_COMMENT else T.LINE_COMMENT, lineEnd(start))
            c == '#' && at(start + 1) == '!' && start == 0 -> token(T.LINE_COMMENT, lineEnd(start))
            c == '{' -> {
                if (size > 0) open[size - 1]++
                token(T.LBRACE, start + 1)
            }
            c == '}' -> if (size > 0 && open[size - 1] == 0) {
                size--
                token(T.HOLE_CLOSE, start + 1)
            } else {
                if (size > 0) open[size - 1]--
                token(T.RBRACE, start + 1)
            }
            c == '@' && at(start + 1) == '#' && at(start + 2).isHex() -> {
                var end = start + 2
                while (at(end).isHex()) end++
                token(T.PIN, end)
            }
            else -> sign(c)
        }
    }

    private fun sign(c: Char): IElementType {
        val start = tokenStart
        val next = at(start + 1)
        SINGLE[c]?.let { return token(it, start + 1) }
        return when (c) {
            '.' -> when {
                next != '.' -> token(T.DOT, start + 1)
                at(start + 2) == '.' || at(start + 2) == '=' -> token(T.OPERATOR, start + 3)
                else -> token(T.OPERATOR, start + 2)
            }
            ':' -> if (next == ':') token(T.OPERATOR, start + 2) else token(T.COLON, start + 1)
            '=' -> when (next) {
                '=' -> token(T.OPERATOR, start + 2)
                '>' -> token(T.FAT_ARROW, start + 2)
                else -> token(T.EQ, start + 1)
            }
            '-' -> when (next) {
                '>' -> token(T.ARROW, start + 2)
                '=' -> token(T.OPERATOR, start + 2)
                else -> token(T.OPERATOR, start + 1)
            }
            '<' -> when (next) {
                '<' -> token(T.OPERATOR, start + if (at(start + 2) == '=') 3 else 2)
                '=' -> token(T.OPERATOR, start + 2)
                else -> token(T.LT, start + 1)
            }
            '>' -> when (next) {
                '>' -> if (at(start + 2) == '=') token(T.OPERATOR, start + 3) else token(T.GT_GT, start + 2)
                '=' -> token(T.OPERATOR, start + 2)
                else -> token(T.GT, start + 1)
            }
            '|' -> if (next == '|' || next == '=') token(T.OPERATOR, start + 2) else token(T.PIPE, start + 1)
            '?' -> if (next == '?') token(T.OPERATOR, start + 2) else token(T.QUESTION, start + 1)
            '&' -> token(T.OPERATOR, start + if (next == '&' || next == '=') 2 else 1)
            '+', '*', '/', '%', '^', '!' -> token(T.OPERATOR, start + if (next == '=') 2 else 1)
            '~', '$' -> token(T.OPERATOR, start + 1)
            else -> token(TokenType.BAD_CHARACTER, start + if (c.isHighSurrogate() && next.isLowSurrogate()) 2 else 1)
        }
    }

    private fun word(c: Char): IElementType {
        val start = tokenStart
        val next = at(start + 1)
        if ((c == 'b' || c == 'c') && next == '"') return token(T.STRING, plainStringEnd(start + 2))
        if (c == 'r' && (next == '"' || next == '#')) {
            var quote = start + 1
            while (at(quote) == '#') quote++
            if (at(quote) == '"') return token(T.STRING, rawStringEnd(quote, quote - start - 1))
            if (quote == start + 2 && isNameStart(at(quote))) return token(T.IDENTIFIER, wordEnd(quote))
        }
        val end = wordEnd(start)
        if (end == start + 1 && c == '_') return token(T.UNDERSCORE, end)
        // `std.test` is a name, but `0..self` isn't
        val isMember = start > 0 && buffer[start - 1] == '.' && !(start > 1 && buffer[start - 2] == '.')
        val isKeyword = end - start <= MAX_KEYWORD && buffer.subSequence(start, end).toString() in BloodWords.KEYWORDS
        return token(if (isKeyword && !isMember) T.KEYWORD else T.IDENTIFIER, end)
    }

    private fun wordEnd(start: Int): Int {
        var end = start
        while (end < limit && isNamePart(buffer[end])) end++
        return end
    }

    /** Of a string of bytes, which has escapes but no holes. */
    private fun plainStringEnd(start: Int): Int {
        var i = start
        while (i < limit && buffer[i] != '"') i += if (buffer[i] == '\\') 2 else 1
        return i + 1
    }

    private fun rawStringEnd(quote: Int, hashes: Int): Int {
        var i = quote + 1
        while (i < limit) {
            if (buffer[i++] != '"') continue
            var found = 0
            while (found < hashes && at(i + found) == '#') found++
            if (found == hashes) return i + hashes
            i += found
        }
        return limit
    }

    private fun char(): IElementType {
        var i = tokenStart + 1
        while (i < limit && i < tokenStart + MAX_CHAR && buffer[i] != '\'' && buffer[i] != '\n') i += if (buffer[i] == '\\' && at(i + 1) != '\n') 2 else 1
        return if (at(i) == '\'') token(T.CHAR, i + 1) else token(TokenType.BAD_CHARACTER, tokenStart + 1)
    }

    private fun number(): IElementType {
        val start = tokenStart
        if (buffer[start] == '0' && at(start + 1) in "xXoObB") return token(T.NUMBER, wordEnd(start + 2))
        var end = digits(start)
        // The `0` of `pair.0.1` is a field
        val isMember = start > 0 && buffer[start - 1] == '.' && !(start > 1 && buffer[start - 2] == '.')
        if (!isMember && at(end) == '.' && at(end + 1) in '0'..'9') end = digits(end + 1)
        if (at(end) == 'e' || at(end) == 'E') {
            val exponent = if (at(end + 1) == '+' || at(end + 1) == '-') end + 2 else end + 1
            if (at(exponent) in '0'..'9') end = digits(exponent)
        }
        return token(T.NUMBER, wordEnd(end))
    }

    private fun digits(start: Int): Int {
        var end = start
        while (at(end) in '0'..'9' || at(end) == '_') end++
        return end
    }

    private fun lineEnd(start: Int): Int {
        var end = start
        while (end < limit && buffer[end] != '\n' && buffer[end] != '\r') end++
        return end
    }

    companion object {
        private const val QUOTED = -1
        private const val BLOCK = -2

        /** Behind the `$` of `"$name"`. It is no string, so it has to be positive. */
        private const val NAME_HOLE = Int.MAX_VALUE
        private const val MAX_KEYWORD = 9
        private const val MAX_CHAR = 16

        private val SINGLE = mapOf(
            '(' to T.LPAREN, ')' to T.RPAREN, '[' to T.LBRACKET, ']' to T.RBRACKET, ',' to T.COMMA, ';' to T.SEMICOLON, '@' to T.AT,
        )

        fun isNameStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_'
        fun isNamePart(c: Char): Boolean = isNameStart(c) || c in '0'..'9'
        private fun isSpace(c: Char): Boolean = c == ' ' || c in '\t'..'\r' || c == '\uFEFF'
        private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
