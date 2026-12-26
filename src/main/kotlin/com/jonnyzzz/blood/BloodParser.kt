package com.jonnyzzz.blood

import com.intellij.lang.ASTNode
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.jonnyzzz.blood.BloodElements as E
import com.jonnyzzz.blood.BloodTokens as T

/**
 * Finds a file's declarations, patterns and names, after the compiler's `compiler/syntax/parse` and its tree-sitter grammar.
 *
 * It leaves types and expressions as runs of names and brackets, so code that is still being typed, or that a later version of
 * the language adds, does no harm to the declarations around it. A run ends where the compiler sees a new statement: at a line
 * break, unless the code on one of its sides needs the other.
 */
class BloodParser : PsiParser {
    override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
        val file = builder.mark()
        Parsing(builder).file()
        file.done(root)
        return builder.treeBuilt
    }

    /** What the brackets around the current token hold. */
    private enum class Inside { CODE, ITEMS, FIELDS, VARIANTS, PARAMETERS, ARMS }

    private class Parsing(private val b: PsiBuilder) {
        private val closers = ArrayList<IElementType>()

        /** How many brackets are open around members that are at the start of their lines, like the items around. */
        private val unindented = ArrayList<Int>()
        private var depth = 0

        /** How many brackets are open around the head of an `if` or a `while`, where a `{` starts its block. */
        private var headAt = -1

        private var previous: IElementType? = null
        private var previousText: String? = null

        fun file() {
            while (!b.eof()) run(Inside.ITEMS) { false }
        }

        private fun at(type: IElementType) = b.tokenType === type
        private fun atWord(text: String) = (at(T.IDENTIFIER) || at(T.KEYWORD)) && b.tokenText == text

        private fun advance() {
            previous = b.tokenType
            previousText = if (previous === T.OPERATOR || previous === T.KEYWORD) b.tokenText else null
            b.advanceLexer()
        }

        private fun keyword() {
            if (at(T.IDENTIFIER)) b.remapCurrentToken(T.KEYWORD)
            advance()
        }

        /** Whether it closes a bracket around the current token, or shows that one was never closed. */
        private fun atClose() = b.eof() || closers.isNotEmpty() && (b.tokenType in closers || atOuterItem())

        /** Code in brackets is never at the start of a line in such a way, so it is broken, and the next item isn't a part of it. */
        private fun atOuterItem(): Boolean {
            if (b.tokenType !== T.KEYWORD) return false
            val offset = b.currentOffset
            if (offset > 0 && b.originalText[offset - 1] != '\n') return false
            if (unindented.lastOrNull() == closers.size && b.tokenText in MEMBER_WORDS) return false
            return when (b.tokenText) {
                "pub", "priv" -> b.lookAhead(1).let { it === T.KEYWORD || it === T.IDENTIFIER }
                "fn", "struct", "enum", "const", "namespace" -> b.lookAhead(1) === T.IDENTIFIER
                "test" -> b.lookAhead(1) === T.STRING_START
                else -> false
            }
        }

        // Where statements end

        private fun isAfterLineBreak(): Boolean {
            var i = -1
            while (true) {
                val type = b.rawLookup(i) ?: return true
                if (type === TokenType.WHITE_SPACE) {
                    for (at in b.rawTokenTypeStart(i) until b.rawTokenTypeStart(i + 1)) if (b.originalText[at] == '\n') return true
                } else if (type !in T.COMMENTS) return false
                i--
            }
        }

        private fun charBehind(): Char = b.originalText.getOrElse(b.rawTokenTypeStart(1)) { '\n' }

        private fun atStatement(): Boolean = !needsMore() && !continues() && isAfterLineBreak()

        /** Whether the last token can't end a statement. */
        private fun needsMore() = when (previous) {
            T.OPERATOR, T.EQ, T.FAT_ARROW, T.ARROW, T.COLON, T.COMMA, T.DOT, T.LT, T.PIPE -> true
            else -> false
        }

        /** Whether the current token can't start a statement. */
        private fun continues(): Boolean = when (b.tokenType) {
            T.EQ, T.FAT_ARROW, T.ARROW, T.COLON, T.COMMA, T.LT, T.GT, T.GT_GT, T.QUESTION -> true
            // `-x` and `|x| ..` are something new, but `- x` isn't
            T.PIPE -> charBehind().isWhitespace()
            T.OPERATOR -> when (b.tokenText) {
                "-" -> charBehind().isWhitespace()
                "!", "~", "$", "..", "..." -> false
                else -> true
            }
            // `.map(..)`, but not the `.Some(..)` of the next arm
            T.DOT -> charBehind().let { it in 'a'..'z' || it == '_' }
            T.KEYWORD -> b.tokenText == "else"
            T.IDENTIFIER -> when (b.tokenText) {
                "is", "catch" -> b.lookAhead(1).let { it !== T.EQ && it !== T.DOT && it !== T.LPAREN && it !== T.COLON }
                else -> false
            }
            else -> false
        }

        // Runs of code

        /** Reads up to where [stops] holds, or to the end of the brackets around. */
        private fun run(inside: Inside, stops: () -> Boolean) {
            while (!atClose() && !stops()) {
                val offset = b.currentOffset
                element(inside)
                if (b.currentOffset == offset && !b.eof()) advance()
            }
        }

        /** An expression or a type, up to the next statement. */
        private fun expression(stops: () -> Boolean = { false }) {
            var isFirst = true
            run(Inside.CODE) {
                // What starts it may stand on a line of its own
                val ends = at(T.SEMICOLON) || stops() || !isFirst && atStatement()
                isFirst = false
                ends
            }
        }

        private fun element(inside: Inside) {
            // Code that is typed or generated can be nested deeper than the stack allows
            if (depth > MAX_DEPTH) return flat()
            depth++
            when (inside) {
                Inside.ITEMS -> if (!item()) code()
                Inside.FIELDS -> member(E.FIELD)
                Inside.VARIANTS -> member(E.VARIANT)
                Inside.PARAMETERS -> parameter()
                Inside.ARMS -> arm()
                Inside.CODE -> code()
            }
            depth--
        }

        /** Skips a token, or a bracket with all that it holds. */
        private fun flat() {
            var open = 0
            do {
                if (b.tokenType in OPENERS) open++
                if (b.tokenType in CLOSERS || at(T.STRING_END)) open--
                advance()
            } while (open > 0 && !b.eof())
        }

        private fun code() {
            when (val type = b.tokenType) {
                T.LBRACE, T.LPAREN, T.LBRACKET -> brackets(Inside.CODE)
                T.STRING_START -> string()
                T.AT -> attribute()
                T.PIPE -> if (startsClosure()) pipeClosure() else advance()
                T.IDENTIFIER -> word()
                T.KEYWORD -> when (b.tokenText) {
                    "let" -> let()
                    "if", "while" -> control()
                    "for" -> loopOver()
                    "loop" -> {
                        val marker = b.mark()
                        advance()
                        if (at(T.LPAREN)) brackets(Inside.PARAMETERS, E.PARAMETERS)
                        if (at(T.LBRACE)) brackets(Inside.CODE)
                        marker.done(E.CONTROL)
                    }
                    "match" -> {
                        advance()
                        head { at(T.LBRACE) }
                        if (at(T.LBRACE)) brackets(Inside.ARMS)
                    }
                    // Its block isn't that of an `if` around it
                    "else" -> {
                        advance()
                        if (at(T.LBRACE)) brackets(Inside.CODE)
                    }
                    else -> advance()
                }
                TokenType.BAD_CHARACTER -> {
                    val marker = b.mark()
                    val text = b.tokenText
                    while (at(TokenType.BAD_CHARACTER)) advance()
                    marker.error(if (text == "'") "A character needs a closing '" else "Unexpected '$text'")
                }
                T.OPERATOR -> if (b.tokenText == "/" && charBehind() == '*') {
                    val marker = b.mark()
                    advance()
                    marker.error("Blood has no block comments: start each line with //")
                } else advance()
                in CLOSERS -> unexpected()
                else -> if (type != null) advance()
            }
        }

        /** One error for all that stand together: the IDE takes quadratic time for errors without anything between them. */
        private fun unexpected() {
            val marker = b.mark()
            val text = b.tokenText
            do advance() while (b.tokenType in CLOSERS && b.tokenType !in closers)
            marker.error("Unexpected '$text'")
        }

        private fun reference() = name(E.REFERENCE)

        private fun name(type: IElementType) {
            val marker = b.mark()
            advance()
            marker.done(type)
        }

        /** A name, or a word that is a keyword only in some places. */
        private fun word() {
            val next = b.lookAhead(1)
            when (b.tokenText) {
                "is" -> if (isAfterOperand() && next !== T.EQ && next !== T.COMMA && next !in CLOSERS && !(next === T.DOT && charBehind() == '.')) {
                    keyword()
                    isPattern()
                } else reference()
                "catch" -> if (next === T.LBRACE) {
                    keyword()
                    brackets(Inside.ARMS)
                } else reference()
                // The `all` of `for x in all { .. }` is a name
                "fork", "all", "race", "race_ok", "scope" -> if (next === T.LBRACE && headAt == closers.size) reference() else if (next === T.LBRACE || b.tokenText == "scope" && next === T.LPAREN && previous !== T.DOT) {
                    keyword()
                    if (at(T.LPAREN)) brackets(Inside.CODE)
                    if (at(T.LBRACE)) brackets(Inside.CODE)
                } else reference()
                // The `from` of `if at < from { .. }` is a name
                "provide", "quote", "try", "needs", "from", "fails" -> if (next === T.LBRACE && headAt == closers.size && (needsMore() || previous === T.GT)) reference() else if (next === T.LBRACE) {
                    keyword()
                    brackets(Inside.CODE)
                } else if ((b.tokenText == "try" || b.tokenText == "fails") && startsOperand(next)) keyword() else reference()
                "with_timeout" -> if (next === T.LBRACE || next === T.LPAREN && previous !== T.DOT) {
                    keyword()
                    if (at(T.LPAREN)) brackets(Inside.CODE)
                    if (at(T.LBRACE)) brackets(Inside.CODE)
                } else reference()
                "assert", "fail" -> if (startsOperand(next) || next === T.LPAREN && b.tokenText == "assert") keyword() else reference()
                "defer", "errdefer", "dyn", "where", "view" -> if (startsOperand(next)) keyword() else reference()
                "as", "in" -> if (isAfterOperand() && startsOperand(next)) keyword() else reference()
                else -> reference()
            }
        }

        private fun isAfterOperand() = when (previous) {
            T.IDENTIFIER, T.RPAREN, T.RBRACKET, T.RBRACE, T.STRING, T.STRING_END, T.NUMBER, T.CHAR, T.QUESTION, T.GT -> true
            T.KEYWORD -> previousText == "self" || previousText == "true" || previousText == "false" || previousText == "Self"
            else -> false
        }

        /** Whether [next] is what a word like `fail` is for, and not an operator that uses the word as a name. */
        private fun startsOperand(next: IElementType?): Boolean {
            if (!charBehind().let { it == ' ' || it == '\t' }) return false
            return when (next) {
                T.IDENTIFIER, T.NUMBER, T.STRING, T.STRING_START, T.CHAR, T.LPAREN, T.LBRACKET, T.LBRACE, T.DOT, T.KEYWORD -> true
                T.OPERATOR -> b.rawLookup(2) === T.OPERATOR && b.originalText[b.rawTokenTypeStart(2)].let { it == '!' || it == '-' || it == '~' || it == '$' } &&
                    b.originalText.getOrElse(b.rawTokenTypeStart(3)) { ' ' }.let { !it.isWhitespace() && it != '=' }
                else -> false
            }
        }

        private fun brackets(inside: Inside, type: IElementType = E.BLOCK) {
            val closer = PAIRS.getValue(b.tokenType!!)
            val marker = b.mark()
            advance()
            closers.add(closer)
            // Has to be known before the first member is taken for an item that follows
            if ((inside == Inside.ITEMS || inside == Inside.FIELDS) && b.currentOffset.let { it > 0 && b.originalText[it - 1] == '\n' }) unindented.add(closers.size)
            if (closer === T.RBRACE && inside == Inside.CODE) closureHead()
            while (!atClose()) run(inside) { false }
            if (unindented.lastOrNull() == closers.size) unindented.removeLast()
            closers.removeLast()
            if (at(closer)) advance() else b.error("'${CLOSER_TEXT[closer]}' expected")
            marker.done(type)
        }

        /** The name of a test, in which `$` is only a sign. */
        private fun plainString() {
            val marker = b.mark()
            var open = 0
            do {
                if (at(T.STRING_START)) open++
                if (at(T.STRING_END)) open--
                advance()
            } while (open > 0 && !b.eof())
            if (open > 0) b.error("The string has no end")
            marker.done(E.STRING_LITERAL)
        }

        /** A string, whose holes hold code. */
        private fun string() {
            val marker = b.mark()
            advance()
            while (!b.eof() && !at(T.STRING_END)) when (b.tokenType) {
                T.HOLE_NAME -> {
                    advance()
                    if (at(T.IDENTIFIER)) reference()
                }
                T.HOLE_OPEN -> {
                    val offset = b.currentOffset
                    if (depth > MAX_DEPTH) flat() else {
                        depth++
                        brackets(Inside.CODE)
                        depth--
                    }
                    if (b.currentOffset == offset) advance()
                }
                else -> advance()
            }
            if (at(T.STRING_END)) advance() else b.error("The string has no end")
            marker.done(E.STRING_LITERAL)
        }

        private fun attribute() {
            val marker = b.mark()
            advance()
            while (at(T.IDENTIFIER) || at(T.KEYWORD)) {
                reference()
                if (at(T.DOT)) advance() else break
            }
            if (at(T.LPAREN) && !isAfterLineBreak()) brackets(Inside.CODE)
            marker.done(E.ATTRIBUTE)
        }

        // Declarations

        /** Reads a declaration with its attributes and marks, if there is one. */
        private fun item(): Boolean {
            when (b.tokenType) {
                T.AT, T.PIN, T.KEYWORD -> {}
                T.IDENTIFIER -> if (b.tokenText !in ITEM_WORDS) return false
                else -> return false
            }
            if (atWord("let")) return false
            val marker = b.mark()
            var isMarked = false
            while (true) {
                if (at(T.AT)) attribute()
                else if (at(T.PIN) || atWord("pub") || atWord("priv")) advance()
                else if (at(T.IDENTIFIER) && b.tokenText in MARKS && b.lookAhead(1).let { it === T.KEYWORD || it === T.IDENTIFIER }) keyword()
                else break
                isMarked = true
            }
            val type = itemType()
            if (type == null) {
                marker.drop()
                // Not in front of the code that follows, but behind the marks, which stand for nothing
                if (isMarked) b.error("Declaration expected")
                return isMarked
            }
            keyword()
            when (type) {
                E.NAMESPACE -> {
                    while (at(T.IDENTIFIER) || at(T.KEYWORD)) {
                        if (at(T.KEYWORD)) b.remapCurrentToken(T.IDENTIFIER)
                        advance()
                        if (at(T.DOT)) advance() else break
                    }
                    if (at(T.SEMICOLON)) advance()
                }
                E.IMPL -> {
                    if (at(T.LT)) generics()
                    header(Inside.ITEMS)
                }
                E.TEST -> {
                    if (at(T.STRING_START)) plainString() else if (at(T.STRING)) advance()
                    if (at(T.LPAREN)) brackets(Inside.PARAMETERS, E.PARAMETERS)
                    header(Inside.CODE)
                }
                E.CONSTANT, E.TYPE_ALIAS, E.BUNDLE -> {
                    declaredName()
                    if (at(T.LT)) generics()
                    expression()
                    if (at(T.SEMICOLON)) advance()
                }
                else -> {
                    declaredName()
                    if (at(T.LT)) generics()
                    if (at(T.LPAREN)) brackets(Inside.PARAMETERS, E.PARAMETERS)
                    header(
                        when (type) {
                            E.STRUCT -> Inside.FIELDS
                            E.ENUM -> Inside.VARIANTS
                            E.FUNCTION -> Inside.CODE
                            else -> Inside.ITEMS
                        }
                    )
                }
            }
            marker.done(type)
            return true
        }

        private fun itemType(): IElementType? {
            val isNamed = b.lookAhead(1).let { it === T.IDENTIFIER || it === T.KEYWORD }
            return when (b.tokenType) {
                T.KEYWORD -> when (b.tokenText) {
                    "fn" -> if (b.lookAhead(1) !== T.LPAREN) E.FUNCTION else null
                    "struct" -> E.STRUCT
                    "enum" -> E.ENUM
                    "const" -> E.CONSTANT
                    "namespace" -> E.NAMESPACE
                    "test" -> E.TEST
                    else -> null
                }
                T.IDENTIFIER -> when (b.tokenText) {
                    "trait" -> if (isNamed) E.TRAIT else null
                    "service" -> if (isNamed) E.SERVICE else null
                    "layer" -> if (isNamed) E.LAYER else null
                    "bundle" -> if (isNamed) E.BUNDLE else null
                    "type" -> if (isNamed) E.TYPE_ALIAS else null
                    "impl" -> if (isNamed || b.lookAhead(1) === T.LT) E.IMPL else null
                    "prop" -> if (b.lookAhead(1) === T.STRING_START) E.TEST else null
                    else -> null
                }
                else -> null
            }
        }

        /** The `Line.total` of `fn Line.total(..)`, of which `total` is the name. */
        private fun declaredName() {
            while (at(T.IDENTIFIER) && b.lookAhead(1) === T.DOT) {
                reference()
                advance()
            }
            if (at(T.IDENTIFIER)) advance() else b.error(if (at(T.KEYWORD)) "'${b.tokenText}' is a keyword: write r#${b.tokenText} to name it" else "Name expected")
        }

        /** What stands between a name and a body, and then the body or what is in its place. */
        private fun header(body: Inside) {
            while (!atClose()) {
                when {
                    at(T.LBRACE) -> return brackets(body)
                    at(T.SEMICOLON) -> return advance()
                    atNextItem() -> return
                    at(T.EQ) -> {
                        advance()
                        if (at(T.LBRACE)) return brackets(Inside.CODE)
                        expression()
                        if (at(T.SEMICOLON)) advance()
                        return
                    }
                    atWord("ensures") && b.lookAhead(1) === T.LBRACE -> {
                        advance()
                        brackets(Inside.CODE)
                    }
                    at(T.IDENTIFIER) && (b.tokenText == "default" || b.tokenText == "where") && b.lookAhead(1) === T.IDENTIFIER -> keyword()
                    b.tokenType in CLOSERS -> return
                    // `impl Eq for Pair`
                    atWord("for") -> advance()
                    // `needs { .. }` is code too, and takes its braces with it
                    else -> element(Inside.CODE)
                }
            }
        }

        /** A header has no end of its own where a function has no body, as in a trait. */
        private fun atNextItem(): Boolean {
            if (!isAfterLineBreak() || needsMore()) return false
            return when (b.tokenType) {
                T.AT, T.PIN -> true
                T.OPERATOR -> b.tokenText == ".."
                T.KEYWORD -> when (b.tokenText) {
                    "fn" -> b.lookAhead(1) !== T.LPAREN
                    "pub", "priv", "struct", "enum", "const", "namespace", "test", "let" -> true
                    else -> false
                }
                T.IDENTIFIER -> b.tokenText in ITEM_WORDS && (itemType() != null || b.tokenText in MARKS && b.lookAhead(1).let { it === T.IDENTIFIER || it === T.KEYWORD })
                else -> false
            }
        }

        private fun generics() {
            var angles = 0
            var startsParameter = false
            while (!atClose() && !at(T.LBRACE) && !at(T.SEMICOLON) && !atNextItem()) {
                when {
                    at(T.LT) -> { angles++; advance(); startsParameter = angles == 1; continue }
                    at(T.GT) || at(T.GT_GT) -> {
                        angles -= if (at(T.GT)) 1 else 2
                        advance()
                        if (angles <= 0) return
                    }
                    at(T.COMMA) -> { advance(); startsParameter = angles == 1; continue }
                    startsParameter && at(T.IDENTIFIER) -> name(E.TYPE_PARAMETER)
                    b.tokenType in CLOSERS -> return
                    else -> element(Inside.CODE)
                }
                startsParameter = false
            }
        }

        /** The `Map<u8, u8> = a` of a field or a parameter, up to the comma behind it, which isn't the one in the type. */
        private fun typeAndValue() {
            var angles = 0
            var isType = true
            expression {
                if (at(T.EQ)) isType = false
                if (isType) when (b.tokenType) {
                    T.LT -> angles++
                    T.GT -> angles--
                    T.GT_GT -> angles -= 2
                }
                // While one types, the next field may follow an open `<`
                at(T.COMMA) && (!isType || angles <= 0 || b.lookAhead(1) === T.IDENTIFIER && b.lookAhead(2) === T.COLON)
            }
        }

        /** A field or a variant. */
        private fun member(type: IElementType) {
            if (at(T.COMMA) || at(T.SEMICOLON)) return advance()
            val marker = b.mark()
            val start = b.currentOffset
            while (at(T.AT) || at(T.PIN) || (atWord("pub") || atWord("priv")) && b.lookAhead(1) !== T.COLON) if (at(T.AT)) attribute() else advance()
            if (!at(T.IDENTIFIER)) {
                marker.drop()
                // Such as `..$fields` in a quote
                if (b.currentOffset == start) code()
                return
            }
            advance()
            if (type === E.VARIANT && at(T.LBRACE)) brackets(Inside.FIELDS)
            // The next one may follow with only a line break
            if (!atStatement()) typeAndValue()
            marker.done(type)
        }

        private fun parameter() {
            if (at(T.COMMA) || at(T.SEMICOLON)) return advance()
            val offset = b.currentOffset
            while (at(T.AT)) attribute()
            if (at(T.OPERATOR) && b.tokenText == "...") advance()
            pattern { at(T.COLON) || at(T.COMMA) || at(T.EQ) }
            if (at(T.COLON)) {
                advance()
                typeAndValue()
            } else if (!at(T.COMMA)) {
                expression { at(T.COMMA) }
            }
            if (b.currentOffset == offset) code()
        }

        // Code with names of its own

        private fun let() {
            val marker = b.mark()
            advance()
            pattern { at(T.COLON) || at(T.EQ) || at(T.SEMICOLON) || atStatement() }
            if (!atStatement()) expression()
            marker.done(E.LET)
        }

        /** Reads the head of an `if`, a `while`, a `match` or a `for`, up to its block. */
        private fun head(stops: () -> Boolean) {
            val outer = headAt
            headAt = closers.size
            // A `;` or an item can't stand here, so the block is missing
            run(Inside.CODE) { stops() || at(T.SEMICOLON) }
            headAt = outer
        }

        private fun control() {
            val marker = b.mark()
            advance()
            head { at(T.LBRACE) }
            if (at(T.LBRACE)) brackets(Inside.CODE)
            marker.done(E.CONTROL)
        }

        private fun loopOver() {
            if (closers.lastOrNull() === T.RBRACKET) {
                val marker = b.mark()
                advance()
                loopPattern()
                run(Inside.CODE) { atWord("for") || atWord("if") }
                // It has no block
                if (atWord("if")) advance()
                run(Inside.CODE) { atWord("for") }
                marker.done(E.COMPREHENSION)
                return
            }
            val marker = b.mark()
            val iterator = b.mark()
            advance()
            loopPattern()
            head { at(T.LBRACE) }
            // The names of the loop aren't in scope in what it goes over
            iterator.done(E.LET)
            if (at(T.LBRACE)) brackets(Inside.CODE)
            marker.done(E.CONTROL)
        }

        private fun loopPattern() {
            pattern { atWord("in") || at(T.COLON) || at(T.LBRACE) || at(T.SEMICOLON) || atStatement() }
            if (at(T.COLON)) run(Inside.CODE) { atWord("in") || at(T.LBRACE) || at(T.SEMICOLON) || atStatement() }
            if (atWord("in")) keyword()
        }

        private fun arm() {
            if (at(T.COMMA) || at(T.SEMICOLON)) return advance()
            val marker = b.mark()
            val offset = b.currentOffset
            var isFirst = true
            fun ends(): Boolean {
                val ends = at(T.COMMA) || at(T.SEMICOLON) || !isFirst && atStatement()
                isFirst = false
                return ends
            }
            pattern { at(T.FAT_ARROW) || atWord("if") || ends() }
            if (atWord("if")) {
                advance()
                run(Inside.CODE) { at(T.FAT_ARROW) || ends() }
            }
            if (at(T.FAT_ARROW)) {
                advance()
                if (at(T.LBRACE)) {
                    brackets(Inside.CODE)
                    // The next arm may follow with no comma, but so may the rest of `{ a }.b()`
                    if (at(T.DOT) && continues() || at(T.QUESTION) || at(T.OPERATOR)) armValue()
                } else {
                    armValue()
                }
            } else if (b.currentOffset == offset) {
                code()
            }
            marker.done(E.ARM)
        }

        /** Reads up to the comma behind the value, which isn't one of those in `f<A, B>(..)`. */
        private fun armValue() {
            var commas = 0
            expression {
                if (commas == 0 && at(T.LT)) commas = commasInTypes()
                at(T.COMMA) && commas-- <= 0
            }
        }

        /** How many commas the type arguments have that start here, or none if this `<` compares. */
        private fun commasInTypes(): Int {
            var angles = 0
            var commas = 0
            for (i in 0 until MAX_AHEAD) {
                when (b.lookAhead(i)) {
                    T.LT -> angles++
                    T.GT -> angles--
                    T.GT_GT -> angles -= 2
                    T.COMMA -> commas++
                    T.IDENTIFIER, T.KEYWORD, T.DOT, T.NUMBER, T.LPAREN, T.RPAREN, T.LBRACKET, T.RBRACKET -> {}
                    else -> return 0
                }
                if (angles <= 0) return if (angles == 0 && b.lookAhead(i + 1).let { it === T.LPAREN || it === T.DOT }) commas else 0
            }
            return 0
        }

        /** The `a, b =>` of `{ a, b => .. }`, if the braces around are those of a closure. */
        private fun closureHead() {
            if (at(T.FAT_ARROW)) return advance()
            if (!startsClosureHead()) return
            if (at(T.LPAREN)) {
                brackets(Inside.PARAMETERS, E.PARAMETERS)
                run(Inside.CODE) { at(T.FAT_ARROW) }
            } else while (!atClose() && !at(T.FAT_ARROW)) {
                val offset = b.currentOffset
                pattern { at(T.COLON) || at(T.COMMA) || at(T.FAT_ARROW) }
                run(Inside.CODE) { at(T.COMMA) || at(T.FAT_ARROW) }
                if (at(T.COMMA)) advance()
                if (b.currentOffset == offset) break
            }
            if (at(T.FAT_ARROW)) advance()
        }

        private fun startsClosureHead(): Boolean {
            if (!at(T.LPAREN) && !at(T.IDENTIFIER) && !at(T.UNDERSCORE) && !atWord("mut") && !atWord("move")) return false
            var open = 0
            var angles = 0
            for (i in 0 until MAX_AHEAD) when (b.lookAhead(i)) {
                null, T.SEMICOLON, T.EQ, T.STRING_START -> return false
                T.FAT_ARROW -> if (open == 0) return true
                T.LPAREN, T.LBRACKET, T.LBRACE -> open++
                T.RPAREN, T.RBRACKET, T.RBRACE -> if (--open < 0) return false
                T.LT -> angles++
                T.GT -> angles--
                T.KEYWORD, T.OPERATOR, T.QUESTION, T.STRING, T.CHAR, T.AT -> if (open == 0 && i > 0 && b.lookAhead(i - 1) !== T.COMMA && !isTypeSign(i)) return false
                // `{ a.b() }` and `{ a b }` are code, but `{ a: std.Vec<u8> => .. }` isn't
                T.DOT -> if (open == 0 && i == 1) return false
                else -> {}
            }
            return false
        }

        /** The `|` and `mut` of a type don't stand in the way. */
        private fun isTypeSign(ahead: Int) = b.lookAhead(ahead - 1).let { it === T.COLON || it === T.ARROW || it === T.LT || it === T.IDENTIFIER }

        private fun startsClosure() = when (previous) {
            // `f(|x| x)`, but not the type in `f: |u8| -> bool`
            null, T.LPAREN, T.LBRACKET, T.LBRACE, T.COMMA, T.SEMICOLON, T.FAT_ARROW, T.HOLE_OPEN, T.EQ -> true
            T.COLON -> closers.lastOrNull() === T.RPAREN
            else -> false
        }

        private fun pipeClosure() {
            advance()
            while (!atClose() && !at(T.PIPE)) {
                val offset = b.currentOffset
                pattern { at(T.COLON) || at(T.COMMA) || at(T.PIPE) }
                run(Inside.CODE) { at(T.COMMA) || at(T.PIPE) || at(T.SEMICOLON) }
                if (at(T.COMMA)) advance()
                if (b.currentOffset == offset || at(T.SEMICOLON)) return
            }
            if (at(T.PIPE)) {
                advance()
                // It ends the parameters, so a `|` behind it is no closure's
                previous = T.RPAREN
            }
        }

        // Patterns

        private fun pattern(stops: () -> Boolean) {
            val marker = b.mark()
            patternContents(false, stops)
            marker.done(E.PATTERN)
        }

        private fun patternContents(isFields: Boolean, stops: () -> Boolean) {
            while (!atClose() && !stops()) patternPart(isFields)
        }

        private fun patternPart(isFields: Boolean) {
            val next = b.lookAhead(1)
            when {
                b.tokenType in PAIRS -> if (depth > MAX_DEPTH) flat() else {
                    val closer = PAIRS.getValue(b.tokenType!!)
                    val marker = b.mark()
                    advance()
                    closers.add(closer)
                    depth++
                    patternContents(closer === T.RBRACE) { false }
                    depth--
                    closers.removeLast()
                    if (at(closer)) advance() else b.error("'${CLOSER_TEXT[closer]}' expected")
                    marker.done(E.BLOCK)
                }
                b.tokenType in CLOSERS -> unexpected()
                at(T.STRING_START) -> string()
                // `Some`, `MAX`, `.none`, `Some(..)`, `std.sys.IoError`, and the field of `Point { x: left }`
                at(T.IDENTIFIER) -> when {
                    (b.tokenText == "view" || b.tokenText == "move") && next === T.IDENTIFIER -> keyword()
                    b.tokenText!!.let { it[0].isUpperCase() || it in BloodWords.PRIMITIVES } || previous === T.DOT || next === T.LPAREN || next === T.LBRACE
                        || next === T.DOT || next === T.COLON && isFields -> reference()
                    else -> name(E.BINDING)
                }
                at(T.AT) -> attribute()
                else -> advance()
            }
        }

        /** The pattern behind an `is`, which ends by itself: `x is .Some(v) && v > 0`. */
        private fun isPattern() {
            val marker = b.mark()
            if (atWord("mut") || atWord("move")) advance()
            while (!atClose()) {
                if (at(T.OPERATOR) && b.tokenText == "-") advance()
                when (b.tokenType) {
                    T.NUMBER, T.CHAR, T.STRING, T.UNDERSCORE -> advance()
                    T.STRING_START -> string()
                    T.LPAREN, T.LBRACKET -> patternPart(false)
                    T.KEYWORD -> if (atWord("true") || atWord("false") || atWord("Self")) advance() else break
                    T.DOT, T.IDENTIFIER -> {
                        if (at(T.DOT)) advance()
                        while (at(T.IDENTIFIER)) {
                            patternPart(false)
                            if (at(T.LT)) generics()
                            if (at(T.DOT) && b.lookAhead(1) === T.IDENTIFIER && !isAfterLineBreak()) advance() else break
                        }
                        if (!isAfterLineBreak() && (at(T.LPAREN) || at(T.LBRACE) && isPatternBrace())) patternPart(false)
                    }
                    else -> break
                }
                if (at(T.OPERATOR) && (b.tokenText == "..=" || b.tokenText == "..")) advance()
                else if (at(T.PIPE) && !atStatement()) advance()
                else break
            }
            marker.done(E.PATTERN)
        }

        /** In the head of an `if`, the `{` of `x is Point { a }` may start the block instead. */
        private fun isPatternBrace(): Boolean {
            if (headAt != closers.size) return true
            var open = 0
            for (i in 0 until MAX_AHEAD) when (b.lookAhead(i)) {
                null -> return false
                T.LBRACE -> open++
                T.RBRACE -> if (--open == 0) return b.lookAhead(i + 1).let { it === T.LBRACE || it === T.OPERATOR || it === T.PIPE || it === T.RPAREN }
                else -> {}
            }
            return false
        }
    }

    companion object {
        private const val MAX_DEPTH = 200
        private const val MAX_AHEAD = 60

        /** They may stand in front of `fn`, `struct` or `service`. */
        private val MARKS = setOf("linear", "shareable", "extern", "copy")
        val MEMBER_WORDS = setOf("fn", "pub", "priv", "const")
        private val ITEM_WORDS = MARKS + setOf("trait", "service", "layer", "bundle", "type", "impl", "prop")

        private val PAIRS: Map<IElementType?, IElementType> =
            mapOf(T.LBRACE to T.RBRACE, T.LPAREN to T.RPAREN, T.LBRACKET to T.RBRACKET, T.HOLE_OPEN to T.HOLE_CLOSE)
        private val OPENERS: Set<IElementType?> = PAIRS.keys + T.STRING_START
        private val CLOSER_TEXT: Map<IElementType, String> = mapOf(T.RBRACE to "}", T.RPAREN to ")", T.RBRACKET to "]", T.HOLE_CLOSE to "}")
        private val CLOSERS: Set<IElementType?> = CLOSER_TEXT.keys
    }
}
