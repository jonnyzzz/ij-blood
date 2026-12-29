package com.jonnyzzz.blood.features

import com.intellij.codeInsight.template.Template
import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.TemplateContextType
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.ConstantNode
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplateProvider
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Expression
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.tool.CodeFixes

/** Where the live templates of `liveTemplates/Blood.xml` can be used. */
abstract class TemplateContext internal constructor(name: String, private val sort: Sort) : TemplateContextType(name) {
    override fun isInContext(context: TemplateActionContext): Boolean {
        val file = context.file as? BloodFile ?: return false
        val leaf = file.findElementAt(context.startOffset) ?: return false
        if (leaf.elementType !== BloodTokens.IDENTIFIER && leaf.elementType !== BloodTokens.KEYWORD) return false
        val spot = Spot.at(leaf)
        return spot.sort == sort && (sort != Sort.CODE || spot.part == Part.STATEMENT)
    }

    class Code : TemplateContext("Blood code", Sort.CODE)
    class Declaration : TemplateContext("Blood declaration", Sort.DECLARATION)
}

/** `list.for` and the like, which put the code in front of the dot into something. */
class PostfixTemplates : PostfixTemplateProvider {
    override fun getTemplates(): Set<PostfixTemplate> = setOf(LetTemplate(), MatchTemplate(), IfTemplate(), ForTemplate(), TryTemplate(), ReturnTemplate(), NotTemplate())
    override fun isTerminalSymbol(character: Char): Boolean = character == '.'
    override fun preExpand(file: PsiFile, editor: Editor) {}
    override fun afterExpand(file: PsiFile, editor: Editor) {}
    override fun preCheck(copy: PsiFile, editor: Editor, offset: Int): PsiFile = copy
}

/** @param isStatement whether it only fits where the expression is a statement of its own */
abstract class BloodTemplate(name: String, example: String, private val isStatement: Boolean) : PostfixTemplate("blood.$name", name, example, null) {
    override fun isApplicable(context: PsiElement, copy: Document, offset: Int): Boolean = expression(context, offset) != null

    /** The expression that ends at [offset]: all of it, or the last operand if the template takes no more. */
    private fun expression(context: PsiElement, offset: Int): Expression? {
        val file = context.containingFile as? BloodFile ?: return null
        val leaf = file.findElementAt(offset - 1) ?: return null
        val all = Expressions.around(file, leaf.textRange).filter { it.range.endOffset == offset }
        return if (isStatement) all.lastOrNull()?.takeIf { Expressions.isStart(it.first) && Spot.at(PsiTreeUtil.firstChild(it.first)).sort == Sort.CODE }
        else all.lastOrNull { CodeFixes.operand(file, it.range.startOffset)?.range == it.range }
    }

    override fun expand(context: PsiElement, editor: Editor) {
        val found = expression(context, editor.caretModel.offset) ?: return
        val text = found.text
        val template = TemplateManager.getInstance(context.project).createTemplate("", "")
        template.fill(text, found)
        editor.document.deleteString(found.range.startOffset, found.range.endOffset)
        TemplateManager.getInstance(context.project).startTemplate(editor, template)
    }

    protected abstract fun Template.fill(text: String, expression: Expression)

    protected fun Template.block() {
        addTextSegment(" {\n    ")
        addEndVariable()
        addTextSegment("\n}")
        setToIndent(true)
    }
}

class LetTemplate : BloodTemplate("let", "let name = expr", true) {
    override fun Template.fill(text: String, expression: Expression) {
        addTextSegment("let ")
        addVariable("NAME", ConstantNode("name"), true)
        addTextSegment(" = $text")
        addEndVariable()
    }
}

class MatchTemplate : BloodTemplate("match", "match expr { .. }", true) {
    override fun Template.fill(text: String, expression: Expression) {
        val arms = Types.of(expression.last)?.let { CodeFixes.variants(it, expression.first.containingFile) }.orEmpty().take(CodeFixes.MAX_NAMES).map(CodeFixes::arm)
        addTextSegment("match $text")
        if (arms.isEmpty()) return block()
        addTextSegment(" {\n    ${arms[0].dropLast(1)}")
        addEndVariable()
        addTextSegment("}," + arms.drop(1).joinToString("") { "\n    $it," } + "\n}")
        setToIndent(true)
    }
}

class IfTemplate : BloodTemplate("if", "if expr { .. }", true) {
    override fun Template.fill(text: String, expression: Expression) { addTextSegment("if $text"); block() }
}

class ForTemplate : BloodTemplate("for", "for item in expr { .. }", true) {
    override fun Template.fill(text: String, expression: Expression) {
        addTextSegment("for ")
        addVariable("ITEM", ConstantNode("item"), true)
        addTextSegment(" in $text")
        block()
    }
}

class ReturnTemplate : BloodTemplate("return", "return expr", true) {
    override fun Template.fill(text: String, expression: Expression) { addTextSegment("return $text"); addEndVariable() }
}

class TryTemplate : BloodTemplate("try", "try expr", false) {
    override fun Template.fill(text: String, expression: Expression) { addTextSegment("try $text"); addEndVariable() }
}

class NotTemplate : BloodTemplate("not", "!expr", false) {
    override fun Template.fill(text: String, expression: Expression) { addTextSegment("!$text"); addEndVariable() }
}
