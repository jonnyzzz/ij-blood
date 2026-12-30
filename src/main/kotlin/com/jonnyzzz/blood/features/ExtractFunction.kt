package com.jonnyzzz.blood.features

import com.intellij.codeInsight.template.TemplateBuilderImpl
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.TextExpression
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.BloodType
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

private val ASSIGNING = setOf("+=", "-=", "*=", "/=", "%=")
private const val TITLE = "Extract Function"

/** Moves the selected statements or expression into a function of their own, behind the one that they are in. */
class ExtractFunction : RefactoringActionHandler {
    override fun invoke(project: Project, elements: Array<out PsiElement>, context: DataContext?) {}

    override fun invoke(project: Project, editor: Editor, file: PsiFile, context: DataContext?) {
        if (file !is BloodFile || !CommonRefactoringUtil.checkReadOnlyStatus(project, file)) return
        PsiDocumentManager.getInstance(project).commitDocument(editor.document)
        fun refuse(problem: String) = CommonRefactoringUtil.showErrorHint(project, editor, problem, TITLE, null)
        val selection = editor.selectionModel
        if (!selection.hasSelection()) return refuse("Select the code for the new function")
        if (InjectedLanguageManager.getInstance(project).isInjectedFragment(file)) return refuse("There can be no function here")
        val range = TextRange(selection.selectionStart, selection.selectionEnd)
        val (extraction, problem) = ProgressManager.getInstance().runProcessWithProgressSynchronously(ThrowableComputable<Pair<Extraction?, String?>, RuntimeException> { runReadActionBlocking { Extraction.of(file, range) } }, TITLE, true, project)
        if (extraction == null) return refuse(problem.orEmpty())
        WriteCommandAction.runWriteCommandAction(project, TITLE, null, {
            val (called, declared) = extraction.apply(editor.document)
            selection.removeSelection()
            askName(project, editor, file, called, declared, extraction.name)
        }, file)
    }

    /** Lets the user type another name in both places. */
    private fun askName(project: Project, editor: Editor, file: PsiFile, called: Int, declared: Int, name: String) {
        PsiDocumentManager.getInstance(project).commitDocument(editor.document)
        val builder = TemplateBuilderImpl(file)
        builder.replaceElement(file.findElementAt(called) ?: return, "name", TextExpression(name), true)
        builder.replaceElement(file.findElementAt(declared) ?: return, "declared", "name", false)
        val template = builder.buildInlineTemplate()
        editor.caretModel.moveToOffset(called)
        editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
        editor.caretModel.moveToOffset(file.textRange.startOffset)
        TemplateManager.getInstance(project).startTemplate(editor, template)
    }
}

/**
 * What to change in the text.
 *
 * @property range the code that moves
 * @property head what is in front of the call, such as `let a = `
 * @property call the call without its name
 * @property attributes in front of the function
 * @property signature of the function without its name
 * @property body its code, already with the right indents
 * @property end where the function goes
 */
internal class Extraction(val name: String, val range: TextRange, private val head: String, private val call: String, private val attributes: String, private val signature: String, private val body: String, private val end: Int) {
    /** Returns where the name is in the call and in the declaration. */
    fun apply(document: Document, name: String = this.name): Pair<Int, Int> {
        document.insertString(end, "\n\n${attributes}fn $name$signature {\n$body\n}")
        document.replaceString(range.startOffset, range.endOffset, "$head$name$call")
        val moved = head.length + name.length + call.length - range.length
        return range.startOffset + head.length to end + moved + 2 + attributes.length + 3
    }

    companion object {
        /** The function for [selected], or why there can be none. */
        fun of(file: BloodFile, selected: TextRange): Pair<Extraction?, String?> = try {
            Extractor(file, selected).extract() to null
        } catch (e: Refusal) {
            null to e.message
        }
    }
}

private class Refusal(message: String) : RuntimeException(message, null, false, false)

private fun refuse(problem: String): Nothing = throw Refusal(problem)

private class Extractor(private val file: BloodFile, selected: TextRange) {
    private val text = file.viewProvider.contents
    private val range = trimmed(selected)
    private val first: PsiElement
    private val last: PsiElement

    /** Whether whole statements are selected, and not a part of one. */
    private val isStatements: Boolean

    init {
        if (range.isEmpty) refuse(SELECT)
        val statements = statements()
        if (statements != null) {
            first = statements.first
            last = statements.second
            isStatements = true
        } else {
            val expression = Expressions.around(file, range).firstOrNull { it.range == range } ?: refuse(SELECT)
            expression.problem?.let { refuse(it) }
            first = expression.first
            last = expression.last
            isStatements = false
        }
    }

    /** The function or test that the code is in. */
    private val owner: NamedElement = generateSequence(first) { it.parent }.takeWhile { it !is BloodFile }.filterIsInstance<NamedElement>().firstOrNull { !it.kind.isLocal }
        ?.takeIf { it.kind == Kind.FUNCTION || it.kind == Kind.TEST } ?: refuse("Only the code of a function or a test can be extracted")
    private val code: PsiElement = BloodScope.body(owner)?.takeIf { it.textRange.contains(range) && it.textRange != range } ?: refuse(SELECT)

    /** Whether nothing of the function follows, so that leaving the new function leaves this one too. */
    private val isEnd = isStatements && last.parent === code && owner.kind == Kind.FUNCTION && next(last).let { it == null || it.elementType === BloodTokens.RBRACE }

    private val mentions = PsiTreeUtil.findChildrenOfType(code, ReferenceElement::class.java).toList()
    private val inside = mentions.filter { range.contains(it.textRange) }

    private fun trimmed(selected: TextRange): TextRange {
        var from = selected.startOffset
        var to = minOf(selected.endOffset, text.length)
        while (from < to && text[from].isWhitespace()) from++
        while (to > from && (text[to - 1].isWhitespace() || text[to - 1] == ';')) to--
        return TextRange(from, to)
    }

    private fun statements(): Pair<PsiElement, PsiElement>? {
        fun child(offset: Int) = generateSequence(file.findElementAt(offset)) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it.parent.textRange.let { whole -> whole.contains(range) && whole != range } }
        val from = child(range.startOffset) ?: return null
        val to = child(range.endOffset - 1) ?: return null
        val block = from.parent
        if (to.parent !== block || from.textRange.startOffset != range.startOffset || to.textRange.endOffset != range.endOffset) return null
        if (block.elementType !== BloodElements.BLOCK || block.firstChild.elementType !== BloodTokens.LBRACE || from.elementType === BloodElements.ARM || Expressions.isLiteral(block) || from is NamedElement) return null
        if (!Expressions.isStart(from) || !next(to).let { it == null || it.elementType === BloodTokens.RBRACE || it.elementType === BloodTokens.SEMICOLON || Expressions.isStart(it) }) return null
        // The `x` of `{ x => .. }`
        if (generateSequence(from) { it.nextSibling }.takeWhile { it.prevSibling !== to }.any { it.elementType === BloodTokens.FAT_ARROW }) return null
        return from to to
    }

    fun extract(): Extraction {
        if (PsiTreeUtil.hasErrorElements(owner)) refuse("The code around isn't complete")
        checkPlace()
        checkLeaving()
        val given = given()
        val made = made()
        val value = if (isStatements) value() else let {
            checkBorrowed(first, last)
            type(sure(first, last) ?: refuse("The type of the selected code isn't known"), true)
        }
        if (made.isNotEmpty() && value != null) refuse("The code has a value, and variables that are used later")
        val results = made.map { variable -> 
            if (!isCopied(variable)) checkBorrowed(variable)
            typeOf(variable)
         }
        val result = value ?: when (results.size) {
            0 -> null
            1 -> results.single()
            else -> results.joinToString(prefix = "(", postfix = ")")
        }
        if (!isEnd && (results + listOfNotNull(value)).any(::isBorrowed)) refuse(BORROWED)
        if ((given.map { it.type } + listOfNotNull(result)).any(SELF::containsMatchIn)) refuse("'Self' means nothing outside of ${owner.container.substringAfterLast('.')}")
        val needs = needs()
        val fails = fails()
        val types = parametersOfOwner(given.map { it.type } + listOfNotNull(result))
        val names = types.takeIf { it.isNotEmpty() }?.let { all -> all.map { it.name }.joinToString(prefix = "<", postfix = ">") }.orEmpty()

        val signature = StringBuilder(if (types.isEmpty()) "" else typeParameters())
        given.joinTo(signature, prefix = "(", postfix = ")") { "${it.word}${it.name}: ${it.type}" }
        result?.let { signature.append(" -> $it") }
        needs?.let { signature.append(" needs $it") }
        fails?.let { signature.append(" fails $it") }
        val returned = when (made.size) {
            0 -> ""
            1 -> "\n    ${made.single().nameIdentifier!!.text}"
            else -> made.joinToString(prefix = "\n    (", postfix = ")") { it.nameIdentifier!!.text }
        }
        // Without it, the value that nobody uses would be the function's
        val unused = if (result == null && isStatements && isExpression(lastStatement()) && !isEnd && Types.ofCode(lastStatement(), last) != null) lastStatement() else null
        val head = when (made.size) {
            0 -> ""
            1 -> "let ${made.single().nameIdentifier!!.text} = "
            else -> made.joinToString(prefix = "let (", postfix = ") = ") { it.nameIdentifier!!.text }
        }
        val call = given.joinToString(prefix = "$names(", postfix = if (fails == null) ")" else ")?") { it.word + it.name }
        val top = generateSequence<PsiElement>(owner) { it.parent }.first { it.parent is BloodFile }
        // It decides what `+` does
        val attributes = owner.attribute("overflow")?.let { it.text + "\n" }.orEmpty()
        return Extraction(name(), range, head, call, attributes, signature.toString(), indented(unused) + returned, top.textRange.endOffset)
    }

    private fun checkPlace() {
        for (part in generateSequence(first) { it.parent }.takeWhile { it !== owner }) {
            val before = back(part)
            if (part.elementType === BloodElements.BLOCK && before != null && before.text in Expressions.NO_CODE && !(before.text == "provide" && isStatements)) refuse("This is no code that runs")
            // The type in `let a: [u8; 4] = b`
            if (part.parent.elementType === BloodElements.LET && generateSequence(before) { back(it) }.none { it.elementType === BloodTokens.EQ || it.elementType === BloodTokens.KEYWORD && it.text == "in" }) refuse(SELECT)
            if (part.elementType === BloodElements.PATTERN || part.elementType === BloodElements.ATTRIBUTE || part.elementType === BloodElements.PARAMETERS) refuse(SELECT)
        }
        val own = leaves().firstOrNull { it.elementType === BloodTokens.KEYWORD && (it.text == "Self" || it.text == "self") }
        if (own != null) refuse("'${own.text}' means nothing outside of ${owner.container.substringAfterLast('.')}")
    }

    private fun leaves(): Sequence<PsiElement> = generateSequence(file.findElementAt(range.startOffset)) { PsiTreeUtil.nextLeaf(it) }.takeWhile { it.textRange.startOffset < range.endOffset }

    /** Code that leaves the function or a loop would only leave the new function. */
    private fun checkLeaving() {
        for (leaf in leaves()) {
            if (leaf.elementType === BloodTokens.QUESTION && !isEnd && !isFailing(leaf)) refuse("A '?' in the code may leave the function")
            if (leaf.elementType !== BloodTokens.KEYWORD) continue
            when (leaf.text) {
                "return" -> if (!isEnd) refuse("The code may leave the function with 'return'")
                "defer", "errdefer" -> if (!isEnd) refuse("What is behind '${leaf.text}' has to run at the end of this block")
                "break", "continue" -> if (generateSequence(leaf) { it.parent }.takeWhile { it !== owner && range.contains(it.textRange) }.none { isLoop(it) }) refuse("The code may leave a loop around it with '${leaf.text}'")
            }
        }
    }

    /** The `for` of a loop is in an element of its own, with the pattern. */
    private fun isLoop(element: PsiElement?) = element.elementType === BloodElements.CONTROL && generateSequence(element!!.firstChild) { it.firstChild }.last().text in LOOPS


    // Variables

    /** A variable that the code gets. [word] is `mut ` for one that it changes, and `move ` for one that it takes. */
    private class Given(val name: String, val type: String, val word: String)

    private fun variable(mention: ReferenceElement): NamedElement? = if (back(mention).elementType === BloodTokens.DOT) null else targets(mention).firstOrNull { it.kind == Kind.BINDING }

    private fun given(): List<Given> {
        val found = LinkedHashMap<NamedElement, MutableList<ReferenceElement>>()
        for (mention in inside) variable(mention)?.takeIf { !range.contains(it.textRange) }?.let { found.getOrPut(it) { ArrayList() }.add(mention) }
        return found.map { (variable, all) ->
            if (!PsiTreeUtil.isAncestor(owner, variable, true)) refuse("'${variable.name}' belongs to the layer around the function")
            val type = typeOf(variable)
            val isChanged = all.any(::isChanged)
            val isUsedLater by lazy(LazyThreadSafetyMode.NONE) { isUsedLater(variable) }
            // What the function only borrows can't be taken from it
            val isTaken = !isCopied(variable) && isOwned(variable) && (all.any(::isTaken) || !isUsedLater && all.any { back(it)?.text == "match" } && leaves().any { it.text == "move" })
            // After `b = move a`, `a = []` fills it again
            if (isTaken && isUsedLater && !isChanged) refuse("A part of '${variable.name}' is taken here, and the rest is used later")
            Given(variable.nameIdentifier!!.text, type, if (isTaken && !isUsedLater) "move " else if (isChanged) "mut " else "")
        }
    }

    /** One with `mut` has to have a value at the end. */
    private fun isOwned(variable: NamedElement): Boolean {
        val parameters = declaration(variable)
        // `for a in b` only looks at the items, and `for a in move b` takes them
        if (parameters.firstChild?.text == "for") return generateSequence(parameters.firstChild) { it.nextSibling }.any { it.text == "in" && next(it)?.text == "move" }
        if (parameters.elementType !== BloodElements.PARAMETERS) return true
        return Types.parameters(parameters.parent).firstOrNull { it.name == variable }?.text?.startsWith("move ") != false
    }

    /** Also in the next round of a loop. */
    private fun isUsedLater(variable: NamedElement): Boolean =
        mentions.any { it.textRange.startOffset >= range.endOffset && variable(it) == variable } || generateSequence(first) { it.parent }.takeWhile { it !== owner }.any { isLoop(it) && it.textRange.contains(range) && !it.textRange.contains(variable.textRange) }

    /** The variables of the code that are used behind it. */
    private fun made(): List<NamedElement> {
        val made = LinkedHashSet<NamedElement>()
        for (mention in mentions) if (mention.textRange.startOffset >= range.endOffset) variable(mention)?.takeIf { range.contains(it.textRange) }?.let(made::add)
        return made.sortedBy { it.textRange.startOffset }
    }

    private fun isChanged(mention: ReferenceElement): Boolean {
        if (back(mention).let { it.elementType === BloodTokens.KEYWORD && it!!.text == "mut" }) return true
        if (Expressions.calls(mention).any { (callee) -> receiver(callee) == "mut" || receiver(callee) == "move" }) return true
        // `a.b[0].c = 1`
        val behind = path(mention)
        val sign = next(behind)
        return sign.elementType === BloodTokens.EQ || sign.elementType === BloodTokens.OPERATOR && sign!!.text.let { it.length > 1 && it.endsWith("=") && it !in COMPARING }
    }

    /** The end of the names and indexes behind [mention]. */
    private fun path(mention: PsiElement): PsiElement {
        var last = mention
        while (true) {
            val sign = next(last)
            last = if (sign.elementType === BloodTokens.DOT && next(sign) is ReferenceElement) next(sign)!! else if (sign.elementType === BloodElements.BLOCK && sign!!.firstChild.elementType === BloodTokens.LBRACKET && sign.prevSibling === last) sign else return last
        }
    }

    private fun receiver(callee: ReferenceElement): String? = targets(callee).firstNotNullOfOrNull { function -> Types.parameters(function).firstOrNull()?.text?.substringBefore(' ')?.takeIf { it == "mut" || it == "move" } }

    /** Whether the value of [mention] goes somewhere else, and isn't only read. */
    private fun isTaken(mention: ReferenceElement): Boolean {
        val before = back(mention)
        if (before.elementType === BloodTokens.KEYWORD && before!!.text == "move") return true
        if (before.elementType === BloodTokens.KEYWORD && before!!.text in setOf("mut", "match", "if", "while", "in", "view")) return false
        if (Expressions.calls(mention).any { (callee) -> receiver(callee) == "move" }) return true
        val last = path(mention)
        // `a.size` is copied, also if `a` can't be
        if (last !== mention && Types.ofCode(mention, last).let { it == null || isCopied(it) }) return false
        val sign = next(last)
        val parent = mention.parent
        // A slice of it
        if (parent.elementType === BloodElements.LET && before.elementType === BloodTokens.EQ && generateSequence(parent.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.COLON }?.let { isBorrowed(text.subSequence(next(it)!!.textRange.startOffset, before!!.textRange.startOffset).trim()) } == true) return false
        if (generateSequence(parent) { it.parent }.take(2).any { it.elementType === BloodElements.STRING_LITERAL } || before.elementType === BloodTokens.OPERATOR || sign.elementType === BloodTokens.OPERATOR || sign.elementType === BloodTokens.LT || sign.elementType === BloodTokens.GT || sign.elementType === BloodTokens.EQ) return false
        if (sign.elementType === BloodElements.BLOCK && sign!!.firstChild.elementType === BloodTokens.LPAREN || sign.elementType === BloodTokens.KEYWORD && (sign!!.text == "is" || !Expressions.isStart(sign))) return false
        if (parent.elementType === BloodElements.CONTROL) return false
        if (parent.elementType === BloodElements.BLOCK && parent.firstChild.elementType === BloodTokens.LPAREN) {
            val callee = Types.callee(parent) ?: return true
            val index = Types.arguments(parent).indexOfFirst { it.contains(mention.textRange) } + if (Types.isMethod(callee)) 1 else 0
            val called = targets(callee).filter { it.kind == Kind.FUNCTION }
            // `.Some(a)` keeps it
            return called.isEmpty() || called.any { Types.parameters(it).getOrNull(index)?.text?.startsWith("move ") == true }
        }
        if (parent.elementType === BloodElements.BLOCK && parent.firstChild.elementType === BloodTokens.LBRACKET && parent.prevSibling.let { it is ReferenceElement }) return false
        // A value in the middle of a block is nobody's
        if (isLoop(parent)) return false
        return !(parent.elementType === BloodElements.BLOCK && !Expressions.isLiteral(parent) && parent.firstChild.elementType === BloodTokens.LBRACE && Expressions.isStart(mention) && next(last).let { it != null && it.elementType !== BloodTokens.RBRACE })
    }

    // Types

    private fun typeOf(variable: NamedElement): String = written(variable) ?: type(Types.ofNamed(variable)?.takeIf { isSure(declaration(variable)) } ?: ofAssigned(variable) ?: refuse("The type of '${variable.name}' isn't known. Write it where the variable is declared"))

    /** After `let sum = 0`, a later `sum += a.price` says which number it is, since both sides have one type. */
    private fun ofAssigned(variable: NamedElement): BloodType? = mentions.asSequence().filter { variable(it) == variable }.mapNotNull { mention ->
        val sign = next(mention)
        if (sign.elementType !== BloodTokens.EQ && (sign.elementType !== BloodTokens.OPERATOR || sign!!.text !in ASSIGNING)) return@mapNotNull null
        val value = next(sign) ?: return@mapNotNull null
        val end = generateSequence(value) { next(it) }.takeWhile { it === value || !Expressions.isStart(it) && it.elementType !== BloodTokens.RBRACE && it.elementType !== BloodTokens.COMMA && it.text != ";" }.last()
        sure(value, end)?.takeIf { it.name != "str" && it.name in BloodWords.PRIMITIVES }
    }.firstOrNull()

    /** What declares [variable]: a `let`, a loop, an arm or the parameters. */
    private fun declaration(variable: PsiElement): PsiElement = generateSequence(variable.parent) { it.parent }.first { it.elementType !== BloodElements.PATTERN }

    private fun sure(first: PsiElement, last: PsiElement): BloodType? = Types.ofCode(first, last)?.takeIf { generateSequence(first) { it.nextSibling }.takeWhile { it.prevSibling !== last }.all { isSure(it) } }

    /** Whether no function in [code] was found only by its name, which is good enough to go there, and not for a signature. */
    private fun isSure(code: PsiElement, depth: Int = 0): Boolean = PsiTreeUtil.collectElements(code) { it is ReferenceElement }.all { mention ->
        !BloodScope.isGuess(mention as ReferenceElement) && isKnownVariant(mention) && (depth == MAX_VARIABLES || variable(mention)?.takeIf { written(it) == null && !PsiTreeUtil.isAncestor(code, it, false) }.let { it == null || isSure(declaration(it), depth + 1) })
    }

    /** Whether the code around tells whose `.Some` it is. */
    private fun isKnownVariant(mention: ReferenceElement): Boolean {
        val dot = back(mention)?.takeIf { it.elementType === BloodTokens.DOT && BloodScope.isLeading(it) } ?: return true
        return Types.expected(dot).any { BloodScope.member(it, plainName(mention.text), mention).isNotEmpty() }
    }

    /** The type behind the name, which means the same in the new function. */
    private fun written(variable: NamedElement): String? {
        val pattern = declaration(variable)
        if (pattern.elementType === BloodElements.PARAMETERS) {
            val parameter = Types.parameters(pattern.parent).firstOrNull { it.name == variable } ?: return null
            return parameter.type?.let { text.subSequence(it.textRange.startOffset, parameter.equals?.let(::back)?.textRange?.endOffset ?: parameter.range.endOffset).toString() }
        }
        if (pattern.elementType !== BloodElements.LET || PsiTreeUtil.findChildrenOfType(pattern, NamedElement::class.java).firstOrNull() != variable) return null
        val parts = generateSequence(pattern.firstChild) { it.nextSibling }.toList()
        val colon = parts.firstOrNull { it.elementType === BloodTokens.COLON } ?: return null
        val end = parts.firstOrNull { it.elementType === BloodTokens.EQ || it.elementType === BloodTokens.KEYWORD && it.text == "in" }?.let(::back) ?: pattern.lastChild
        // `let a: _ = 1`
        return text.subSequence(next(colon)!!.textRange.startOffset, end.textRange.endOffset).toString().takeIf { "_" !in it.split(Regex("\\W+")) }
    }

    private fun type(type: BloodType, isResult: Boolean = false, depth: Int = 0): String {
        fun unknown(): Nothing = refuse(if (isResult) "The type of the selected code isn't known" else "The type of a variable isn't known. Write it where the variable is declared")
        if (depth > MAX_DEPTH || type.name == BloodType.SLICE || type.name.isEmpty()) unknown()
        fun part(index: Int): String = type(type.argument(index) ?: unknown(), isResult, depth + 1)
        if (type.name == BloodType.TUPLE && type.arguments.isEmpty()) unknown()
        if (type.name == BloodType.TUPLE) return type.arguments.indices.joinToString(prefix = "(", postfix = ")") { part(it) }
        val declared = Types.declarations(type).firstOrNull()
        val name: String = when {
            declared == null -> type.name.takeIf { it in BloodWords.PRIMITIVES } ?: unknown()
            declared.kind == Kind.TYPE_PARAMETER -> if (declared.parent === owner) declared.name!! else unknown()
            else -> Signatures.shortest(declared, owner)
        }
        val count = maxOf(type.arguments.size, declared?.children?.count { it is NamedElement && it.kind == Kind.TYPE_PARAMETER } ?: if (type.isGeneric) 1 else 0)
        // The type of `.None` doesn't say of what
        if (count > 0 && !type.isGeneric) unknown()
        return if (count == 0) name else (0 until count).joinToString(prefix = "$name<", postfix = ">") { part(it) }
    }

    /** Whether a value of the type is copied, and never moved. */
    private fun isCopied(type: BloodType?, depth: Int = 0): Boolean = type != null && depth < MAX_DEPTH && when {
        type.name == BloodType.TUPLE -> type.arguments.indices.all { isCopied(type.argument(it), depth + 1) }
        type.name in BloodWords.PRIMITIVES -> type.name != BloodType.TEXT && type.name != "buf"
        else -> Types.declarations(type).let { all -> all.isNotEmpty() && all.all { declared -> declared.attribute("derive")?.text?.let { Regex("\\bCopy\\b").containsMatchIn(it) } == true || declared.path == "std.Option" } && type.arguments.indices.all { isCopied(type.argument(it), depth + 1) } }
    }

    private fun isCopied(variable: NamedElement) = isCopied(Types.ofNamed(variable))

    /** Whether the [type] is that of a view or a slice, and not of an array, as `[u8; 4]` is. */
    private fun isBorrowed(type: CharSequence) = type.startsWith("view ") || type.startsWith("[") && ';' !in type

    /** A part of something can't leave the function that only borrows it. */
    private fun checkBorrowed(first: PsiElement, last: PsiElement) {
        if (isCopied(Types.ofCode(first, last))) return
        val isPart = last is ReferenceElement && back(last).elementType === BloodTokens.DOT && targets(last).none { it.kind == Kind.VARIANT || it.kind == Kind.CONSTANT } || last.elementType === BloodElements.BLOCK && last.firstChild.elementType === BloodTokens.LBRACKET && last.prevSibling is ReferenceElement
        val call = if (last.elementType === BloodTokens.QUESTION) back(last) else last
        if (isPart || call.elementType === BloodElements.BLOCK && Types.callee(call!!)?.let(::targets).orEmpty().any(::lends)) refuse(BORROWED)
    }

    private fun lends(function: NamedElement) = Types.result(function)?.text == "view" || generateSequence(function.firstChild) { it.nextSibling }.takeWhile { it !== BloodScope.body(function) }.any { it.text == "from" }

    private fun checkBorrowed(variable: NamedElement) {
        val let = declaration(variable)
        // The variables of a loop or a match may be views of a part
        if (let.elementType !== BloodElements.LET || let.lastChild == null) refuse(BORROWED)
        if (written(variable)?.let(::isBorrowed) == true) refuse(BORROWED)
        checkBorrowed(next(generateSequence(let.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.EQ }) ?: refuse("'${variable.name}' has no value"), let.lastChild)
    }

    // The value

    private fun lastStatement(): PsiElement = generateSequence(last) { back(it) }.first { Expressions.isStart(it) }

    private fun isExpression(start: PsiElement): Boolean {
        if (start.elementType === BloodElements.LET || start.elementType === BloodTokens.KEYWORD && start.text in NO_VALUE || isLoop(start)) return false
        return generateSequence(start) { next(it) }.takeWhile { back(it) !== last }.none { it.elementType === BloodTokens.EQ || it.elementType === BloodTokens.OPERATOR && it.text.let { sign -> sign.length > 1 && sign.endsWith("=") && sign !in COMPARING } }
    }

    /** The type of the value of the last statement, or `null` if it has none or nobody uses it. */
    private fun value(): String? {
        val behind = next(last)
        if (behind != null && behind.elementType !== BloodTokens.RBRACE) return null
        if (isEnd) {
            val result = Types.result(owner) ?: return null
            val parts = generateSequence(result) { next(it) }.takeWhile { it !== code && !(it.elementType === BloodTokens.KEYWORD && it.text in CLAUSES) && it.text !in CLAUSES }.toList()
            val type = text.subSequence(result.textRange.startOffset, parts.last().textRange.endOffset).toString()
            if (lends(owner) || type.startsWith("view ")) refuse(BORROWED)
            return type
        }
        val start = lastStatement()
        val block = last.parent
        if (!isExpression(start) || isLoop(block.parent) || block.parent.elementType === BloodElements.CONTROL && next(block.parent)?.text != "else" && back(block.parent)?.text != "else" || start.elementType === BloodElements.CONTROL && start === last && start.firstChild.text == "if") return null
        val called = if (last.elementType === BloodTokens.QUESTION) back(last) else last
        if (called.elementType === BloodElements.BLOCK && Types.callee(called!!)?.let(::targets)?.singleOrNull()?.let { it.kind == Kind.FUNCTION && Types.result(it) == null } == true) return null
        checkBorrowed(start, last)
        return type(sure(start, last) ?: refuse("The type of the last value isn't known"), true)
    }

    // Services and errors

    /** What is around the code and handles its errors or has its services, so that the function's signature has less. */
    private fun isWithin(word: String) = generateSequence(first) { it.parent }.takeWhile { it !== code }.any { it.elementType === BloodElements.BLOCK && generateSequence(back(it)) { part -> back(part) }.take(3).any { part -> part.text == word } }

    private fun clause(function: PsiElement, word: String): PsiElement? =
        next(generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.text == word && next(it).elementType === BloodElements.BLOCK })

    private fun names(clause: PsiElement?): List<ReferenceElement> = clause?.children.orEmpty().filterIsInstance<ReferenceElement>().filter { next(it).elementType !== BloodTokens.DOT }

    /** The services that the calls in the code need. */
    private fun needs(): String? {
        val own = clause(owner, "needs")
        val isWhole = owner.kind == Kind.FUNCTION && !isWithin("provide")
        if (own == null && isWhole) return null
        val needed = LinkedHashSet<NamedElement>()
        for (mention in inside) {
            val found = targets(mention).filter { it.kind == Kind.FUNCTION }
            if (found.isEmpty()) {
                if (isWhole && BloodScope.isCalled(mention) && targets(mention).isEmpty()) return own!!.text
                continue
            }
            for (function in found) {
                (function.parent?.parent as? NamedElement)?.takeIf { it.kind == Kind.SERVICE }?.let(needed::add)
                for (name in names(clause(function, "needs"))) needed.addAll(targets(name).ifEmpty { if (isWhole) return own!!.text else refuse("'${name.text}' wasn't found") })
            }
        }
        if (!isWhole && leaves().any { it.text == "provide" }) refuse("It isn't known which services the code needs from outside")
        return listed(needed, own.takeIf { isWhole })
    }

    /** Those of [found] that the signature with [own] has too. Without it, all of them. */
    private fun listed(found: Collection<NamedElement>, own: PsiElement?): String? {
        val texts = if (own == null) found.map { Signatures.shortest(it, owner) } else {
            val paths = found.mapTo(HashSet()) { it.path }
            names(own).filter { name -> targets(name).any { it.path in paths } }.map { name -> BloodScope.pathTo(name)?.joinToString(".") { it.text } ?: name.text }
        }
        return texts.distinct().takeIf { it.isNotEmpty() }?.joinToString(prefix = "{ ", postfix = " }")
    }

    /** Whether the [question] mark is behind a call that has errors. */
    private fun isFailing(question: PsiElement): Boolean {
        val call = back(question)?.takeIf { it.elementType === BloodElements.BLOCK } ?: return false
        val functions = Types.callee(call)?.let(::targets).orEmpty()
        return functions.isNotEmpty() && functions.all { clause(it, "fails") != null }
    }

    private fun isHandled(leaf: PsiElement) = generateSequence(leaf.parent) { it.parent }.takeWhile { range.contains(it.textRange) && it !== code }.any { it.elementType === BloodElements.BLOCK && back(it)?.text == "try" }

    private fun fails(): String? {
        val own = clause(owner, "fails")
        val isWhole = owner.kind == Kind.FUNCTION && !isWithin("try")
        val failed = LinkedHashSet<NamedElement>()
        for (leaf in leaves()) {
            fun unknown() = if (isWhole && own != null) own.text else refuse("The errors of the code aren't known")
            if (isHandled(leaf)) continue
            if (leaf.elementType === BloodTokens.QUESTION && isFailing(leaf)) {
                for (function in targets(Types.callee(back(leaf)!!))) for (name in names(clause(function, "fails"))) failed.addAll(targets(name).ifEmpty { return unknown() })
            } else if (leaf.elementType === BloodTokens.KEYWORD && leaf.text == "fail") {
                val type = generateSequence(next(leaf)) { next(it) }.takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT }.filterIsInstance<ReferenceElement>().lastOrNull() ?: return unknown()
                val found = targets(type).ifEmpty { return unknown() }.map { if (it.kind == Kind.VARIANT) it.parent?.parent as? NamedElement ?: it else it }
                if (found.any { !it.kind.isType }) return unknown()
                failed.addAll(found)
            }
        }
        return listed(failed, own.takeIf { isWhole })
    }

    // The rest

    /** The type parameters of the function around, if the code or its [types] mention one. */
    private fun parametersOfOwner(types: List<String>): List<NamedElement> {
        val all = owner.children.filterIsInstance<NamedElement>().filter { it.kind == Kind.TYPE_PARAMETER }
        for (mention in inside) targets(mention).firstOrNull { it.kind == Kind.TYPE_PARAMETER && it.parent !== owner && !range.contains(it.textRange) }?.let { refuse("'${it.name}' means nothing outside of ${owner.container.substringAfterLast('.')}") }
        val words = types.flatMapTo(HashSet()) { it.split(Regex("\\W+")) }
        return if (all.any { it.name in words } || inside.any { mention -> targets(mention).any { it in all } }) all else emptyList()
    }

    private fun typeParameters(): String {
        val open = generateSequence(owner.firstChild) { it.nextSibling }.first { it.elementType === BloodTokens.LT }
        val end = generateSequence(open) { it.nextSibling }.first { it.elementType === BloodElements.PARAMETERS }
        return text.subSequence(open.textRange.startOffset, back(end)!!.textRange.endOffset).toString()
    }

    private fun name(): String {
        val taken = PsiTreeUtil.collectElements(owner) { it.firstChild == null && it.elementType === BloodTokens.IDENTIFIER }.mapTo(HashSet()) { plainName(it.text) }
        val namespace = Paths.namespace(owner)
        return generateSequence(1) { it + 1 }.map { if (it == 1) "extracted" else "extracted$it" }.first { it !in taken && DeclarationIndex.at(Paths.join(namespace, it), file.project).isEmpty() }
    }

    /** The code with the indents of a function. Those in a text are a part of it. */
    private fun indented(unused: PsiElement?): String {
        val lineStart = text.subSequence(0, range.startOffset).lastIndexOf('\n') + 1
        val indent = text.subSequence(lineStart, range.startOffset).takeWhile { it == ' ' || it == '\t' }.length
        val result = StringBuilder("    ")
        var at = range.startOffset
        fun add(end: Int) {
            val start = unused?.textRange?.startOffset
            if (start != null && start in at until end) result.append(text, at, start).append("let _ = ").append(text, start, end) else result.append(text, at, end)
        }
        while (true) {
            val end = text.indexOf('\n', at).takeIf { it in at until range.endOffset } ?: break
            add(end + 1)
            at = end + 1
            if (file.findElementAt(at).let { it !is PsiWhiteSpace && it?.textRange?.startOffset != at } || text[at] == '\n') continue
            val own = text.subSequence(at, range.endOffset).takeWhile { it == ' ' || it == '\t' }.length
            at += minOf(own, indent)
            result.append("    ")
        }
        add(range.endOffset)
        return result.toString()
    }

    private companion object {
        val SELF = Regex("\\bSelf\\b")
        const val SELECT = "Select whole statements or a whole expression"
        const val BORROWED = "The value may be a part of something that the new function only borrows"
        const val MAX_DEPTH = 10
        const val MAX_VARIABLES = 4
        val LOOPS = setOf("for", "while", "loop")
        val COMPARING = setOf("==", "!=", "<=", ">=", "..=")
        val CLAUSES = setOf("needs", "fails", "from", "requires", "ensures")
        val NO_VALUE = setOf("assert", "defer", "errdefer", "break", "continue")
    }
}
