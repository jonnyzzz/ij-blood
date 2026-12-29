package com.jonnyzzz.blood.psi

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.icons.AllIcons
import com.intellij.lang.ASTNode
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.util.IncorrectOperationException
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodTokens
import javax.swing.Icon

open class SourceElement(node: ASTNode) : ASTWrapperPsiElement(node)

/** Something with a name that other code can mention. */
class NamedElement(node: ASTNode) : SourceElement(node), PsiNameIdentifierOwner {
    val kind: Kind = Kind.of(node.elementType)!!

    override fun getNameIdentifier(): PsiElement? = when (kind) {
        Kind.TYPE_PARAMETER, Kind.BINDING -> firstChild
        Kind.TEST -> children.firstOrNull { it.elementType === BloodElements.STRING_LITERAL } ?: node.findChildByType(BloodTokens.STRING)?.psi
        Kind.NAMESPACE -> generateSequence(lastChild) { it.prevSibling }.firstOrNull { it.elementType === BloodTokens.IDENTIFIER }
        else -> node.findChildByType(BloodTokens.IDENTIFIER)?.psi
    }

    override fun getName(): String? = when (kind) {
        Kind.NAMESPACE -> generateSequence(firstChild) { it.nextSibling }.filter { it.elementType === BloodTokens.IDENTIFIER }
            .joinToString(".") { plainName(it.text) }.ifEmpty { null }
        Kind.TEST -> nameIdentifier?.text?.let(::stringValue)
        else -> nameIdentifier?.text?.let(::plainName)
    }

    override fun getTextOffset(): Int = nameIdentifier?.textRange?.startOffset ?: super.getTextOffset()

    override fun setName(name: String): PsiElement {
        val identifier = nameIdentifier ?: return this
        // `Point { x }` is short for `Point { x: x }`, and the field keeps its name
        if (kind == Kind.BINDING && isShorthand(this)) replaceName(identifier, "${identifier.text}: $name", BloodElements.PATTERN) else replaceName(identifier, name)
        return this
    }

    /** Removes it with its comments, and without a gap. */
    override fun delete() {
        var first: PsiElement = this
        // Comments right above it are about it, and those behind an empty line aren't
        while (true) {
            val gap = first.prevSibling as? PsiWhiteSpace ?: break
            val comment = gap.prevSibling as? PsiComment ?: break
            val before = comment.prevSibling
            if (gap.text.count { it == '\n' } != 1 || before != null && !(before is PsiWhiteSpace && '\n' in before.text)) break
            first = comment
        }
        var last: PsiElement = this
        generateSequence(nextSibling) { it.nextSibling }.firstOrNull { it !is PsiWhiteSpace }?.let { if (it.text == ",") last = it }

        val after = last.nextSibling as? PsiWhiteSpace
        val following = if (after != null) after.nextSibling else last.nextSibling
        val isLast = following == null || following.text == "}"
        if (after != null && !isLast) last = after
        else (first.prevSibling as? PsiWhiteSpace)?.let { first = it }
        parent.node.removeRange(first.node, last.node.treeNext)
    }

    /** The names in front of its own, such as `Line` in `fn Line.total(..)`. */
    val owners: List<ReferenceElement>
        get() = generateSequence(firstChild) { it.nextSibling }.takeWhile { it.elementType !== BloodTokens.IDENTIFIER }.filterIsInstance<ReferenceElement>().toList()

    /** The path of what it is declared in: `app.Line` for `fn Line.total(..)` in the namespace `app`. */
    val container: String get() = Paths.container(this)

    val path: String get() = if (kind == Kind.NAMESPACE) name.orEmpty() else Paths.join(container, name.orEmpty())

    fun hasWord(word: String): Boolean = generateSequence(firstChild) { it.nextSibling }.takeWhile { it.elementType !== BloodTokens.IDENTIFIER }
        .any { it.elementType === BloodTokens.KEYWORD && it.text == word }

    fun attribute(name: String): PsiElement? = children.firstOrNull { it.elementType === BloodElements.ATTRIBUTE && it.children.firstOrNull()?.text == name }

    override fun getUseScope(): SearchScope =
        if (kind.isLocal) LocalSearchScope(containingFile) else GlobalSearchScope.projectScope(project)

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String? = title(this@NamedElement)
        override fun getLocationString(): String = location(this@NamedElement)
        override fun getIcon(unused: Boolean): Icon = kind.icon
    }

    override fun getIcon(flags: Int): Icon = kind.icon

    /** The field that the `x` of the pattern `Point { x }` stands for, besides the variable that it makes. */
    override fun getReference(): PsiReference? = if (kind == Kind.BINDING && isShorthand(this)) FieldReference(this) else null
}

/** A mention of a name. */
class ReferenceElement(node: ASTNode) : SourceElement(node) {
    override fun getReference(): PsiReference = BloodReference(this)

    /** The `x` of `Point { x }` stands for the variable and for the field. */
    override fun getReferences(): Array<PsiReference> = if (isShorthand(this)) arrayOf(reference, FieldReference(this)) else arrayOf(reference)
}

/** An `impl`, which has no name of its own. For the IDE it has one: a list of several shows only the file of each otherwise. */
class ImplElement(node: ASTNode) : SourceElement(node), PsiNamedElement {
    override fun setName(name: String): PsiElement = throw IncorrectOperationException("An impl has no name")

    override fun getName(): String = listOfNotNull("impl", implementedTrait(this)?.let { "$it for" }, implementedType(this)).joinToString(" ")

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String = name
        override fun getLocationString(): String = location(this@ImplElement)
        override fun getIcon(unused: Boolean): Icon = AllIcons.Nodes.Class
    }

    override fun getIcon(flags: Int): Icon = AllIcons.Nodes.Class
}

/** For a function of an `impl`, that says more than its namespace. */
private fun location(element: PsiElement) = listOf((element.parent?.parent as? ImplElement)?.name ?: Paths.namespace(element), element.containingFile.name).filter { it.isNotEmpty() }.joinToString(" in ")

fun createPsi(node: ASTNode): PsiElement = when {
    node.elementType === BloodElements.IMPL -> ImplElement(node)
    Kind.of(node.elementType) != null -> NamedElement(node)
    node.elementType === BloodElements.REFERENCE -> ReferenceElement(node)
    else -> SourceElement(node)
}

enum class Kind(val type: IElementType, val title: String, val icon: Icon, val isLocal: Boolean = false, val isMember: Boolean = false, val isType: Boolean = false) {
    NAMESPACE(BloodElements.NAMESPACE, "namespace", AllIcons.Nodes.Package),
    FUNCTION(BloodElements.FUNCTION, "function", AllIcons.Nodes.Function),
    STRUCT(BloodElements.STRUCT, "struct", AllIcons.Nodes.Class, isType = true),
    ENUM(BloodElements.ENUM, "enum", AllIcons.Nodes.Enum, isType = true),
    TRAIT(BloodElements.TRAIT, "trait", AllIcons.Nodes.Interface, isType = true),
    SERVICE(BloodElements.SERVICE, "service", AllIcons.Nodes.Services, isType = true),
    LAYER(BloodElements.LAYER, "layer", AllIcons.Nodes.AbstractClass, isType = true),
    BUNDLE(BloodElements.BUNDLE, "bundle", AllIcons.Nodes.ModuleGroup, isType = true),
    TYPE_ALIAS(BloodElements.TYPE_ALIAS, "type", AllIcons.Nodes.Type, isType = true),
    CONSTANT(BloodElements.CONSTANT, "constant", AllIcons.Nodes.Constant),
    TEST(BloodElements.TEST, "test", AllIcons.Nodes.Test),
    FIELD(BloodElements.FIELD, "field", AllIcons.Nodes.Field, isMember = true),
    VARIANT(BloodElements.VARIANT, "variant", AllIcons.Nodes.Constant, isMember = true),
    TYPE_PARAMETER(BloodElements.TYPE_PARAMETER, "type parameter", AllIcons.Nodes.Type, isLocal = true),
    BINDING(BloodElements.BINDING, "variable", AllIcons.Nodes.Variable, isLocal = true);

    companion object {
        private val byType = entries.associateBy { it.type }
        fun of(type: IElementType): Kind? = byType[type]
    }
}

/** The name with the type in front that the declaration is written with, such as `Line.total`. */
fun title(element: NamedElement): String = (element.owners.map { plainName(it.text) } + element.name.orEmpty()).joinToString(".")

fun plainName(text: String): String = text.removePrefix("r#")

/** What a string without holes means, as the names of tests need it. */
fun stringValue(literal: String): String {
    if (literal.startsWith("r")) return literal.removePrefix("r").trim('#').removeSurrounding("\"")
    val text = if (literal.length >= 6 && literal.startsWith("\"\"\"") && literal.endsWith("\"\"\"")) {
        // The last line says how far the others are indented
        val lines = literal.substring(3, literal.length - 3).split('\n')
        val indent = lines.last().takeIf { it.isBlank() }.orEmpty()
        lines.drop(if (lines.first().isBlank()) 1 else 0).dropLast(if (lines.last().isBlank()) 1 else 0).joinToString("\n") { it.removePrefix(indent) }
    } else literal.removePrefix("\"").let { if (it.endsWith("\"")) it.dropLast(1) else it }
    if ('\\' !in text && "$$" !in text) return text
    return ESCAPE.replace(text) { found ->
        when (val escape = found.value.drop(1)) {
            "$" -> "$"
            "n" -> "\n"
            "t" -> "\t"
            "r" -> "\r"
            "0" -> "\u0000"
            else -> when (escape[0]) {
                'x' -> escape.drop(1).toInt(16).toChar().toString()
                'u' -> escape.substring(2, escape.length - 1).removePrefix("+").toIntOrNull(16)?.takeIf(Character::isValidCodePoint)?.let(Character::toString) ?: found.value
                else -> escape
            }
        }
    }
}

private val ESCAPE = Regex("""\\x[0-9a-fA-F]{2}|\\u\{\+?[0-9a-fA-F]+}|\\[^xu]|\$\$""")

/** Puts [text] in the place of [leaf]. If it is more than a name, [inside] says what element it is the content of. */
internal fun replaceName(leaf: PsiElement, text: String, inside: IElementType? = null) {
    val code = if (inside == null) text else "fn f() { let A { $text } = 1 }"
    val file = PsiFileFactory.getInstance(leaf.project).createFileFromText("a.blood", BloodFileType, code)
    if (inside == null) {
        val new = PsiTreeUtil.getDeepestFirst(file)
        leaf.node.treeParent.replaceChild(leaf.node, (new.node as LeafElement).copyElement())
        return
    }
    val braces = PsiTreeUtil.collectElements(file) { it.elementType === BloodElements.BLOCK && it.parent.elementType === inside }.first()
    val whole = leaf.parent
    val parts = generateSequence(braces.firstChild.nextSibling) { it.nextSibling }.takeWhile { it.elementType !== BloodTokens.RBRACE }.toList()
        .dropWhile { it is PsiWhiteSpace }.dropLastWhile { it is PsiWhiteSpace }
    for (part in parts) whole.node.treeParent.addChild(part.node.copyElement(), whole.node)
    whole.node.treeParent.removeChild(whole.node)
}

/** Makes the `$a` of a text a `${..}` with [name] in it. Returns the new mention. */
internal fun replaceHole(mention: PsiElement, name: String): PsiElement {
    val file = PsiFileFactory.getInstance(mention.project).createFileFromText("a.blood", BloodFileType, "fn f() { \"\${$name}\" }")
    val hole = PsiTreeUtil.collectElements(file) { it.elementType === BloodElements.BLOCK && it.parent.elementType === BloodElements.STRING_LITERAL }.first()
    val text = mention.node.treeParent
    val new = hole.node.copyElement()
    text.addChild(new, mention.node)
    text.removeChild(mention.prevSibling.prevSibling.node)
    text.removeChild(mention.node)
    return PsiTreeUtil.findChildOfType(new.psi, ReferenceElement::class.java)!!
}

internal fun wholeRange(element: PsiElement) = TextRange(0, element.textLength)

/** The nearest code in front of [element] that isn't a gap or a comment, among its siblings. */
internal fun back(element: PsiElement?): PsiElement? = element?.let(PsiTreeUtil::skipWhitespacesAndCommentsBackward)

internal fun next(element: PsiElement?): PsiElement? = element?.let(PsiTreeUtil::skipWhitespacesAndCommentsForward)

/** Whether it is the `x` of `Point { x }`, in code or in a pattern. */
internal fun isShorthand(element: PsiElement): Boolean {
    val block = element.parent
    if (block.elementType !== BloodElements.BLOCK || block.firstChild.elementType !== BloodTokens.LBRACE) return false
    if (next(element).elementType.let { it !== BloodTokens.COMMA && it !== BloodTokens.RBRACE }) return false
    val before = back(element)
    if (before.elementType !== BloodTokens.LBRACE && before.elementType !== BloodTokens.COMMA) return false
    return literalOwner(block) != null
}

/** The `Point` of `Point { x: 1 }`, or of `Point<u8> { x: 1 }`, but not the `MAX` of `if x == MAX { x }`. */
internal fun literalOwner(block: PsiElement): ReferenceElement? {
    if (block.parent.elementType === BloodElements.CONTROL) return null
    val before = back(block)
    val owner = if (before.elementType === BloodTokens.GT || before.elementType === BloodTokens.GT_GT) behindArguments(before!!) else before
    if (owner !is ReferenceElement || plainName(owner.text).firstOrNull()?.isUpperCase() != true) return null
    // The braces behind `-> std.Point` are the body of a function
    var sign = back(owner)
    while (sign.elementType === BloodTokens.DOT) sign = back(back(sign))
    return owner.takeIf { sign.elementType !== BloodTokens.ARROW }
}

/** What the type arguments that end with [end] are for. */
internal fun behindArguments(end: PsiElement): PsiElement? {
    var angles = 0
    var part: PsiElement? = end
    while (part != null) {
        when (part.elementType) {
            BloodTokens.GT -> angles++
            BloodTokens.GT_GT -> angles += 2
            BloodTokens.LT -> if (--angles <= 0) return back(part).let { if (it.elementType === BloodTokens.OPERATOR && it?.text == "::") back(it) else it }
            BloodTokens.SEMICOLON, BloodTokens.EQ, BloodTokens.KEYWORD -> return null
        }
        part = back(part)
    }
    return null
}

private val SCOPES = setOf(
    BloodElements.PATTERN, BloodElements.LET, BloodElements.PARAMETERS, BloodElements.COMPREHENSION, BloodElements.TYPE_PARAMETER, BloodElements.NAMESPACE,
)

/** The children of [parent] that declare or bind something. A long run of names and signs may have few of them. */
internal fun scopesIn(parent: PsiElement): List<PsiElement> = CachedValuesManager.getCachedValue(parent) {
    CachedValueProvider.Result.create(parent.children.filter { it.elementType in SCOPES }, parent.containingFile)
}

/** Those in front of [element] among its siblings, the nearest first. */
internal fun scopesBefore(element: PsiElement): List<PsiElement> {
    val scopes = scopesIn(element.parent)
    val offset = element.textRange.startOffset
    val end = scopes.binarySearch { it.textRange.startOffset.compareTo(offset) }.let { if (it < 0) -it - 1 else it }
    return scopes.subList(0, end).asReversed()
}

/** The names that say where a declaration is, such as `std.text`. */
object Paths {
    fun join(first: String, second: String): String = if (first.isEmpty()) second else if (second.isEmpty()) first else "$first.$second"

    fun parent(path: String): String = path.substringBeforeLast('.', "")

    /** The namespace that the code at [element] is in. */
    fun namespace(element: PsiElement): String {
        var item = element
        while (item.parent != null && item.parent !is BloodFile) item = item.parent
        if (item.parent == null) return ""
        return (scopesBefore(item).firstOrNull { it.elementType === BloodElements.NAMESPACE } as? NamedElement)?.name.orEmpty()
    }

    fun container(element: NamedElement): String {
        if (element.kind == Kind.NAMESPACE) return parent(element.name.orEmpty())
        val holder = generateSequence(element.parent) { it.parent }.takeWhile { it !is BloodFile }.firstOrNull { it is NamedElement && it.kind.let { kind -> !kind.isLocal } || it.elementType === BloodElements.IMPL }
        if (holder is NamedElement) return holder.path
        val namespace = namespace(element)
        if (holder != null) return absolute(namespace, implementedType(holder).orEmpty())
        return absolute(namespace, element.owners.joinToString(".") { plainName(it.text) })
    }

    /** In the namespace `std`, `fn std.text.trim` has its whole path already, and in `std.log`, `service std.Log` too. */
    fun absolute(namespace: String, name: String): String =
        if (namespace.isNotEmpty() && (name == namespace || name == namespace.substringBefore('.') || name.startsWith(namespace.substringBefore('.') + "."))) name else join(namespace, name)
}

/** The names of the trait and of the type in `impl<T> std.Eq for app.Pair<T>`. */
private fun implemented(impl: PsiElement): Pair<List<ReferenceElement>, List<ReferenceElement>> {
    var trait = emptyList<ReferenceElement>()
    val path = mutableListOf<ReferenceElement>()
    var angles = 0
    for (part in generateSequence(impl.firstChild) { it.nextSibling }) {
        when (part.elementType) {
            BloodTokens.LT -> angles++
            BloodTokens.GT -> angles--
            BloodTokens.GT_GT -> angles -= 2
            BloodElements.REFERENCE -> if (angles == 0) path.add(part as ReferenceElement)
            BloodElements.BLOCK, BloodTokens.SEMICOLON -> break
            BloodTokens.KEYWORD -> if (part.text == "for") {
                trait = path.toList()
                path.clear()
            } else if (part.text == "where") break
        }
    }
    return trait to path
}

/** The `Eq` of `impl std.Eq for A`. */
internal fun implementedTraitMention(impl: PsiElement): ReferenceElement? = implemented(impl).first.lastOrNull()

fun implementedType(impl: PsiElement): String? = implemented(impl).second.joinToString(".") { plainName(it.text) }.ifEmpty { null }
fun implementedTrait(impl: PsiElement): String? = implemented(impl).first.joinToString(".") { plainName(it.text) }.ifEmpty { null }
