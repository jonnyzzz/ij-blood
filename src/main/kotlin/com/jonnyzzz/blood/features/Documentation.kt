package com.jonnyzzz.blood.features

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.openapi.editor.richcopy.HtmlSyntaxInfoUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodLanguage
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Members
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Place
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.next

/** Shows a declaration without its body, and the comment above it. */
class SourceDocumentation : AbstractDocumentationProvider() {
    override fun getQuickNavigateInfo(element: PsiElement?, originalElement: PsiElement?): String? =
        (element as? NamedElement)?.let { StringUtil.escapeXmlEntities(signature(it)) }

    override fun getDocumentationElementForLookupItem(manager: PsiManager, item: Any?, element: PsiElement?): PsiElement? = (item as? Place)?.element(manager) ?: item as? NamedElement

    override fun generateDoc(element: PsiElement?, originalElement: PsiElement?): String? {
        if (element !is NamedElement) return null
        return buildString {
            append(DocumentationMarkup.DEFINITION_START)
            HtmlSyntaxInfoUtil.appendHighlightedByLexerAndEncodedAsHtmlCodeSnippet(this, element.project, BloodLanguage, signature(element), 1f)
            append(DocumentationMarkup.DEFINITION_END)
            val comment = comment(element)
            if (comment.isNotBlank()) append(DocumentationMarkup.CONTENT_START).append(html(comment)).append(DocumentationMarkup.CONTENT_END)
            if (!element.kind.isLocal) {
                append(DocumentationMarkup.SECTIONS_START).append(DocumentationMarkup.SECTION_HEADER_START).append("Declared in")
                append(DocumentationMarkup.SECTION_SEPARATOR)
                append(StringUtil.escapeXmlEntities(listOf(element.container, element.containingFile.name).filter { it.isNotEmpty() }.joinToString(", ")))
                append(DocumentationMarkup.SECTION_END).append(DocumentationMarkup.SECTIONS_END)
            }
        }
    }

    companion object {
        private const val MAX_SIGNATURE = 2000
        private val BODIES = setOf(Kind.FUNCTION, Kind.TEST, Kind.TRAIT, Kind.SERVICE, Kind.LAYER)

        /** The declaration without its body. */
        fun signature(element: NamedElement): String {
            if (element.kind == Kind.BINDING) return variable(element)
            var start: PsiElement? = element.firstChild
            while (start is PsiComment || start is PsiWhiteSpace || start.elementType === BloodElements.ATTRIBUTE) start = start?.nextSibling
            val end = if (element.kind in BODIES) BloodScope.body(element)?.takeIf { it === element.lastChild } else null
            val from = (start ?: element).textRange.startOffset
            val to = minOf(end?.textRange?.startOffset ?: element.textRange.endOffset, from + MAX_SIGNATURE + 1)
            val text = element.containingFile.viewProvider.contents.subSequence(from, maxOf(from, to)).toString().trimEnd()
            return StringUtil.shortenTextWithEllipsis(text, MAX_SIGNATURE, 0)
        }

        /** `x: u8`, with the type that is written or else the one that its value has. */
        private fun variable(element: NamedElement): String {
            val pattern = generateSequence(element.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it.elementType === BloodElements.PATTERN }
            val isWhole = pattern?.children?.singleOrNull() === element
            val written = pattern?.let(::next)?.takeIf { isWhole && it.elementType === BloodTokens.COLON }?.let(::next)?.let(Members::typeText)
            val type = written ?: Types.ofNamed(element)?.name?.takeIf { it[0].isLetter() }
            return listOfNotNull(element.name, type).joinToString(": ")
        }

        fun comment(element: NamedElement): String {
            val lines = ArrayDeque<String>()
            fun isDoc(part: PsiElement?) = part is PsiComment
            generateSequence(element.firstChild) { it.nextSibling }.takeWhile { it is PsiComment || it is PsiWhiteSpace || it.elementType === BloodElements.ATTRIBUTE }
                .filter(::isDoc).forEach { lines.add(strip(it.text)) }
            var before = element.prevSibling
            while (before is PsiComment || before is PsiWhiteSpace && before.text.count { it == '\n' } < 2) {
                if (before is PsiComment) {
                    // A comment at the end of a line is about that line
                    val previous = before.prevSibling
                    if (previous != null && !(previous is PsiWhiteSpace && '\n' in previous.text)) break
                    lines.addFirst(strip(before.text))
                }
                before = before.prevSibling
            }
            return lines.joinToString("\n").trim()
        }

        private fun strip(comment: String) = comment.trimStart('/').removePrefix(" ").trimEnd()

        /** Paragraphs, lists, code and links to other declarations, which is all that the comments of Blood's library use. */
        internal fun html(comment: String): String = buildString {
            for ((index, part) in comment.split("```").withIndex()) {
                if (index % 2 == 1) {
                    append("<pre><code>").append(StringUtil.escapeXmlEntities(part.substringAfter('\n', part).trimEnd())).append("</code></pre>")
                    continue
                }
                for (paragraph in part.split(PARAGRAPH)) if (paragraph.isNotBlank()) {
                    val text = StringUtil.escapeXmlEntities(paragraph.trim()).replace(LINK, "<code>$1</code>").replace(CODE, "<code>$1</code>")
                    append("<p>").append(text.replace(Regex("\n\\s*- "), "<br>- ")).append("</p>")
                }
            }
        }

        private val PARAGRAPH = Regex("\n\\s*\n")
        private val CODE = Regex("`([^`]+)`")
        private val LINK = Regex("\\[\\[([^\\]]+)]]")
    }
}
