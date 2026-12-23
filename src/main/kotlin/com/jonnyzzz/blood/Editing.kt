package com.jonnyzzz.blood

import com.intellij.application.options.IndentOptionsEditor
import com.intellij.codeInsight.editorActions.SimpleTokenSetQuoteHandler
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterBetweenBracesDelegate
import com.intellij.lang.ASTNode
import com.intellij.lang.BracePair
import com.intellij.lang.Commenter
import com.intellij.lang.Language
import com.intellij.lang.PairedBraceMatcher
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.psi.codeStyle.LanguageCodeStyleSettingsProvider
import com.intellij.psi.codeStyle.lineIndent.LineIndentProvider
import com.intellij.psi.tree.IElementType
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

/** A string is several tokens, so its quotes say themselves which end they are. */
class QuoteHandler : SimpleTokenSetQuoteHandler(BloodTokens.STRING, BloodTokens.STRING_START, BloodTokens.STRING_END, BloodTokens.ESCAPE) {
    override fun isOpeningQuote(iterator: HighlighterIterator, offset: Int): Boolean =
        iterator.tokenType === BloodTokens.STRING_START && offset == iterator.start || iterator.tokenType === BloodTokens.STRING && isQuoteAt(iterator, offset, iterator.start)

    override fun isClosingQuote(iterator: HighlighterIterator, offset: Int): Boolean =
        iterator.tokenType === BloodTokens.STRING_END && offset == iterator.end - 1 || iterator.tokenType === BloodTokens.STRING && offset > iterator.start + 1 && isQuoteAt(iterator, offset, iterator.end - 1)

    private fun isQuoteAt(iterator: HighlighterIterator, offset: Int, expected: Int) = offset == expected && iterator.document.charsSequence.getOrNull(offset) == '"'

    override fun hasNonClosedLiteral(editor: Editor, iterator: HighlighterIterator, offset: Int): Boolean {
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
    override fun charTyped(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (char != '{' || file !is BloodFile) return Result.CONTINUE
        val offset = editor.caretModel.offset
        val text = editor.document.charsSequence
        if (offset < 2 || text[offset - 2] != '$' || text.getOrNull(offset) == '}') return Result.CONTINUE
        val token = editor.highlighter.createIterator(offset - 1)
        if (!token.atEnd() && token.tokenType === BloodTokens.HOLE_OPEN) editor.document.insertString(offset, "}")
        return Result.CONTINUE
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

/** The indent of a new line, from the line above. It reads only text, since code is mostly broken while it is typed. */
class SourceIndents : LineIndentProvider {
    override fun isSuitableFor(language: Language?): Boolean = language === BloodLanguage

    override fun getLineIndent(project: Project, editor: Editor, language: Language?, offset: Int): String? {
        val text = editor.document.immutableCharSequence
        var end = minOf(offset, text.length)
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return ""

        val start = text.lastIndexOf('\n', end - 1) + 1
        val line = text.subSequence(start, end)
        val indent = line.takeWhile { it == ' ' || it == '\t' }.toString()
        val next = text.subSequence(minOf(offset, text.length), text.length).firstOrNull { it != ' ' && it != '\t' }
        val code = withoutComment(line)
        val opens = code.lastOrNull().let { it != null && it in "{([" } || code.endsWith("=>") && isClosure(code)
        return if (opens && (next == null || next !in "})]")) indent + INDENT else indent
    }

    /** `list.each { x =>`, whose code starts on the next line. */
    private fun isClosure(code: String): Boolean {
        val open = code.lastIndexOf('{')
        return open >= 0 && code.indexOf('}', open) < 0
    }

    private fun withoutComment(line: CharSequence): String {
        val lexer = BloodLexer()
        lexer.start(line)
        while (lexer.tokenType != null && lexer.tokenType !in BloodTokens.COMMENTS) lexer.advance()
        return line.subSequence(0, lexer.tokenStart).trim().toString()
    }

    private companion object {
        const val INDENT = "    "
    }
}
