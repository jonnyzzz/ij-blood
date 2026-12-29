package com.jonnyzzz.blood.features

import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.lang.parameterInfo.ParameterInfoUIContext
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.targets

/** Shows the parameters of a function inside the `(..)` of its call. The IDE draws on its main thread, so all texts are there before. */
class ParameterInfo : ParameterInfoHandler<PsiElement, ParameterInfo.Signature> {
    class Signature(val parameters: List<String>)

    override fun findElementForParameterInfo(context: CreateParameterInfoContext): PsiElement? {
        val brackets = brackets(context.file, context.offset) ?: return null
        val signatures = signatures(brackets)
        if (signatures.isEmpty()) return null
        context.itemsToShow = signatures.toTypedArray()
        return brackets
    }

    override fun showParameterInfo(element: PsiElement, context: CreateParameterInfoContext) = context.showHint(element, element.textRange.startOffset, this)

    override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext): PsiElement? = brackets(context.file, context.offset)

    override fun updateParameterInfo(owner: PsiElement, context: UpdateParameterInfoContext) {
        val shown = context.parameterOwner
        if (shown == null) context.parameterOwner = owner
        else if (shown !== owner) return context.removeHint()
        context.setCurrentParameter(Types.commas(owner).count { it.textRange.startOffset < context.offset })
    }

    override fun updateUI(signature: Signature, context: ParameterInfoUIContext) {
        val index = context.currentParameterIndex
        val text = signature.parameters.joinToString(SEPARATOR).ifEmpty { "No parameters" }
        val current = signature.parameters.getOrNull(index)
        val start = if (current == null) -1 else signature.parameters.take(index).sumOf { it.length + SEPARATOR.length }
        context.setupUIComponentPresentation(text, start, if (current == null) -1 else start + current.length, false, false, false, context.defaultParameterColor)
    }

    companion object {
        private const val SEPARATOR = ", "

        /** The innermost `(..)` of a call around [offset]. While one types, it may have no end. */
        internal fun brackets(file: PsiFile, offset: Int): PsiElement? {
            if (file !is BloodFile) return null
            val before = file.viewProvider.contents.subSequence(0, offset).indexOfLast { !it.isWhitespace() }
            return listOfNotNull(file.findElementAt(offset), if (before < 0) null else file.findElementAt(before)).mapNotNull { leaf ->
                generateSequence(leaf) { it.parent }.takeWhile { it !is PsiFile && (it.elementType !== BloodElements.BLOCK || it.firstChild.elementType !== BloodTokens.LBRACE) }.firstOrNull { isCall(it, offset) }
            }.maxByOrNull { it.textRange.startOffset }
        }

        private fun isCall(element: PsiElement, offset: Int): Boolean =
            element.elementType === BloodElements.BLOCK && element.firstChild.elementType === BloodTokens.LPAREN && element.textRange.startOffset < offset &&
                (offset < element.textRange.endOffset || element.lastChild.elementType !== BloodTokens.RPAREN) && Types.callee(element) != null

        internal fun signatures(brackets: PsiElement): List<Signature> {
            val callee = Types.callee(brackets) ?: return emptyList()
            val functions = targets(callee).filter { it.kind == Kind.FUNCTION }
            // The value in front of the dot is the first argument
            val given = if (functions.isNotEmpty() && Types.isMethod(callee)) 1 else 0
            return functions.map { function -> Signature(Types.parameters(function).drop(given).map { it.text }) }.distinctBy { it.parameters }
        }
    }
}
