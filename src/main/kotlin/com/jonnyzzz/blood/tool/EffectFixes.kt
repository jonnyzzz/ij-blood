package com.jonnyzzz.blood.tool

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.Effects
import com.jonnyzzz.blood.psi.Expressions
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/** An error that the compiler will tell of once those in front of it are gone. */
class Other(val message: String, val range: TextRange, val fix: AddEffect)

/**
 * Adds to a function's signature what the compiler says is missing there: a service in `needs`, or an error in `fails`.
 *
 * @property callee the call that fails, if it has no `?` yet
 */
class AddEffect(private val clause: String, private val names: List<String>, private val callee: String?, private val offset: () -> Int?) : IntentionAction, PriorityAction {
    /** Most errors are passed on, so this is above `try` and `catch`. */
    override fun getPriority(): PriorityAction.Priority = PriorityAction.Priority.HIGH


    override fun getText(): String {
        val what = names.joinToString { "'${it.substringAfterLast('.')}'" }
        return if (callee != null) "Pass $what on with '?'" else "Add $what to '$clause'"
    }

    override fun getFamilyName(): String = "Add to 'needs' or 'fails'"
    override fun startInWriteAction(): Boolean = true

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val place = file?.let(::place) ?: return false
        return function(place) != null && (callee == null || call(file, place) != null)
    }

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val place = file?.let(::place) ?: return
        val function = function(place) ?: return
        val document = file.viewProvider.document ?: return
        // From the end on, so that the places in front stay right
        if (callee != null) document.insertString((call(file, place) ?: return).endOffset, "?")
        insert(function)?.let { (at, text) -> document.insertString(at, text) }
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    /**
     * What the error is about. The compiler says where the expression starts, which is the `std` of `std.sys.Fs.read(p)`. This is the service or
     * the error that is missing in the signature, here `Fs`, or else the function that is called.
     */
    fun range(file: PsiFile): TextRange? {
        var part = place(file) ?: return null
        if (part.text == "fail") part = next(part) ?: return null
        if (part.elementType === BloodTokens.DOT) part = next(part) ?: return null
        val first = part as? ReferenceElement ?: part.parent as? ReferenceElement ?: return null
        // The names in `a.b(c)?.d()`, each with whether it is called, and those in front of the first call
        val chain = mutableListOf(first)
        var last: PsiElement = first
        while (chain.size < MAX_CHAIN) {
            val sign = next(last) ?: break
            if (sign.elementType === BloodTokens.DOT) chain.add(next(sign).also { last = it ?: sign } as? ReferenceElement ?: break)
            else if (sign.elementType === BloodTokens.QUESTION || sign.elementType === BloodElements.BLOCK && sign.firstChild.elementType !== BloodTokens.LBRACE) last = sign
            else break
        }
        fun isCalled(name: PsiElement) = next(name).elementType === BloodElements.BLOCK
        val types = names.map { plainName(it.substringAfterLast('.')) }
        chain.takeWhile { !isCalled(it) }.firstOrNull { plainName(it.text) in types }?.let { return it.textRange }
        val calls = chain.filter(::isCalled)
        val found = if (callee != null) calls.firstOrNull { plainName(it.text) == plainName(callee.substringAfterLast('.')) } else calls.singleOrNull() ?: calls.firstOrNull { call -> targets(call).any { declares(it, types) } }
        return (found ?: if (calls.isEmpty()) chain.last() else return null).textRange
    }

    /** Whether the signature of [function] has one of the [types] in the same clause. */
    private fun declares(function: NamedElement, types: List<String>): Boolean {
        val word = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.text == clause && next(it).elementType === BloodElements.BLOCK } ?: return false
        return next(word)!!.children.any { it is ReferenceElement && plainName(it.text) in types }
    }

    private fun place(file: PsiFile): PsiElement? = if (file is BloodFile) offset()?.let(file::findElementAt) else null

    /** A test needs no `fails`, and what implements a trait or a service has the signature of that. */
    internal fun function(place: PsiElement): NamedElement? {
        val top = generateSequence(place) { it.parent }.firstOrNull { it.parent is BloodFile } as? NamedElement
        return top?.takeIf { it.kind == Kind.FUNCTION && BloodScope.body(it)?.textRange?.contains(place.textRange) == true }
    }

    /** The call of [callee] that starts at [place]. */
    private fun call(file: PsiFile, place: PsiElement): TextRange? = call(file, place, callee!!)

    /** Where to put the names, and with what around them. */
    private fun insert(function: NamedElement): Pair<Int, String>? {
        val body = BloodScope.body(function) ?: return null
        val parts = generateSequence(function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS }?.nextSibling) { it.nextSibling }.takeWhile { it !== body }.toList()
        val word = parts.firstOrNull { it.text == clause && next(it).elementType === BloodElements.BLOCK }
        if (word != null) {
            val block = next(word)!!
            val named = generateSequence(block.firstChild) { it.nextSibling }.filter { it !is PsiWhiteSpace }.joinToString("") { it.text }.removeSurrounding("{", "}").split(',')
            val missing = names.map { shortened(it, function) }.filter { it !in named && names.none { name -> name in named && shortened(name, function) == it } }
            if (missing.isEmpty()) return null
            val last = back(block.lastChild)?.takeIf { it !== block.firstChild } ?: return block.firstChild.textRange.endOffset to " ${missing.joinToString()}" + if (block.firstChild.nextSibling is PsiWhiteSpace) "" else " "
            return last.textRange.endOffset to (if (last.elementType === BloodTokens.COMMA) " " else ", ") + missing.joinToString()
        }
        // `needs` stands before `fails`, and both before the contracts
        val behind = if (clause == "needs") setOf("fails", "requires", "ensures") else setOf("requires", "ensures")
        val next = parts.firstOrNull { it.text in behind } ?: body
        return next.textRange.startOffset to "$clause { ${names.joinToString { shortened(it, function) }} } "
    }

    /** `shop.Bad` is `Bad` in the namespace `shop`, but not in `shop.more`. */
    private fun shortened(name: String, function: NamedElement): String {
        val namespace = Paths.namespace(function)
        return if (namespace.isNotEmpty() && name.substringBeforeLast('.', "").split('.').joinToString(".") { plainName(it) } == namespace) name.substringAfterLast('.') else name
    }

    companion object {
        /** Nobody writes more calls in a row. */
        private const val MAX_CHAIN = 100
        private const val NAME = "`([\\w.#]+)`"
        private val NEEDS = Regex("service_wiring: this call needs $NAME, which the enclosing definition does not hold.*")
        private val FAILS = Regex("unhandled_failure: $NAME is not handled here — add .*")
        private val CALL = Regex("unhandled_failure: $NAME raises ($NAME(?:, $NAME)*), which (?:is|are) not handled here.*")
        private val VARIANT = Regex("unsupported_type: `\\.\\w+` (?:has no error type to name: this function's `fails` row is empty|is not a variant of any type in this function's `fails` row).*")
        private val NAMES = Regex(NAME)

        /**
         * The compiler tells only of the first thing that a function lacks, as [first] does. These are the others, each with a fix for only that,
         * so that every line shows what it lacks.
         */
        fun others(first: AddEffect, file: PsiFile): List<Other> {
            val function = first.place(file)?.let(first::function) ?: return emptyList()
            return Effects.missing(function).flatMap { site ->
                val names = site.needs.map { "needs" to it } + site.fails.map { "fails" to it }
                names.filterNot { (clause, name) -> clause == first.clause && name in first.names }.map { (clause, name) ->
                    val fix = AddEffect(clause, listOf(name), null, { site.start })
                    Other("This $clause `$name`, which the signature of `${function.name}` doesn't have", fix.range(file) ?: site.name.textRange, fix)
                }
            }
        }

        private fun call(file: PsiFile, place: PsiElement, callee: String): TextRange? {
            val name = plainName(callee.substringAfterLast('.'))
            val at = place.textRange
            return Expressions.around(file, at).firstOrNull { found ->
                found.range.startOffset == at.startOffset && found.last.elementType === BloodElements.BLOCK && Types.callee(found.last)?.let { plainName(it.text) } == name
            }?.range?.takeIf { range -> file.findElementAt(range.endOffset).elementType !== BloodTokens.QUESTION }
        }

        /** The errors that this [message] says aren't handled, and the call that raises them if it has no `?`. */
        internal fun raised(message: String): Pair<String?, List<String>>? {
            FAILS.matchEntire(message)?.let { return null to listOf(it.groupValues[1]) }
            return CALL.matchEntire(message)?.let { call -> call.groupValues[1] to NAMES.findAll(call.groupValues[2]).map { it.groupValues[1] }.toList() }
        }

        /** Where the `?` for the [callee] at [offset] goes. */
        internal fun unpassed(file: PsiFile, offset: Int, callee: String): Int? = file.findElementAt(offset)?.let { call(file, it, callee)?.endOffset }

        /** What mends the error with this [message] of the compiler. */
        fun of(message: String, file: PsiFile, offset: () -> Int?): AddEffect? {
            NEEDS.matchEntire(message)?.let { return AddEffect("needs", listOf(it.groupValues[1]), null, offset) }
            FAILS.matchEntire(message)?.let { return AddEffect("fails", listOf(it.groupValues[1]), null, offset) }
            if (VARIANT.matches(message)) {
                // The place is that of `fail`
                val word = offset()?.let(file::findElementAt) ?: return null
                val at = (if (word.text == "fail") next(word) else word) ?: return null
                val variant = (if (at.elementType === BloodTokens.DOT) next(at) else at.parent) as? ReferenceElement ?: return null
                val owner = targets(variant).filter { it.kind == Kind.VARIANT }.map { it.container }.distinct().singleOrNull() ?: return null
                return AddEffect("fails", listOf(owner), null, offset)
            }
            val call = CALL.matchEntire(message) ?: return null
            return AddEffect("fails", NAMES.findAll(call.groupValues[2]).map { it.groupValues[1] }.toList(), call.groupValues[1], offset)
        }
    }
}
