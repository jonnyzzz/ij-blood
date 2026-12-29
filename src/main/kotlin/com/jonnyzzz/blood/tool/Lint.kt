package com.jonnyzzz.blood.tool

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/**
 * What `blood lint` says about working code. [line] and [column] are as in a [Diagnostic], and 0 for a whole [definition] before Blood 0.0.26.
 *
 * @property code what it is about, which for a variable is the rest of its block
 */
data class Finding(val rule: String, val isAdvice: Boolean, val message: String, val suggestion: String, val definition: String, val path: String?, val line: Int, val column: Int, val code: String) {
    /** The name that the message has first, such as the variable's. */
    private val name: String get() = message.substringAfter('`', "").substringBefore('`')

    /** The clause of the signature that it is about. */
    private val clause: String? get() = CLAUSES[rule]

    /** The name, the type or the expression that it is about. */
    fun range(file: BloodFile, document: Document): TextRange? {
        val offset = if (line > 0) offsetAt(document, line, column) else null
        val leaf = offset?.let(file::findElementAt)
        if (rule == UNUSED && leaf != null) {
            val let = generateSequence(leaf) { it.parent }.firstOrNull { it.elementType === BloodElements.LET }
            PsiTreeUtil.findChildrenOfType(let, NamedElement::class.java).firstOrNull { it.kind == Kind.BINDING && it.name == plainName(name) }?.nameIdentifier?.let { return it.textRange }
        }
        val declared = declaration(file, leaf)
        if (declared != null && (offset == null || clause != null || code.startsWith("pub ") || DECLARES.matches(code))) {
            return clause?.let { type(declared, it, unused()) }?.textRange ?: declared.nameIdentifier?.textRange
        }
        if (offset == null) return null
        if (code.isNotEmpty() && '\n' !in code && document.charsSequence.startsWith(code, offset)) return TextRange(offset, offset + code.length)
        return Diagnostic(message, "", line, column).range(document)
    }

    /** One service or error is named in the message, as in "`needs { std.sys.Stdio }` is never used". */
    private fun unused(): String = message.substringAfter('{', "").substringBefore('}').trim()

    private fun declaration(file: BloodFile, leaf: PsiElement?): NamedElement? {
        val around = leaf?.let { generateSequence(it) { part -> part.parent }.firstOrNull { part -> part is NamedElement && !part.kind.isLocal && part.kind != Kind.NAMESPACE } as? NamedElement }
        return around?.takeIf { it.path == definition } ?: PsiTreeUtil.findChildrenOfType(file, NamedElement::class.java).firstOrNull { !it.kind.isLocal && it.path == definition }
    }

    companion object {
        const val UNUSED = "unused_local"
        const val COPY = "unmarked_copy"
        val CLAUSES: Map<String, String> = mapOf("unused_needs" to "needs", "unused_fails" to "fails")
        private val DECLARES = Regex("(priv |linear )*(fn|struct|enum|const|trait|service|layer|type|test) .*", RegexOption.DOT_MATCHES_ALL)

        /** Reads the output of `blood lint --json`, or returns `null` if that found errors in the code and looked no further. */
        fun parse(output: String): List<Finding>? {
            val found = try {
                JsonParser.parseString(output).takeIf { it.isJsonObject }?.asJsonObject?.get("findings")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            } catch (_: JsonParseException) {
                return null
            }
            return found.mapNotNull { finding ->
                if (!finding.isJsonObject) return@mapNotNull null
                val all = finding.asJsonObject
                val span = all.get("span")?.takeIf { it.isJsonObject }?.asJsonObject
                Finding(
                    all.text("rule") ?: return@mapNotNull null, all.text("severity") != "warning", all.text("message") ?: return@mapNotNull null, all.text("suggestion").orEmpty(),
                    all.text("def_name").orEmpty(), span?.text("file"), span?.text("line")?.toIntOrNull() ?: 0, span?.text("col")?.toIntOrNull() ?: 0, span?.text("snippet").orEmpty(),
                )
            }
        }

        private fun JsonObject.text(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

        /** The mention of [name] in the [clause] of [function], which may be a shorter path. */
        fun type(function: NamedElement, clause: String, name: String): ReferenceElement? {
            val word = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.text == clause && next(it).elementType === BloodElements.BLOCK } ?: return null
            val whole = name.split('.').joinToString(".", transform = ::plainName)
            val last = whole.substringAfterLast('.')
            val all = next(word)!!.children.filterIsInstance<ReferenceElement>().filter { plainName(it.text) == last && next(it).elementType !== BloodTokens.DOT }
            // Of `a.E` and `b.E`, only one is meant
            val byPath = all.associateWith { BloodScope.pathTo(it).orEmpty().joinToString(".") { part -> plainName(part.text) } }
            return byPath.filterValues { it.isNotEmpty() && (whole == it || whole.endsWith(".$it")) }.maxByOrNull { it.value.length }?.key ?: all.singleOrNull()
        }
    }
}

/** Shows what `blood lint` found last. */
class LintWarnings : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is BloodFile || holder.isBatchMode) return
        for (warning in element.project.service<Checks>().warnings(element.virtualFile ?: return)) {
            val place = warning.place
            if (!place.isValid || place.startOffset == place.endOffset || place.endOffset > element.textLength) continue
            val finding = warning.finding
            val text = if (finding.suggestion.isEmpty()) finding.message else "${finding.message}: ${finding.suggestion}"
            val shown = holder.newAnnotation(if (finding.isAdvice) HighlightSeverity.WEAK_WARNING else HighlightSeverity.WARNING, "$text [${finding.rule}]").range(place.textRange)
            if (finding.rule == Finding.UNUSED || finding.rule in Finding.CLAUSES) shown.highlightType(ProblemHighlightType.LIKE_UNUSED_SYMBOL)
            LintFix.of(finding, element) { place.takeIf { it.isValid }?.textRange }?.let(shown::withFix)
            shown.create()
        }
    }
}

/** Does what `blood lint` suggests, where there is one way to do it. */
class LintFix private constructor(private val title: String, private val edits: (PsiFile) -> List<Pair<TextRange, String>>) : IntentionAction {
    override fun getText(): String = title
    override fun getFamilyName(): String = "Fix a warning of blood lint"
    override fun startInWriteAction(): Boolean = true
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file is BloodFile && edits(file).isNotEmpty()

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val document = file?.viewProvider?.document ?: return
        for ((range, text) in edits(file).sortedByDescending { it.first.startOffset }) document.replaceString(range.startOffset, range.endOffset, text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    companion object {
        fun of(finding: Finding, file: PsiFile, place: () -> TextRange?): LintFix? {
            val range = place() ?: return null
            val text = range.substring(file.text)
            val clause = Finding.CLAUSES[finding.rule]
            val fix = when {
                finding.rule == Finding.UNUSED -> LintFix("Rename to '_$text'") { now -> variable(now, place())?.let { listOf(TextRange.from(it.textRange.startOffset, 0) to "_") }.orEmpty() }
                finding.rule == Finding.COPY -> LintFix("Add '@derive(Copy)'") { now -> derive(now, place()) }
                clause != null -> LintFix("Remove '$text' from '$clause'") { now -> without(now, place(), clause) }
                text.endsWith(CLONE) -> LintFix("Remove '$CLONE'") { now -> place()?.takeIf { it.substring(now.text).endsWith(CLONE) }?.let { listOf(TextRange(it.endOffset - CLONE.length, it.endOffset) to "") }.orEmpty() }
                finding.rule == "needless_get_cloned" && GET in text -> LintFix("Replace 'get_cloned' with 'get_view'") { now ->
                    // With two of them, it isn't clear which one is meant
                    place()?.let { it to it.substring(now.text) }?.takeIf { (_, code) -> code.split(GET).size == 2 }?.let { (at, code) -> listOf(TextRange.from(at.startOffset + code.indexOf(GET), GET.length) to ".get_view(") }.orEmpty()
                }
                else -> null
            }
            return fix?.takeIf { it.edits(file).isNotEmpty() }
        }

        private const val CLONE = ".clone()"
        private const val GET = ".get_cloned("

        /** Not the `x` of `let P { x } = p`, which is a field too. */
        private fun variable(file: PsiFile, place: TextRange?): PsiElement? {
            val variable = generateSequence(file.findElementAt(place?.startOffset ?: return null)) { it.parent }.firstOrNull { it is NamedElement } as? NamedElement ?: return null
            val owner = generateSequence(variable.parent) { it.parent }.firstOrNull { it.elementType !== BloodElements.PATTERN }
            // It may be used by now, and `blood lint` says nothing new while there are errors
            val around = generateSequence(variable.parent) { it.parent }.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION || it.parent is BloodFile } ?: return null
            if (PsiTreeUtil.findChildrenOfType(around, ReferenceElement::class.java).any { plainName(it.text) == variable.name && variable in targets(it) }) return null
            return variable.nameIdentifier?.takeIf { variable.kind == Kind.BINDING && owner.elementType === BloodElements.LET && !it.text.startsWith("_") && !it.text.startsWith("`") }
        }

        private fun derive(file: PsiFile, place: TextRange?): List<Pair<TextRange, String>> {
            val type = generateSequence(file.findElementAt(place?.startOffset ?: return emptyList())) { it.parent }.firstOrNull { it is NamedElement } as? NamedElement ?: return emptyList()
            if (!type.kind.isType) return emptyList()
            val existing = type.attribute("derive")
            if (existing == null) {
                val start = generateSequence(type.firstChild) { it.nextSibling }.firstOrNull { it !is PsiWhiteSpace && it !is PsiComment } ?: return emptyList()
                val indent = file.text.substring(0, start.textRange.startOffset).substringAfterLast('\n').takeWhile { it.isWhitespace() }
                return listOf(TextRange.from(start.textRange.startOffset, 0) to "@derive(Copy)\n$indent")
            }
            val end = existing.textRange.endOffset - 1
            return if (file.text.getOrNull(end) == ')' && !Regex("\\bCopy\\b").containsMatchIn(existing.text)) listOf(TextRange.from(end, 0) to ", Copy") else emptyList()
        }

        /** Without the service or error at [place], and without the clause if nothing else is in it. */
        private fun without(file: PsiFile, place: TextRange?, clause: String): List<Pair<TextRange, String>> {
            val name = file.findElementAt(place?.startOffset ?: return emptyList())?.parent as? ReferenceElement ?: return emptyList()
            val block = name.parent.takeIf { it.elementType === BloodElements.BLOCK } ?: return emptyList()
            val word = back(block)?.takeIf { it.text == clause } ?: return emptyList()
            val parts = generateSequence(next(block.firstChild)) { next(it) }.takeWhile { it !== block.lastChild }.toList()
            val at = parts.indexOf(name)
            val from = (at downTo 0).firstOrNull { it == 0 || parts[it - 1].elementType === BloodTokens.COMMA } ?: return emptyList()
            val to = (at until parts.size).first { it == parts.size - 1 || parts[it + 1].elementType === BloodTokens.COMMA }
            val hasMore = to + 2 < parts.size
            if (from == 0 && !hasMore) return listOf(TextRange(word.textRange.startOffset, next(block)?.textRange?.startOffset ?: block.textRange.endOffset) to "")
            return listOf((if (hasMore) TextRange(parts[from].textRange.startOffset, parts[to + 2].textRange.startOffset) else TextRange(parts[from - 2].textRange.endOffset, parts[to].textRange.endOffset)) to "")
        }
    }
}
