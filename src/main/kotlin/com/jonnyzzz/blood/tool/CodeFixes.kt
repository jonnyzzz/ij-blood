package com.jonnyzzz.blood.tool

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.features.Signatures
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.BloodType
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Expression
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Members
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.literalOwner
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/** Adds text to the code. [plan] says what goes where for an error at an offset, in the order of the file, and is asked again before each use. */
class CodeFix(private val title: String, private val offset: () -> Int?, private val plan: (PsiFile, Int) -> List<Piece>?) : IntentionAction {
    /** @property caret where in the [text] to go on typing, or `null` */
    class Piece(val at: Int, val text: String, val caret: Int? = null)

    override fun getText(): String = title
    override fun getFamilyName(): String = "Mend an error of the Blood compiler"
    override fun startInWriteAction(): Boolean = true
    private fun pieces(file: PsiFile?): List<Piece>? = offset()?.takeIf { it < (file ?: return null).textLength }?.let { plan(file!!, it) }?.takeIf { it.isNotEmpty() }
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = pieces(file) != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val pieces = pieces(file) ?: return
        val document = file!!.viewProvider.document ?: return
        for (piece in pieces.asReversed()) document.insertString(piece.at, piece.text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
        val index = pieces.indexOfFirst { it.caret != null }
        if (index >= 0 && editor != null && !IntentionPreviewUtils.isIntentionPreviewActive()) editor.caretModel.moveToOffset(pieces.take(index).sumOf { it.text.length } + pieces[index].at + pieces[index].caret!!)
    }
}

/** What mends common errors, from the text of the compiler. Each fix is for only that error. */
internal object CodeFixes {
    private val NO_ARM = Regex("non_exhaustive_match: no arm matches (`\\w+`(?:, `\\w+`)*); .*")
    private val FIELD = Regex("missing_struct_field: (\\w+)")
    private val CONVERT = Regex("type_mismatch: .*: convert it with `(\\.\\w+\\(\\))`")
    private val READ = Regex("moved_read_param: .*?read parameter `(\\w+)`.*")
    private val CONVENTION = Regex("convention_mismatch: .* takes argument \\d+ by `move`.*")
    private val QUOTED = Regex("`([\\w.#]+)`")
    internal const val MAX_NAMES = 30

    fun of(message: String, offset: () -> Int?): List<IntentionAction> {
        NO_ARM.matchEntire(message)?.let { found ->
            val names = quoted(found.groupValues[1])
            return listOf(CodeFix(if (names.size == 1) "Add an arm for '${names[0]}'" else "Add the ${names.size} missing arms", offset) { file, at -> arms(file, at, names.take(MAX_NAMES)) })
        }
        FIELD.matchEntire(message)?.let { found -> return listOf(CodeFix("Add the field '${found.groupValues[1]}'", offset) { file, at -> field(file, at, found.groupValues[1]) }) }
        CONVERT.matchEntire(message)?.let { found -> return listOf(CodeFix("Convert with '${found.groupValues[1]}'", offset) { file, at -> behind(file, at, found.groupValues[1]) }) }
        val clone = CodeFix("Add '.clone()'", offset) { file, at -> behind(file, at, ".clone()") }
        READ.matchEntire(message)?.let { found -> return listOf(clone, CodeFix("Take '${found.groupValues[1]}' by 'move'", offset) { file, at -> parameter(file, at, found.groupValues[1]) }) }
        if (CONVENTION.matches(message)) return listOf(CodeFix("Add 'move'", offset) { file, at -> operand(file, at)?.let { listOf(CodeFix.Piece(it.range.startOffset, "move ")) } }, clone)
        val raised = AddEffect.raised(message) ?: return emptyList()
        return listOf(CodeFix("Handle with 'try' and 'catch'", offset) { file, at -> handled(file, at, raised.first, raised.second) })
    }

    private fun quoted(text: String): List<String> = QUOTED.findAll(text).map { it.groupValues[1] }.toList()

    /** All of `a.b(c)?.d` from its `a` at [offset] on, without operators behind it. */
    internal fun operand(file: PsiFile, offset: Int): Expression? {
        val leaf = file.findElementAt(offset)?.takeIf { it.elementType !== BloodTokens.KEYWORD || it.text == "self" } ?: return null
        return Expressions.around(file, leaf.textRange).firstOrNull { it.range.startOffset == offset && !goesOn(it.last) }
    }

    private fun goesOn(last: PsiElement): Boolean {
        val behind = next(last)
        return when (behind.elementType) {
            BloodTokens.DOT, BloodTokens.QUESTION -> true
            BloodTokens.LT -> Expressions.typesEnd(behind!!) != null
            BloodElements.BLOCK -> if (behind!!.firstChild.elementType === BloodTokens.LBRACE) literalOwner(behind) != null else behind.prevSibling === last
            else -> false
        }
    }

    private fun behind(file: PsiFile, offset: Int, text: String): List<CodeFix.Piece>? = operand(file, offset)?.let { listOf(CodeFix.Piece(it.range.endOffset, text)) }

    /** Puts `move` in front of the parameter with this [name]. */
    private fun parameter(file: PsiFile, offset: Int, name: String): List<CodeFix.Piece>? {
        val function = generateSequence(file.findElementAt(offset)) { it.parent }.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION } ?: return null
        val parameters = function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS } ?: return null
        val parameter = PsiTreeUtil.findChildrenOfType(parameters, NamedElement::class.java).firstOrNull { it.name?.let(::plainName) == name }?.nameIdentifier ?: return null
        if (PsiTreeUtil.prevVisibleLeaf(parameter)?.text.let { it == "move" || it == "mut" }) return null
        return listOf(CodeFix.Piece(parameter.textRange.startOffset, "move "))
    }

    /** `.Some { value } => {}` for each of the [names]. An empty block is code too, so the rest of the file stays as it is. */
    private fun arms(file: PsiFile, offset: Int, names: List<String>): List<CodeFix.Piece>? {
        val word = file.findElementAt(offset)?.takeIf { it.text == "match" } ?: return null
        val block = generateSequence(word) { it.nextSibling }.firstOrNull { it.elementType === BloodElements.BLOCK && it.children.firstOrNull().elementType === BloodElements.ARM } ?: return null
        val arms = block.children.filter { it.elementType === BloodElements.ARM }
        val pattern = arms[0].children.firstOrNull { it.elementType === BloodElements.PATTERN }
        val variants = pattern?.let { Types.matched(it) }?.let { variants(it, file) }.orEmpty().associateBy { it.name }
        val added = names.map { name -> if (name == "true" || name == "false") "$name => {}" else variants[name]?.let(::arm) ?: ".$name { .. } => {}" }
        val last = arms.last()
        val comma = next(last)?.takeIf { it.elementType === BloodTokens.COMMA }
        val space = file.viewProvider.contents.subSequence(back(last)!!.textRange.endOffset, last.textRange.startOffset).toString()
        val isInLines = '\n' in space
        val between = if (isInLines) "\n" + space.substringAfterLast('\n') else " "
        val start = (if (comma == null) "," else "") + between
        val text = start + added.joinToString(",$between") + if (isInLines) "," else ""
        return listOf(CodeFix.Piece((comma ?: last).textRange.endOffset, text, start.length + added[0].length - 1))
    }

    fun variants(type: BloodType, file: PsiFile): List<NamedElement> =
        Types.declarations(type).flatMap { DeclarationIndex.members(it.path, file.project) }.filter { it.declaration.kind == Kind.VARIANT }.mapNotNull { it.element(file.manager) }

    fun arm(variant: NamedElement): String =
        ".${variant.name}${BloodScope.fields(variant).mapNotNull { it.name }.let { if (it.isEmpty()) "" else it.joinToString(", ", " { ", " }") }} => {}"

    private fun field(file: PsiFile, offset: Int, name: String): List<CodeFix.Piece>? {
        val leaf = file.findElementAt(offset) ?: return null
        val block = generateSequence(leaf.parent) { next(it) }.take(MAX_NAMES).firstOrNull { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LBRACE } ?: return null
        val owner = literalOwner(block) ?: return null
        val field = targets(owner).flatMap(BloodScope::fields).firstOrNull { plainName(it.name.orEmpty()) == name } ?: return null
        val value = value(Members.typeOf(field).orEmpty())
        val end = block.lastChild.takeIf { it.elementType === BloodTokens.RBRACE } ?: return null
        val last = back(end)!!
        val isFirst = last === block.firstChild
        val line = block.children.firstOrNull()?.let { file.viewProvider.contents.subSequence(block.firstChild.textRange.endOffset, it.textRange.startOffset).toString() }.orEmpty()
        val isInLines = '\n' in line
        val start = (if (isFirst || last.elementType === BloodTokens.COMMA) "" else ",") + (if (isInLines) "\n" + line.substringAfterLast('\n') else " ") + "$name: "
        val rest = if (isInLines) "," else if (last.nextSibling === end) " " else ""
        return listOf(CodeFix.Piece(last.textRange.endOffset, start + value + rest, start.length))
    }

    /** A value for a start. `()` parses, and the compiler says then which type it wants. */
    private fun value(type: String): String = when {
        type.matches(Regex("[ui]\\d+")) -> "0"
        type.matches(Regex("f\\d+")) -> "0.0"
        type == "bool" -> "false"
        type == "str" -> "\"\""
        type.startsWith("Option<") || type.startsWith("std.Option<") -> ".None"
        type.startsWith("Vec<") || type.startsWith("std.Vec<") -> "Vec.new()"
        else -> "()"
    }

    /** `try { f()? } catch { Bad { .. } => {} }` around the whole expression. [callee] has no `?` yet. */
    private fun handled(file: PsiFile, offset: Int, callee: String?, errors: List<String>): List<CodeFix.Piece>? {
        val whole = operand(file, offset) ?: return null
        val question = if (callee == null) null else AddEffect.unpassed(file, offset, callee) ?: return null
        val arms = errors.flatMap { path ->
            val type = DeclarationIndex.at(path, file.project).firstNotNullOfOrNull { it.element(file.manager)?.takeIf { found -> found.kind.isType } } ?: return@flatMap listOf("_")
            val name = Signatures.shortest(type, whole.first)
            when (type.kind) {
                Kind.STRUCT -> listOf("$name { .. }")
                Kind.ENUM -> DeclarationIndex.members(type.path, file.project).filter { it.declaration.kind == Kind.VARIANT }.map { place ->
                    "$name.${place.declaration.name}" + if (place.element(file.manager)?.let(BloodScope::fields).isNullOrEmpty()) "" else " { .. }"
                }
                else -> listOf("_")
            }
        }.distinct().let { all -> if (all.isEmpty() || all.size > MAX_NAMES || "_" in all) listOf("_") else all }
        val behind = " } catch { ${arms[0]} => {"
        val ends = listOfNotNull(question?.takeIf { it < whole.range.endOffset }?.let { CodeFix.Piece(it, "?") })
        val rest = (if (question == whole.range.endOffset) "?" else "") + behind
        return listOf(CodeFix.Piece(whole.range.startOffset, "try { ")) + ends + CodeFix.Piece(whole.range.endOffset, rest + arms.drop(1).joinToString("") { "}, $it => {" } + "} }", rest.length)
    }
}
