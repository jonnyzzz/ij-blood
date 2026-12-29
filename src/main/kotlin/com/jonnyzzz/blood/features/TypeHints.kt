package com.jonnyzzz.blood.features

import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.BloodType
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.Types
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName

/** Shows the type in `let text: str = read(path)?` where the code doesn't say it. */
class TypeHints : InlayHintsProvider {
    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? = if (file is BloodFile) Collector else null

    private object Collector : SharedBypassCollector {
        override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
            val variable = element as? NamedElement ?: return
            val type = hint(variable) ?: return
            sink.addPresentation(InlineInlayPosition(variable.nameIdentifier!!.textRange.endOffset, true), null, null, HintFormat.default) { text(": $type") }
        }
    }

    companion object {
        private const val MAX_DEPTH = 5
        private const val MAX_TEXT = 60

        /** Nothing if the code says it already, or the plugin doesn't know it for sure. */
        fun hint(variable: NamedElement): String? {
            if (variable.kind != Kind.BINDING || variable.nameIdentifier == null || variable.name == "_") return null
            val pattern = generateSequence(variable.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it.elementType === BloodElements.PATTERN } ?: return null
            if (pattern.parent.elementType !== BloodElements.LET) return null
            val sign = next(pattern)
            if (sign.elementType === BloodTokens.COLON || sign.elementType === BloodTokens.EQ && pattern.textRange == variable.textRange && isPlain(next(sign))) return null
            return Types.ofNamed(variable)?.let(::text)?.takeIf { it.length <= MAX_TEXT }
        }

        /** `Point { x: 1 }`, `Vec<u8>.new()`, `"text"` and `true` say what they are. */
        private fun isPlain(first: PsiElement?): Boolean {
            if (first.elementType === BloodElements.STRING_LITERAL || first.elementType === BloodTokens.KEYWORD && first!!.text.let { it == "true" || it == "false" }) return true
            return generateSequence(first) { next(it) }.takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT }.filterIsInstance<ReferenceElement>()
                .any { plainName(it.text)[0].isUpperCase() }
        }

        /** `null` if any part isn't known. */
        fun text(type: BloodType, depth: Int = 0): String? {
            if (depth > MAX_DEPTH) return null
            fun parts(count: Int): List<String>? = (0 until count).map { text(type.argument(it) ?: return null, depth + 1) ?: return null }
            if (type.name == BloodType.SLICE) return parts(1)?.let { "[${it[0]}]" }
            if (type.name == BloodType.TUPLE) return if (type.arguments.isEmpty()) null else parts(type.arguments.size)?.joinToString(", ", "(", ")")
            val declared = Types.declarations(type).firstOrNull()
            if (declared == null) return type.name.takeIf { it in BloodWords.PRIMITIVES || it == "buf" }
            val count = maxOf(type.arguments.size, declared.children.count { it is NamedElement && it.kind == Kind.TYPE_PARAMETER })
            return if (count == 0) declared.name else parts(count)?.joinToString(", ", "${declared.name}<", ">")
        }
    }
}
