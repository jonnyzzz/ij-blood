// QuoteHandler and SourceIndents are in part adapted from https://github.com/mhartington/idea-blood
// Copyright (c) 2026 Mike Hartington, under the MIT License: see NOTICE.md
package com.jonnyzzz.blood

import com.intellij.application.options.IndentOptionsEditor
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.editorActions.SimpleTokenSetQuoteHandler
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterBetweenBracesDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate.Result
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegateAdapter
import com.intellij.lang.ASTNode
import com.intellij.lang.BracePair
import com.intellij.lang.Commenter
import com.intellij.lang.Language
import com.intellij.lang.PairedBraceMatcher
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.TokenType
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.psi.codeStyle.LanguageCodeStyleSettingsProvider
import com.intellij.psi.codeStyle.lineIndent.LineIndentProvider
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.elementType

class BloodCommenter : Commenter {
    override fun getLineCommentPrefix(): String = "//"
    override fun getBlockCommentPrefix(): String? = null
    override fun getBlockCommentSuffix(): String? = null
    override fun getCommentedBlockCommentPrefix(): String? = null
    override fun getCommentedBlockCommentSuffix(): String? = null
}

/** There is no formatter, so these are the indents, and where comments of whole lines go. */
class BloodCodeStyle : LanguageCodeStyleSettingsProvider() {
    override fun getLanguage(): Language = BloodLanguage
    override fun getCodeSample(settingsType: SettingsType): String = "fn main() {\n    print(\"hi\")\n}\n"
    override fun getIndentOptionsEditor(): IndentOptionsEditor = IndentOptionsEditor()

    override fun customizeDefaults(common: CommonCodeStyleSettings, indents: CommonCodeStyleSettings.IndentOptions) {
        common.LINE_COMMENT_AT_FIRST_COLUMN = false
        common.LINE_COMMENT_ADD_SPACE = true
        indents.INDENT_SIZE = 4
        indents.CONTINUATION_INDENT_SIZE = 4
    }
}

class BracketMatcher : PairedBraceMatcher {
    override fun getPairs(): Array<BracePair> = PAIRS
    override fun isPairedBracesAllowedBeforeType(leftBrace: IElementType, contextType: IElementType?): Boolean = true
    override fun getCodeConstructStart(file: PsiFile?, openingBraceOffset: Int): Int = openingBraceOffset

    private companion object {
        val PAIRS = arrayOf(
            BracePair(BloodTokens.LBRACE, BloodTokens.RBRACE, true),
            BracePair(BloodTokens.LPAREN, BloodTokens.RPAREN, false),
            BracePair(BloodTokens.LBRACKET, BloodTokens.RBRACKET, false),
            BracePair(BloodTokens.HOLE_OPEN, BloodTokens.HOLE_CLOSE, false),
        )
    }
}

/** Enter between `[` and `]` gives a line of its own to what comes, as between the other brackets. */
class EnterInBrackets : EnterBetweenBracesDelegate() {
    override fun isBracePair(left: Char, right: Char): Boolean = super.isBracePair(left, right) || left == '[' && right == ']'
}

/** Enter continues a `///` comment, and a `//` comment that it splits. */
class EnterInComment : EnterHandlerDelegateAdapter() {
    override fun preprocessEnter(file: PsiFile, editor: Editor, caretOffset: Ref<Int>, caretAdvance: Ref<Int>, dataContext: DataContext, originalHandler: EditorActionHandler?): Result {
        val offset = caretOffset.get()
        if (file !is BloodFile || offset == 0) return Result.Continue
        val token = editor.highlighter.createIterator(offset - 1)
        if (token.atEnd() || token.tokenType !in BloodTokens.COMMENTS) return Result.Continue
        val text = editor.document.immutableCharSequence
        val sign = text.subSequence(token.start, token.end).takeWhile { it == '/' }
        val rest = text.subSequence(offset, maxOf(offset, token.end))
        // More slashes are a line that divides code
        if (offset < token.start + sign.length || sign.length > 3 || sign.length == 2 && rest.isBlank()) return Result.Continue
        editor.document.replaceString(offset, offset + rest.takeWhile { it == ' ' || it == '\t' }.length, "$sign ")
        caretAdvance.set(sign.length + 1)
        return Result.Continue
    }
}

/** Closes `"`, `b"`, `c"`, `r"` and `'`. A string with holes is several tokens, so its quotes say themselves which end they are. */
class QuoteHandler : SimpleTokenSetQuoteHandler(BloodTokens.STRING, BloodTokens.STRING_START, BloodTokens.STRING_END, BloodTokens.ESCAPE, BloodTokens.CHAR) {
    override fun isOpeningQuote(iterator: HighlighterIterator, offset: Int): Boolean = when (iterator.tokenType) {
        BloodTokens.STRING_START -> offset == iterator.start
        BloodTokens.STRING -> isPrefixed(iterator) && offset == iterator.start + 1
        BloodTokens.CHAR, TokenType.BAD_CHARACTER -> offset == iterator.start && charAt(iterator, offset) == '\''
        else -> false
    }

    override fun isClosingQuote(iterator: HighlighterIterator, offset: Int): Boolean = when (iterator.tokenType) {
        BloodTokens.STRING_END -> offset == iterator.end - 1
        BloodTokens.STRING -> isPrefixed(iterator) && offset > iterator.start + 1 && offset == iterator.end - 1 && charAt(iterator, offset) == '"'
        BloodTokens.CHAR -> offset == iterator.end - 1
        else -> false
    }

    /** Text in a string is such a token too, but follows a quote, an escape or a hole. */
    private fun isPrefixed(iterator: HighlighterIterator): Boolean =
        charAt(iterator, iterator.start).let { it == 'b' || it == 'c' || it == 'r' } && charAt(iterator, iterator.start + 1) == '"' && charAt(iterator, iterator.start - 1) != '"'

    private fun charAt(iterator: HighlighterIterator, offset: Int) = iterator.document.charsSequence.getOrNull(offset)

    override fun hasNonClosedLiteral(editor: Editor, iterator: HighlighterIterator, offset: Int): Boolean {
        if (iterator.tokenType !== BloodTokens.STRING_START) {
            // An open one takes the text up to the next quote, and looks closed. So this goes by what follows
            val next = editor.document.charsSequence.getOrNull(offset + 1) ?: return true
            return next.isWhitespace() || next in ")]},;:."
        }
        val lineEnd = editor.document.getLineEndOffset(editor.document.getLineNumber(offset))
        var steps = 0
        try {
            while (!iterator.atEnd() && iterator.start < lineEnd) {
                if (iterator.tokenType === BloodTokens.STRING_END) return false
                iterator.advance()
                steps++
            }
            return true
        } finally {
            repeat(steps) { iterator.retreat() }
        }
    }
}

/** Closes the `${` of a string. */
class HoleTyping : TypedHandlerDelegate() {
    /** Shows the services or errors in new braces behind `needs` or `fails`. */
    override fun checkAutoPopup(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (char != '{' && char != ' ' || file !is BloodFile) return Result.CONTINUE
        val offset = editor.caretModel.offset
        val before = editor.document.charsSequence.subSequence(maxOf(0, offset - 20), offset).toString()
        if (EFFECT.containsMatchIn(if (char == '{') "$before{" else before)) AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
        return Result.CONTINUE
    }

    override fun charTyped(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (char != '{' || file !is BloodFile) return Result.CONTINUE
        val offset = editor.caretModel.offset
        val text = editor.document.charsSequence
        if (offset < 2 || text[offset - 2] != '$' || text.getOrNull(offset) == '}') return Result.CONTINUE
        val token = editor.highlighter.createIterator(offset - 1)
        if (!token.atEnd() && token.tokenType === BloodTokens.HOLE_OPEN) editor.document.insertString(offset, "}")
        return Result.CONTINUE
    }

    private companion object {
        val EFFECT = Regex("\\b(needs|fails)\\s*\\{$")
    }
}

/** Folds each bracket and each documentation comment of several lines. */
class BracketFoldingBuilder : FoldingBuilderEx(), DumbAware {
    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
        val regions = mutableListOf<FoldingDescriptor>()
        for (element in SyntaxTraverser.psiTraverser(root)) {
            val range = when {
                element.elementType in FOLDED -> element.textRange
                element is PsiComment && startsComments(element) -> TextRange(element.textRange.startOffset, lastComment(element).textRange.endOffset)
                else -> continue
            }
            if (range.endOffset > document.textLength || document.getLineNumber(range.startOffset) == document.getLineNumber(range.endOffset)) continue
            regions.add(FoldingDescriptor(element.node, range))
        }
        return regions.toTypedArray()
    }

    private fun startsComments(comment: PsiElement): Boolean {
        val gap = comment.prevSibling ?: return true
        return !(gap is PsiWhiteSpace && gap.text.count { it == '\n' } == 1 && gap.prevSibling.let { it is PsiComment && startsLine(it) }) && startsLine(comment)
    }

    private fun startsLine(comment: PsiElement) = comment.prevSibling.let { it == null || it is PsiWhiteSpace && '\n' in it.text }

    private fun lastComment(first: PsiElement): PsiElement {
        var last = first
        while (true) {
            val gap = last.nextSibling as? PsiWhiteSpace ?: return last
            if (gap.text.count { it == '\n' } != 1) return last
            last = gap.nextSibling as? PsiComment ?: return last
        }
    }

    override fun getPlaceholderText(node: ASTNode): String =
        if (node.psi is PsiComment) node.text.takeWhile { it == '/' } + "..." else "${node.firstChildNode?.text.orEmpty()}...${node.lastChildNode?.text?.takeIf { it.length <= 3 }.orEmpty()}"

    override fun isCollapsedByDefault(node: ASTNode): Boolean = false

    private companion object {
        val FOLDED = setOf(BloodElements.BLOCK, BloodElements.PARAMETERS, BloodElements.STRING_LITERAL)
    }
}

/** The indent of a new line, from the brackets of the line above. It reads only tokens, since code is mostly broken while it is typed. */
class SourceIndents : LineIndentProvider {
    override fun isSuitableFor(language: Language?): Boolean = language === BloodLanguage

    override fun getLineIndent(project: Project, editor: Editor, language: Language?, offset: Int): String? {
        val document = editor.document
        val text = document.immutableCharSequence
        var end = minOf(offset, text.length)
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return ""

        fun lineStart(position: Int) = document.getLineStartOffset(document.getLineNumber(position))
        fun indent(start: Int) = text.subSequence(start, text.length).takeWhile { it == ' ' || it == '\t' }.toString()

        val next = text.subSequence(minOf(offset, text.length), text.length).firstOrNull { it != ' ' && it != '\t' }
        // The line to go by. If it closes a bracket, then that is the one that opened it
        var line = lineStart(end - 1)
        var depth = 0
        var isOpen = false
        val token = editor.highlighter.createIterator(end - 1)
        var steps = 0
        while (!token.atEnd() && (depth > 0 || token.end > line) && steps++ < MAX_STEPS) {
            when (token.tokenType) {
                in CLOSING -> depth++
                // As the `{` of `b: u8) {`, whose line isn't the one that `fn` starts
                in OPENING -> if (depth == 0) isOpen = true else if (--depth == 0 && token.start < line) line = lineStart(token.start)
            }
            token.retreat()
        }
        val indent = indent(if (depth == 0) line else lineStart(end - 1))
        return if (isOpen && (next == null || next !in "})]")) indent + INDENT else indent
    }

    private companion object {
        const val INDENT = "    "
        const val MAX_STEPS = 100_000
        val OPENING = TokenSet.create(BloodTokens.LBRACE, BloodTokens.LPAREN, BloodTokens.LBRACKET, BloodTokens.HOLE_OPEN)
        val CLOSING = TokenSet.create(BloodTokens.RBRACE, BloodTokens.RPAREN, BloodTokens.RBRACKET, BloodTokens.HOLE_CLOSE)
    }
}
