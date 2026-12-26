package com.jonnyzzz.blood.features

import com.intellij.codeInsight.template.Template
import com.intellij.codeInsight.template.TemplateBuilderImpl
import com.intellij.codeInsight.template.TemplateEditingAdapter
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.ConstantNode
import com.intellij.codeInsight.template.impl.TextExpression
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.refactoring.IntroduceTargetChooser
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.introduce.IntroduceTarget
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.Expression
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.LetPlace
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

private const val TITLE = "Introduce Variable"

/** Nobody reads a longer list, and every prefix of a sum is one of them. */
private const val MAX_SHOWN = 30

/** Puts an expression into a `let` in front of its statement. The compiler infers the type, so none is written. */
class IntroduceVariable : RefactoringActionHandler {
    override fun invoke(project: Project, elements: Array<out PsiElement>, context: DataContext?) {}

    override fun invoke(project: Project, editor: Editor, file: PsiFile, context: DataContext?) {
        if (file !is BloodFile || !CommonRefactoringUtil.checkReadOnlyStatus(project, file)) return
        PsiDocumentManager.getInstance(project).commitDocument(editor.document)
        val selection = editor.selectionModel
        fun refuse(problem: String) = CommonRefactoringUtil.showErrorHint(project, editor, problem, TITLE, null)
        if (InjectedLanguageManager.getInstance(project).isInjectedFragment(file)) return refuse("There can be no variable here")
        if (selection.hasSelection()) {
            val range = trimmed(editor.document.immutableCharSequence, selection.selectionStart, selection.selectionEnd)
            val expression = compute(project) { Expressions.around(file, range).firstOrNull { it.range == range } } ?: return refuse("Select a whole expression")
            introduce(project, editor, file, expression, ::refuse)
            return
        }
        val offset = editor.caretModel.offset
        val (possible, problem) = compute(project) {
            // The caret may be behind the last character
            val around = listOf(offset, offset - 1).filter { it >= 0 }.map { Expressions.around(file, TextRange(it, it)) }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val possible = around.asSequence().filter { it.problem == null && Expressions.place(it).first != null }.take(MAX_SHOWN).toList()
            possible to if (possible.isNotEmpty()) null else around.take(MAX_SHOWN).firstNotNullOfOrNull { it.takeIf { it.problem == null }?.let(Expressions::place)?.second } ?: around.firstOrNull()?.problem
        }
        val stamp = editor.document.modificationStamp
        when (possible.size) {
            0 -> refuse(problem ?: "There is no expression at the caret")
            1 -> introduce(project, editor, file, possible.single(), ::refuse)
            else -> IntroduceTargetChooser.showIntroduceTargetChooser(editor, possible.map(::Target), {
                // The places are those of the text that was there before
                if (editor.document.modificationStamp == stamp) introduce(project, editor, file, it.expression, ::refuse)
            }, "Expressions", 0)
        }
    }

    /** The types may be in files that aren't loaded yet, so this can be cancelled. */
    private fun <T> compute(project: Project, action: () -> T): T =
        ProgressManager.getInstance().runProcessWithProgressSynchronously(ThrowableComputable<T, RuntimeException> { runReadActionBlocking(action) }, TITLE, true, project)

    private class Target(val expression: Expression) : IntroduceTarget {
        override fun getTextRange(): TextRange = expression.range
        override fun getPlace(): PsiElement = expression.first
        override fun render(): String = expression.text.replace(Regex("\\s+"), " ").let { if (it.length > 80) it.take(40) + " ... " + it.takeLast(35) else it }
        override fun isValid(): Boolean = expression.first.isValid && expression.last.isValid
    }

    private fun trimmed(text: CharSequence, start: Int, end: Int): TextRange {
        var from = start
        var to = end
        while (from < to && text[from].isWhitespace()) from++
        while (to > from && text[to - 1].isWhitespace()) to--
        return TextRange(from, to)
    }

    private fun introduce(project: Project, editor: Editor, file: PsiFile, expression: Expression, refuse: (String) -> Unit) {
        expression.problem?.let { return refuse(it) }
        val (found, names) = compute(project) { Expressions.place(expression) to names(expression) }
        val (place, problem) = found
        if (place == null) return refuse(problem.orEmpty())
        if (editor.document.getRangeGuard(place.start.textRange.startOffset, place.end.textRange.endOffset) != null) return refuse("This code can't be changed")
        WriteCommandAction.runWriteCommandAction(project, TITLE, null, {
            val (declared, used) = insert(editor.document, expression, place, names.first())
            editor.selectionModel.removeSelection()
            askName(project, editor, file, declared, used, names)
        }, file)
    }

    /** Lets the user type another name in both places. */
    private fun askName(project: Project, editor: Editor, file: PsiFile, declared: Int, used: Int?, names: List<String>) {
        WriteCommandAction.runWriteCommandAction(project, TITLE, null, {
            PsiDocumentManager.getInstance(project).commitDocument(editor.document)
            editor.caretModel.moveToOffset(declared)
            editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
            val variable = PsiTreeUtil.getParentOfType(file.findElementAt(declared), NamedElement::class.java, false)?.nameIdentifier ?: return@runWriteCommandAction
            val builder = TemplateBuilderImpl(file)
            builder.replaceElement(variable, "name", if (names.size > 1) ConstantNode(names.first()).withLookupStrings(names) else TextExpression(names.first()), true)
            used?.let(file::findElementAt)?.let { builder.replaceElement(it, "usage", "name", false) }
            val template = builder.buildInlineTemplate()
            editor.caretModel.moveToOffset(file.textRange.startOffset)
            TemplateManager.getInstance(project).startTemplate(editor, template, object : TemplateEditingAdapter() {
                override fun templateFinished(template: Template, brokenOff: Boolean) = later()
                override fun templateCancelled(template: Template?) = later()

                // The IDE still changes the text at this moment
                private fun later() = ApplicationManager.getApplication().invokeLater({ checkName(project, editor, file, declared, used, names) }, project.disposed)
            })
        }, file)
    }

    /** Asks what to do about a name that something else has already. */
    private fun checkName(project: Project, editor: Editor, file: PsiFile, declared: Int, used: Int?, names: List<String>) {
        if (editor.isDisposed || !file.isValid) return
        PsiDocumentManager.getInstance(project).commitDocument(editor.document)
        val suggested = names.first()
        val text = editor.document.immutableCharSequence
        val name = nameAt(text, declared)
        // It may be undone already
        if (name == suggested || declared < 4 || declared > text.length || text.subSequence(declared - 4, declared).toString() != "let ") return
        val usedNow = used?.let { it + name.length - suggested.length }
        if (usedNow != null && (usedNow !in declared..text.length || nameAt(text, usedNow) != name)) return
        val problem = compute(project) { problem(file, declared, usedNow, name) } ?: return
        if (Messages.showYesNoDialog(project, "$problem.", TITLE, "Keep $name", "Use $suggested", Messages.getWarningIcon()) == Messages.YES) return
        WriteCommandAction.runWriteCommandAction(project, TITLE, null, {
            usedNow?.let { editor.document.replaceString(it, it + name.length, suggested) }
            editor.document.replaceString(declared, declared + name.length, suggested)
        }, file)
        askName(project, editor, file, declared, used, names)
    }

    companion object {
        private fun nameAt(text: CharSequence, offset: Int): String = if (offset > text.length) "" else
            text.subSequence(offset, text.length).takeWhile { it.isLetterOrDigit() || it == '_' || it == '#' }.toString()

        /** What is wrong with the [name] of the variable that is [declared] there, and [used] at one place. */
        internal fun problem(file: PsiFile, declared: Int, used: Int?, name: String): String? {
            val variable = PsiTreeUtil.getParentOfType(file.findElementAt(declared), NamedElement::class.java, false)
            if (variable == null || variable.kind != Kind.BINDING || variable.textRange != TextRange.from(declared, name.length)) return if (name.isEmpty()) "The variable has no name" else "'$name' can't be the name of a variable"
            val function = generateSequence<PsiElement>(variable) { it.parent }.first { it.parent is BloodFile }
            for (mention in PsiTreeUtil.findChildrenOfType(function, ReferenceElement::class.java)) {
                if (plainName(mention.text) != plainName(name) || back(mention).elementType === BloodTokens.DOT) continue
                val isMeant = targets(mention).any { it === variable }
                if (mention.textRange.startOffset == used) {
                    if (!isMeant) return "There is another '$name' where the variable is used"
                } else if (isMeant) return "'$name' is taken, and code below would mean the new variable"
            }
            return null
        }

        /** Changes the text. Returns where the variable is declared, and where it is used if that isn't the whole statement. */
        internal fun insert(document: Document, expression: Expression, place: LetPlace, name: String): Pair<Int, Int?> {
            val text = document.immutableCharSequence
            val range = expression.range
            val start = place.start.textRange.startOffset
            val end = place.end.textRange.endOffset
            val value = expression.text
            // Nobody needs the value of a statement in the middle of a block
            if (!place.arm && range.startOffset == start && range.endOffset == end && next(place.end).let { it != null && it.elementType !== BloodTokens.RBRACE && !(it.elementType === BloodTokens.SEMICOLON && next(it).elementType === BloodTokens.RBRACE) }) {
                document.insertString(start, "let $name = ")
                return start + 4 to null
            }
            val lineStart = document.getLineStartOffset(document.getLineNumber(start))
            val indent = text.subSequence(lineStart, start).takeWhile { it == ' ' || it == '\t' }.toString()
            val isOnOwnLine = lineStart + indent.length == start
            if (place.arm) {
                val inner = "$indent    "
                document.insertString(end, "\n$indent}")
                document.replaceString(range.startOffset, range.endOffset, name)
                val head = "{\n${inner}let "
                val middle = "$name = $value\n$inner"
                document.insertString(start, head + middle)
                return start + head.length to range.startOffset + head.length + middle.length
            }
            document.replaceString(range.startOffset, range.endOffset, name)
            val let = "let $name = $value" + if (isOnOwnLine) "\n$indent" else "; "
            document.insertString(start, let)
            return start + 4 to range.startOffset + let.length
        }

        /** Names that nothing in the function has yet, the best first. */
        internal fun names(expression: Expression): List<String> {
            val file = expression.first.containingFile
            val function = generateSequence(expression.first) { it.parent }.firstOrNull { it is NamedElement && !it.kind.isLocal || it.parent is BloodFile } ?: file
            val taken = PsiTreeUtil.collectElements(function) { it.firstChild == null && it.elementType === BloodTokens.IDENTIFIER && back(it.parent).elementType !== BloodTokens.DOT }.mapTo(HashSet()) { plainName(it.text) }
            val names = (listOfNotNull(said(expression)) + "value").distinct()
            return names.filter { it !in taken }.ifEmpty { names.map { name -> generateSequence(2) { it + 1 }.map { "$name$it" }.first { it !in taken } } }
        }

        private fun said(expression: Expression): String? {
            var last: PsiElement? = expression.last
            if (last.elementType === BloodTokens.QUESTION) last = back(last)
            if (expression.parts.any { it.first !== expression.first }) return null
            val mention = when (last.elementType) {
                BloodElements.BLOCK -> Types.callee(last!!) ?: back(last)?.takeIf { it.elementType === BloodElements.REFERENCE }
                BloodElements.REFERENCE -> last
                BloodElements.STRING_LITERAL -> return "text"
                else -> null
            } ?: return null
            val name = plainName(mention.text).replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase().replace(Regex("^(get|to|as|into|is|compute|make|new)_(?=[a-z])"), "")
            return name.takeIf { !it.startsWith("push") && !it.startsWith("write") && it.isNotEmpty() && it[0] in 'a'..'z' && it !in BloodWords.KEYWORDS && it !in BloodWords.PRIMITIVES && it !in GENERAL }
        }

        /** Names of functions that say nothing about what they return. */
        private val GENERAL = setOf("new", "get", "clone", "from", "unwrap", "move", "mut", "view", "is", "in", "as", "catch", "try", "fail", "assert", "defer")
    }
}
