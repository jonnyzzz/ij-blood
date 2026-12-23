package com.jonnyzzz.blood.psi

import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodTokens

/** All that a type or a namespace has, for completion. [BloodScope] finds one of them by its name. */
object Members {
    /** Beyond that, all have to be shown without a look at the code that declares them. */
    private const val MAX_PARSED = 400
    private const val MAX_ALIASES = 20

    /** The fields and methods for the code behind `a.`, where `a` has this [type]. The first of a name hides the others. */
    fun ofValue(type: BloodType, from: PsiElement): List<Place> = ofValue(type, from, mutableSetOf())

    /** Aliases may stand for each other, so it keeps those that it has [seen]. */
    private fun ofValue(type: BloodType, from: PsiElement, seen: MutableSet<NamedElement>): List<Place> {
        val found = mutableListOf<Place>()
        for (declaration in Types.declarations(type)) if (seen.size < MAX_ALIASES && seen.add(declaration)) when (declaration.kind) {
            Kind.TYPE_PARAMETER -> BloodScope.bounds(declaration).forEach { found += DeclarationIndex.members(it.path, from.project) }
            Kind.TYPE_ALIAS -> {
                found += DeclarationIndex.members(declaration.path, from.project)
                Types.aliased(declaration)?.let { found += ofValue(it, from, seen) }
            }
            else -> found += ofDeclaration(declaration, from)
        }
        for (path in Types.library(type)) found += DeclarationIndex.members(path, from.project)
        val usable = found.filter { it.declaration.kind == Kind.FIELD || it.declaration.kind == Kind.FUNCTION }.distinctBy { it.declaration.name }
        // `Vec.new()` isn't for a value
        return if (usable.size > MAX_PARSED) usable else usable.filter { it.declaration.kind == Kind.FIELD || it.element(from.manager)?.let(::hasParameters) == true }
    }

    /** What may follow a name of a type or of a namespace, by the [path] in front of the dot, and what is right below it. */
    fun behind(path: List<ReferenceElement>, from: PsiElement): Pair<List<Place>, Set<String>> {
        val names = path.map { plainName(it.text) }
        val types = targets(path.last()).filter { it.kind != Kind.NAMESPACE }
        if (types.isNotEmpty()) return types.flatMap { ofDeclaration(it, from) }.filter { it.declaration.kind != Kind.FIELD }.distinctBy { it.declaration.name } to emptySet()
        val joined = names.joinToString(".")
        var namespace = Paths.namespace(from)
        while (true) {
            val full = Paths.join(namespace, joined)
            val places = DeclarationIndex.members(full, from.project)
            val below = DeclarationIndex.containersIn(full, from.project)
            if (places.isNotEmpty() || below.isNotEmpty()) return places.distinctBy { it.declaration.name } to below - places.mapTo(mutableSetOf()) { it.declaration.name }
            if (namespace.isEmpty()) return emptyList<Place>() to emptySet()
            namespace = Paths.parent(namespace)
        }
    }

    private fun ofDeclaration(type: NamedElement, from: PsiElement): List<Place> =
        DeclarationIndex.members(type.path, from.project) + DeclarationIndex.implementedFor(type.path, from.project)

    /** What code in the namespace of [from] can use by its name alone. */
    fun around(from: PsiElement): List<Place> {
        val found = mutableListOf<Place>()
        var namespace = Paths.namespace(from)
        while (true) {
            found += DeclarationIndex.members(namespace, from.project)
            if (namespace.isEmpty()) break
            namespace = Paths.parent(namespace)
        }
        return (found + DeclarationIndex.prelude(from.project)).distinctBy { it.declaration.name }
    }

    private fun parameterBlock(function: NamedElement): PsiElement? = function.children.firstOrNull { it.elementType === BloodElements.PARAMETERS }

    fun hasParameters(function: NamedElement): Boolean = parameterBlock(function)?.children?.any { it.elementType === BloodElements.PATTERN } == true

    /** `(by: u8)` for a function, without its first parameter for a call behind a dot. */
    fun parameters(function: NamedElement, isMethod: Boolean): String? {
        if (function.kind != Kind.FUNCTION) return null
        val text = parameterBlock(function)?.text ?: return null
        if (!isMethod) return text.replace(SPACE, " ")
        val block = parameterBlock(function)!!
        val comma = generateSequence(block.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.COMMA } ?: return "()"
        return "(" + text.substring(comma.startOffsetInParent + 1).trimStart().replace(SPACE, " ")
    }

    /** What a function returns, or the type of a field or a constant. */
    fun typeOf(member: NamedElement): String? = when (member.kind) {
        Kind.FUNCTION -> Types.result(member)
        Kind.FIELD, Kind.CONSTANT -> next(member.node.findChildByType(BloodTokens.COLON)?.psi)
        else -> null
    }?.let(::typeText)

    /** The text of the type that starts at [first]. */
    fun typeText(first: PsiElement): String {
        val text = StringBuilder()
        var angles = 0
        for (part in generateSequence(first) { it.nextSibling }) {
            val type = part.elementType
            if (type === BloodTokens.KEYWORD && part.text in ENDS || type === BloodTokens.EQ || type === BloodTokens.SEMICOLON || type === BloodTokens.RPAREN) break
            if (type === BloodElements.BLOCK && part.firstChild.elementType === BloodTokens.LBRACE || angles == 0 && type === BloodTokens.COMMA) break
            if (type === BloodTokens.LT) angles++
            if (type === BloodTokens.GT) angles--
            if (type === BloodTokens.GT_GT) angles -= 2
            text.append(part.text)
        }
        return text.trim().replace(SPACE, " ")
    }

    private val ENDS = setOf("fails", "needs", "from", "where", "requires", "ensures")
    private val SPACE = Regex("\\s+")
}
