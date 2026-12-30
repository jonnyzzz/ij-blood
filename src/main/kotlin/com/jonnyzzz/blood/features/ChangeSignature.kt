package com.jonnyzzz.blood.features

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.changeSignature.ChangeSignatureHandler
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.table.JBTable
import com.intellij.usageView.BaseUsageViewDescriptor
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewDescriptor
import com.intellij.util.containers.MultiMap
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.ListTableModel
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.isShorthand
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets
import javax.swing.JComponent

private const val TITLE = "Change Signature"

/**
 * A parameter as it should be.
 *
 * @property old where it was before, or `null` for a new one
 * @property text as in the code: `mut a: u8 = 1`
 * @property value what the calls get for a new one
 */
internal data class NewParameter(val old: Int?, var text: String, var value: String = "")

/** Adds, removes, renames and moves parameters, in the declaration, in what implements it, and in the calls. */
class ChangeSignature : ChangeSignatureHandler {
    override fun getTargetNotFoundMessage(): String = "Put the caret on a function or a call"

    override fun findTargetMember(element: PsiElement): PsiElement? {
        called(element)?.let { return it }
        return generateSequence(element) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION && it.name != null }
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile, context: DataContext?) {
        PsiDocumentManager.getInstance(project).commitDocument(editor.document)
        change(project, editor, compute(project) { target(file, editor.caretModel.offset) })
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, context: DataContext?) =
        change(project, context?.let(CommonDataKeys.EDITOR::getData), elements.singleOrNull() as? NamedElement)

    private fun change(project: Project, editor: Editor?, function: NamedElement?) {
        fun refuse(problem: String) = CommonRefactoringUtil.showErrorHint(project, editor, problem, TITLE, null)
        if (function == null || function.kind != Kind.FUNCTION) return refuse(targetNotFoundMessage)
        val (declared, problem) = compute(project) { declared(function) }
        if (declared == null) return refuse(problem.orEmpty())
        if (!CommonRefactoringUtil.checkReadOnlyStatus(project, declared)) return
        val parameters = compute(project) { Types.parameters(declared).mapIndexed { index, parameter -> NewParameter(index, parameter.source) } }
        val dialog = Dialog(project, declared, parameters)
        if (dialog.showAndGet() && dialog.parameters != parameters) ChangeSignatureProcessor(project, declared, dialog.parameters).run()
    }

    private fun <T> compute(project: Project, action: () -> T): T =
        ProgressManager.getInstance().runProcessWithProgressSynchronously(ThrowableComputable<T, RuntimeException> { runReadActionBlocking(action) }, TITLE, true, project)

    private class Dialog(private val project: Project, private val function: NamedElement, before: List<NewParameter>) : DialogWrapper(project) {
        private val model = ListTableModel<NewParameter>(
            arrayOf(
                object : Column("Parameter", { it.text }, { row, text -> row.text = text }) {},
                object : Column("Value in calls", { it.value }, { row, text -> row.value = text }) {
                    override fun isCellEditable(row: NewParameter): Boolean = row.old == null
                },
            ),
            before.map { it.copy() },
        )
        private val table = JBTable(model).apply {
            putClientProperty("terminateEditOnFocusLost", true)
            emptyText.text = "No parameters"
        }
        val parameters: List<NewParameter> get() = model.items.map { it.copy(text = it.text.trim(), value = it.value.trim()) }

        init {
            title = "$TITLE of ${function.name}"
            init()
        }

        override fun createCenterPanel(): JComponent = ToolbarDecorator.createDecorator(table).setAddAction {
            table.stopEditing()
            model.addRow(NewParameter(null, ""))
            table.editCellAt(model.rowCount - 1, 0)
            table.editorComponent?.requestFocusInWindow()
        }.createPanel().apply { preferredSize = JBUI.size(560, 220) }

        override fun getPreferredFocusedComponent(): JComponent = table

        override fun doValidate(): ValidationInfo? = problem(project, parameters)?.let { ValidationInfo(it, table) }

        override fun doOKAction() {
            table.stopEditing()
            if (doValidate() == null) super.doOKAction() else initValidation()
        }

        private fun JBTable.stopEditing() {
            if (isEditing) cellEditor.stopCellEditing()
        }

        private open class Column(name: String, private val get: (NewParameter) -> String, private val set: (NewParameter, String) -> Unit) : ColumnInfo<NewParameter, String>(name) {
            override fun valueOf(row: NewParameter): String = get(row)
            override fun setValue(row: NewParameter, value: String) = set(row, value)
            override fun isCellEditable(row: NewParameter): Boolean = true
        }
    }

    internal companion object {
        private fun called(element: PsiElement): NamedElement? = (element.parent as? ReferenceElement ?: element as? ReferenceElement)?.let(::targets)?.firstOrNull { it.kind == Kind.FUNCTION }

        /** The function that is called at [offset], also right behind its name, or else the one around it. */
        fun target(file: PsiFile, offset: Int): NamedElement? {
            val places = listOf(offset, offset - 1).filter { it >= 0 }.mapNotNull(file::findElementAt)
            return places.firstNotNullOfOrNull(::called) ?: places.firstNotNullOfOrNull(ChangeSignature()::findTargetMember) as? NamedElement
        }

        /** The function whose signature decides, or why it can't change. */
        fun declared(function: NamedElement): Pair<NamedElement?, String?> {
            val declared = Implementations.declared(function).ifEmpty { listOf(function) }
            declared.firstOrNull { !Implementations.isInProject(it) }?.let { return null to "${it.path} isn't in this project" }
            val holder = Implementations.holder(function)
            if (holder != null && declared.singleOrNull() == function && Implementations.contracts(holder).any { targets(it).isEmpty() }) return null to "What declares ${function.name} wasn't found"
            val chosen = declared.first()
            if (function.children.none { it.elementType === BloodElements.PARAMETERS } || PsiTreeUtil.hasErrorElements(chosen)) return null to "The function isn't complete"
            return chosen to null
        }

        /** What is wrong with [parameters]. */
        fun problem(project: Project, parameters: List<NewParameter>): String? {
            val names = HashSet<String>()
            var optional: String? = null
            for (parameter in parameters) {
                val (parsed, _) = parse(project, parameter.text)
                if (parsed == null) return if (parameter.text.isBlank()) "Write a parameter as 'name: Type'" else "'${parameter.text}' isn't a parameter. Write it as 'name: Type'"
                val name = parsed.name?.name ?: return "'${parameter.text}' has no name"
                if (!names.add(name)) return "There are two parameters '$name'"
                // Only a closure can follow
                if (parsed.equals != null) optional = name
                else if (optional != null && parsed.type.elementType !== BloodTokens.PIPE) return "'$optional' has a default value, so '$name' has to have one too, or to stand before it"
                if (parameter.old == null) {
                    if (parameter.value.isEmpty() && parsed.equals == null) return "Write what the calls get for '$name'"
                    if (parameter.value.isNotEmpty() && !isValue(project, parameter.value)) return "'${parameter.value}' isn't one value"
                }
            }
            return null
        }

        /** The parameter in [text], with the function made for it, which has to stay while the parameter is used. */
        fun parse(project: Project, text: String): Pair<Types.Parameter?, PsiElement> {
            val file = PsiFileFactory.getInstance(project).createFileFromText("a.blood", BloodFileType, "fn f($text) {}")
            val function = PsiTreeUtil.findChildOfType(file, NamedElement::class.java) ?: return null to file
            val isRight = !PsiTreeUtil.hasErrorElements(file) && file.children.size == 1 && BloodScope.body(function)?.text == "{}" && PsiTreeUtil.findChildOfType(function, PsiComment::class.java) == null
            return Types.parameters(function).singleOrNull()?.takeIf { isRight && it.type != null && it.last.elementType !== BloodTokens.COLON && it.name != null } to file
        }

        private fun isValue(project: Project, text: String): Boolean {
            val file = PsiFileFactory.getInstance(project).createFileFromText("a.blood", BloodFileType, "fn f() { g($text) }")
            val brackets = PsiTreeUtil.findChildrenOfType(file, ReferenceElement::class.java).firstOrNull { it.text == "g" }?.let(Types::brackets) ?: return false
            return PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java) == null && brackets.text == "($text)" && Types.arguments(brackets).size == 1 && PsiTreeUtil.findChildOfType(file, PsiComment::class.java) == null
        }
    }
}

/** The IDE puts all usages into a set, and theirs would have the same hash in one file. */
private open class PlacedUsage(element: PsiElement) : UsageInfo(element) {
    private val start = element.textRange.startOffset
    override fun equals(other: Any?): Boolean = super.equals(other)
    override fun hashCode(): Int = start
}

/** A mention of a function: [isMethod] is for the `f` of `a.f(..)`. */
private class CallUsage(mention: ReferenceElement, val isMethod: Boolean) : PlacedUsage(mention)

/** A function with that signature. */
private class SignatureUsage(function: NamedElement) : PlacedUsage(function)

/** A mention of the parameter with the index [parameter] in [function]. */
private class ParameterUsage(mention: PsiElement, val function: NamedElement, val parameter: Int) : PlacedUsage(mention)

internal class ChangeSignatureProcessor(project: Project, private val function: NamedElement, private val parameters: List<NewParameter>) : BaseRefactoringProcessor(project) {
    private val before = Types.parameters(function)
    private val names = before.map { it.name?.name }
    private val parsed = parameters.map { ChangeSignature.parse(project, it.text) }

    /** By where the parameters were. */
    private val kept = parameters.withIndex().filter { it.value.old != null }.associate { it.value.old!! to it.index }

    private val conflicts = MultiMap<PsiElement, String>()

    override fun getCommandName(): String = TITLE
    override fun createUsageViewDescriptor(usages: Array<out UsageInfo>): UsageViewDescriptor = BaseUsageViewDescriptor(function)

    private fun nameOf(index: Int) = parsed[index].first?.name?.name

    override fun findUsages(): Array<UsageInfo> {
        conflicts.clear()
        val found = ArrayList<UsageInfo>()
        val family = Implementations.family(function)
        val seen = HashSet<PsiElement>()
        val containers = family.mapTo(HashSet()) { it.container }
        val others by lazy(LazyThreadSafetyMode.NONE) { BloodScope.owners(function.name.orEmpty(), true, function) - containers }
        for (member in family) {
            found.add(SignatureUsage(member))
            checkDeclaration(member, found)
            for (reference in ReferencesSearch.search(member).findAll()) {
                ProgressManager.checkCanceled()
                val mention = reference.element as? ReferenceElement ?: continue
                if (!seen.add(mention)) continue
                if (BloodScope.isGuess(mention)) others.minOrNull()?.let { conflicts.putValue(mention, "'${mention.text}' may also mean $it.${function.name}, and would be changed") }
                CallUsage(mention, Types.isMethod(mention)).let {
                    found.add(it)
                    checkCall(it)
                }
            }
        }
        return found.toTypedArray()
    }

    private fun checkDeclaration(member: NamedElement, found: MutableList<UsageInfo>) {
        val own = Types.parameters(member)
        if (own.size != before.size) return conflicts.putValue(member, "${member.path} has other parameters, and stays as it is")
        val brackets = member.children.first { it.elementType === BloodElements.PARAMETERS }
        checkComments(brackets, own.map { it.range })
        val taken by lazy(LazyThreadSafetyMode.NONE) { PsiTreeUtil.collectElements(member) { it.firstChild == null && it.elementType === BloodTokens.IDENTIFIER && back(it.parent).elementType !== BloodTokens.DOT }.mapTo(HashSet()) { plainName(it.text) } }
        parameters.forEachIndexed { index, parameter -> if (parameter.old == null && nameOf(index) in taken) conflicts.putValue(member, "${member.path} has the name ${nameOf(index)} already") }
        own.forEachIndexed { index, parameter ->
            val variable = parameter.name ?: return@forEachIndexed
            val now = kept[index]
            if (now != null && (nameOf(now) == names[index] || variable.name != names[index])) return@forEachIndexed
            if (now != null && nameOf(now) in taken && nameOf(now) !in names) conflicts.putValue(member, "${member.path} has the name ${nameOf(now)} already")
            for (reference in ReferencesSearch.search(variable, LocalSearchScope(member.containingFile)).findAll()) {
                if (now != null) found.add(ParameterUsage(reference.element, member, index))
                else if (function(reference.element) == member || !own.any { it.range.contains(reference.element.textRange) }) conflicts.putValue(reference.element, "${variable.name} is still used here")
            }
        }
    }

    private fun function(place: PsiElement) = generateSequence(place) { it.parent }.firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION }

    private fun checkComments(brackets: PsiElement, ranges: List<TextRange>) {
        if (generateSequence(brackets.firstChild) { it.nextSibling }.any { part -> part is PsiComment && ranges.none { it.contains(part.textRange) } || part.elementType === BloodElements.ATTRIBUTE }) conflicts.putValue(brackets, "A comment or an attribute between the parameters would be lost")
    }

    private fun checkCall(usage: CallUsage) {
        val mention = usage.element as ReferenceElement
        val brackets = Types.brackets(mention)
        val closure = closure(mention, brackets)
        if (brackets == null && closure == null) return conflicts.putValue(mention, "${mention.text} is used as a value here, and what gets it may expect the old parameters")
        val given = brackets?.let(Types::arguments).orEmpty()
        brackets?.let { checkComments(it, given) }
        val first = if (usage.isMethod) 1 else 0
        if (usage.isMethod && parameters.firstOrNull()?.old != 0) conflicts.putValue(mention, "The value in front of the dot is the first parameter, so this call stays as it is")
        if (given.size + first + (if (closure != null) 1 else 0) > before.size) return conflicts.putValue(mention, "This call has too many values, and stays as it is")
        if (closure != null && parameters.lastOrNull()?.old != given.size + first) conflicts.putValue(mention, "The closure behind the call belongs to a parameter that isn't the last one any more, so this call stays as it is")
        val text = mention.containingFile.viewProvider.contents
        given.forEachIndexed { index, range ->
            // Names and numbers do nothing
            if (index + first !in kept && brackets!!.children.any { range.contains(it.textRange) && it !is ReferenceElement && !isText(it) }) conflicts.putValue(mention, "'${range.subSequence(text)}' may do something, and would be removed")
        }
    }

    /** A text without `${f()}`, and without a tag in front, which is a call. */
    private fun isText(part: PsiElement) = part.elementType === BloodElements.STRING_LITERAL && part.prevSibling !is ReferenceElement && PsiTreeUtil.collectElements(part) { it.elementType === BloodTokens.HOLE_OPEN }.isEmpty()

    /** The `{ x => .. }` behind the call of [mention]. */
    private fun closure(mention: PsiElement, brackets: PsiElement?): PsiElement? =
        next(brackets ?: mention)?.takeIf { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LBRACE && Types.isClosure(it) && Types.callee(it) === mention }

    override fun preprocessUsages(usages: Ref<Array<UsageInfo>>): Boolean = showConflicts(conflicts, usages.get())

    // The new text. Calls may be in the values of other calls, so an edit asks for the text of what is in it.

    private class Edit(val range: TextRange, val text: (Editing) -> String)

    private class Editing(private val source: CharSequence, edits: List<Edit>) {
        private val edits = edits.sortedWith(compareBy({ it.range.startOffset }, { -it.range.endOffset }))

        /** Those that are in no other one. */
        fun outer(): List<Edit> {
            var end = 0
            return edits.filter { edit -> (edit.range.startOffset >= end).also { if (it) end = edit.range.endOffset } }
        }

        /** The text of [range] with the edits in it. */
        fun text(range: TextRange): String {
            val text = StringBuilder()
            var at = range.startOffset
            val first = edits.binarySearch { if (it.range.startOffset < at) -1 else 1 }.let { -it - 1 }
            for (index in first until edits.size) {
                val edit = edits[index]
                if (edit.range.startOffset >= range.endOffset) break
                if (edit.range.startOffset < at || edit.range.endOffset > range.endOffset) continue
                text.append(source, at, edit.range.startOffset).append(edit.text(this))
                at = edit.range.endOffset
            }
            return text.append(source, at, range.endOffset).toString()
        }
    }

    override fun performRefactoring(usages: Array<out UsageInfo>) {
        val edits = LinkedHashMap<PsiFile, MutableList<Edit>>()
        for (usage in usages) {
            val element = usage.element ?: continue
            val edit = when (usage) {
                is SignatureUsage -> declaration(element as NamedElement)
                is CallUsage -> call(element as ReferenceElement, usage.isMethod)
                is ParameterUsage -> {
                    val name = parsed[kept.getValue(usage.parameter)].first?.name?.nameIdentifier?.text.orEmpty()
                    // `$r#if` in a text would be the variable `r`
                    val sign = element.prevSibling?.takeIf { it.elementType === BloodTokens.HOLE_NAME && name.startsWith("r#") }
                    if (sign != null) Edit(sign.textRange.union(element.textRange)) { "\${$name}" }
                    else Edit(element.textRange) { if (element is ReferenceElement && isShorthand(element)) "${element.text}: $name" else name }
                }
                else -> null
            } ?: continue
            edits.getOrPut(element.containingFile) { ArrayList() }.add(edit)
        }
        val documents = PsiDocumentManager.getInstance(myProject)
        for ((file, all) in edits) {
            val document = file.viewProvider.document ?: continue
            val source = document.immutableCharSequence
            val editing = Editing(source, all)
            val whole = editing.outer().map { it.range to it.text(editing) }
            for ((range, text) in whole.sortedByDescending { it.first.startOffset }) if (!range.subSequence(source).contentEquals(text)) document.replaceString(range.startOffset, range.endOffset, text)
            documents.commitDocument(document)
        }
    }

    private fun declaration(member: NamedElement): Edit? {
        val own = Types.parameters(member)
        if (own.size != before.size) return null
        val brackets = member.children.first { it.elementType === BloodElements.PARAMETERS }
        // An `impl` and a layer can't repeat the default values
        val hasDefaults = member == function
        return Edit(brackets.textRange) { editing ->
            list(brackets, own.map { it.range }, parameters.mapIndexed { index, parameter ->
                val old = parameter.old
                if (old != null && parameter.text == before[old].source) editing.text(own[old].range) else {
                    val new = parsed[index].first!!
                    val isOther = old != null && own[old].name?.name != names[old]
                    val text = if (hasDefaults || new.equals == null) parameter.text else parameter.text.substring(0, new.equals.textRange.startOffset - new.range.startOffset).trimEnd()
                    val name = new.name!!.nameIdentifier!!.textRange.shiftLeft(new.range.startOffset)
                    if (isOther) name.replace(text, own[old].name!!.nameIdentifier!!.text) else text
                } to old
            })
        }
    }

    private fun call(mention: ReferenceElement, isMethod: Boolean): Edit? {
        val brackets = Types.brackets(mention)
        val closure = closure(mention, brackets)
        if (brackets == null && closure == null) return null
        val given = brackets?.let(Types::arguments).orEmpty()
        val first = if (isMethod) 1 else 0
        if (isMethod && parameters.firstOrNull()?.old != 0 || given.size + first + (if (closure != null) 1 else 0) > before.size) return null
        if (closure != null && parameters.lastOrNull()?.old != given.size + first) return null
        val range = brackets?.textRange ?: TextRange.from(mention.textRange.endOffset, 0)
        return Edit(range) { editing ->
            // What was left out stays so, unless something follows it now
            val values = parameters.withIndex().drop(first).let { if (closure != null) it.dropLast(1) else it }.map { (index, parameter) ->
                val old = parameter.old
                when {
                    old == null -> parameter.value.ifEmpty { null } to index
                    old - first < given.size -> editing.text(given[old - first]) to index
                    // What the calls relied on is gone
                    parsed[index].first!!.equals == null -> default(before[old]) to index
                    else -> null to index
                }
            }
            val last = if (closure != null) values.size else values.indexOfLast { it.first != null } + 1
            val items = values.take(last).map { (text, index) ->
                val new = parsed[index].first!!
                (text ?: new.equals?.let { TextRange(it.textRange.endOffset, new.range.endOffset).substring(it.containingFile.text).trim() } ?: before.getOrNull(parameters[index].old ?: -1)?.let(::default) ?: "") to parameters[index].old?.let { it - first }
            }
            if (brackets == null) items.joinToString(prefix = "(", postfix = ")") { it.first }.takeIf { items.isNotEmpty() }.orEmpty() else list(brackets, given, items)
        }
    }

    private fun default(parameter: Types.Parameter): String? =
        parameter.equals?.let { TextRange(it.textRange.endOffset, parameter.range.endOffset).substring(it.containingFile.text).trim() }

    /** The [items] in [brackets], each with where it was among [ranges]. What was between two of them stays if they still follow each other. */
    private fun list(brackets: PsiElement, ranges: List<TextRange>, items: List<Pair<String, Int?>>): String {
        if (items.isEmpty()) return "()"
        val source = brackets.containingFile.viewProvider.contents
        val whole = brackets.textRange
        val start = if (ranges.isEmpty()) "" else source.substring(whole.startOffset + 1, ranges.first().startOffset)
        val end = if (ranges.isEmpty()) "" else source.substring(ranges.last().endOffset, whole.endOffset - 1)
        val gap = if ('\n' in start) ",$start" else ", "
        val text = StringBuilder("(").append(start)
        items.forEachIndexed { index, (item, old) ->
            if (index > 0) {
                val before = items[index - 1].second
                text.append(if (old != null && before == old - 1 && old in ranges.indices) source.substring(ranges[before].endOffset, ranges[old].startOffset) else gap)
            }
            text.append(item)
        }
        return text.append(end).append(")").toString()
    }
}
