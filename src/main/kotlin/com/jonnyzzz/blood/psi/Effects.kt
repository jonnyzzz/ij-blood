package com.jonnyzzz.blood.psi

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.DefaultFileTypeSpecificInputFilter
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexExtension
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.EnumeratorIntegerDescriptor
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodTokens

/** The services and errors in the signatures of functions. The clause is `needs` or `fails`. */
internal object Effects {
    private const val MAX_CALLS = 300
    private const val MAX_BEFORE = 12
    private const val MAX_CHAIN = 200
    private val OUTSIDE = mapOf("needs" to setOf("provide", "quote"), "fails" to setOf("try", "fork", "quote"))

    private fun block(function: PsiElement, clause: String): PsiElement? {
        val sign = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.KEYWORD && it.text == clause } ?: return null
        return next(sign)?.takeIf { it.elementType === BloodElements.BLOCK }
    }

    /** The last name of each path in the [clause]. */
    fun mentions(function: PsiElement, clause: String): List<ReferenceElement> =
        block(function, clause)?.children.orEmpty().filterIsInstance<ReferenceElement>().filter { next(it).elementType !== BloodTokens.DOT }

    fun declared(function: PsiElement, clause: String): List<NamedElement> = mentions(function, clause).flatMap(::targets).filter { it.kind.isType }

    /** Those that the functions that [function] calls have, with the services it calls itself and the errors it raises. */
    fun inBody(function: PsiElement, clause: String): Set<NamedElement> {
        val found = LinkedHashSet<NamedElement>()
        for (name in calls(function)) found += ofCall(name, clause)
        if (clause == "fails") for (sign in raises(function)) raised(sign)?.let { found.add(it.second) }
        return found
    }

    private fun calls(code: PsiElement): Sequence<ReferenceElement> = PsiTreeUtil.findChildrenOfType(code, ReferenceElement::class.java).asSequence().filter(::isCalled).take(MAX_CALLS)

    private fun ofCall(name: ReferenceElement, clause: String): List<NamedElement> {
        val target = targets(name).singleOrNull()?.takeIf { it.kind == Kind.FUNCTION && !BloodScope.isGuess(name) } ?: return emptyList()
        val service = if (clause == "needs") generateSequence(target.parent) { it.parent }.firstOrNull { it is NamedElement && it.kind == Kind.SERVICE } as? NamedElement else null
        return (declared(target, clause) + listOfNotNull(service)).distinctBy { it.path }
    }

    private fun raises(code: PsiElement): List<PsiElement> = PsiTreeUtil.collectElements(code) { it.elementType === BloodTokens.KEYWORD && it.text == "fail" }.take(MAX_CALLS)

    /** The type of `fail Worse.A` is in front of the variant. */
    private fun raised(sign: PsiElement): Pair<ReferenceElement, NamedElement>? =
        generateSequence(next(sign)) { next(it) }.takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT }.filterIsInstance<ReferenceElement>().toList().asReversed()
            .firstNotNullOfOrNull { name -> targets(name).firstOrNull { it.kind.isType }?.let { name to it } }

    /** Where `a.b(c)?.d()` starts, from its `d`. A line break ends no expression, but only a dot goes on with one. */
    private fun start(name: PsiElement): PsiElement {
        var first = name
        repeat(MAX_CHAIN) {
            var before = back(first).takeIf { it.elementType === BloodTokens.DOT }?.let(::back) ?: return first
            while (before.elementType === BloodTokens.QUESTION || before.elementType === BloodElements.BLOCK) before = back(before) ?: return first
            first = before as? ReferenceElement ?: return first
        }
        return first
    }

    private fun isCalled(name: PsiElement) = next(name).let { it.elementType === BloodElements.BLOCK && it!!.prevSibling === name && it.firstChild.elementType === BloodTokens.LPAREN }

    /** Whether a `try` handles its errors, a `provide` may have its services, a `fork` keeps its errors for later, or it runs who knows where. */
    private fun isWithin(place: PsiElement, body: PsiElement, clause: String): Boolean = generateSequence(place) { it.parent }.takeWhile { it !== body }.any { part ->
        part.elementType === BloodElements.BLOCK && (Types.isClosure(part) || generateSequence(back(part)) { back(it) }.take(MAX_BEFORE).any { it.text in OUTSIDE.getValue(clause) })
    }

    /** A call or a `fail` that takes what the signature lacks. [start] is where the compiler would place an error about it. */
    class Site(val name: ReferenceElement, val start: Int, val needs: List<String>, val fails: List<String>)

    /**
     * What the code of [function] takes and its signature doesn't say, each at the first place that takes it. That leaves out what the code handles or
     * provides, and calls without a `?`, which may be handled later. So this only adds to what the compiler says.
     */
    fun missing(function: NamedElement): List<Site> {
        val body = BloodScope.body(function) ?: return emptyList()
        fun lacking(clause: String): ((List<NamedElement>) -> List<String>) {
            val declared = declared(function, clause)
            // A bundle or an alias may have any of them
            if (declared.any { it.kind == Kind.BUNDLE || it.kind == Kind.TYPE_ALIAS }) return { emptyList() }
            val seen = declared.mapTo(HashSet()) { it.path }
            return { found -> found.map { it.path }.filter(seen::add) }
        }
        val needs = lacking("needs")
        val fails = lacking("fails")
        val calls = calls(body).map { name ->
            val isPassedOn = next(next(name)).elementType === BloodTokens.QUESTION && !isWithin(name, body, "fails")
            Triple(name, start(name), (if (isWithin(name, body, "needs")) emptyList() else ofCall(name, "needs")) to if (isPassedOn) ofCall(name, "fails") else emptyList())
        }
        val raises = raises(body).asSequence().filter { !isWithin(it, body, "fails") }.mapNotNull { sign -> raised(sign)?.let { Triple(it.first, sign, emptyList<NamedElement>() to listOf(it.second)) } }
        return (calls + raises).sortedBy { it.first.textRange.startOffset }.map { (name, start, effects) -> Site(name, start.textRange.startOffset, needs(effects.first), fails(effects.second)) }
            .filter { it.needs.isNotEmpty() || it.fails.isNotEmpty() }.toList()
    }
}

/** How often signatures have a service or an error, by the clause and its path. */
class EffectIndex : FileBasedIndexExtension<String, Int>() {
    override fun getName(): ID<String, Int> = NAME
    override fun getVersion(): Int = 1
    override fun dependsOnFileContent(): Boolean = true
    override fun getInputFilter(): FileBasedIndex.InputFilter = DefaultFileTypeSpecificInputFilter(BloodFileType)
    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE
    override fun getValueExternalizer(): DataExternalizer<Int> = EnumeratorIntegerDescriptor.INSTANCE

    override fun getIndexer(): DataIndexer<String, Int, FileContent> = DataIndexer { content ->
        val found = HashMap<String, Int>()
        for (function in PsiTreeUtil.findChildrenOfType(content.psiFile, NamedElement::class.java)) if (function.kind == Kind.FUNCTION) for (clause in CLAUSES) for (mention in Effects.mentions(function, clause)) {
            val path = generateSequence<PsiElement>(mention) { back(it) }.takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT }.take(MAX_NAMES).toList().asReversed().joinToString("") { plainName(it.text) }
            // A name alone is most likely one of the same namespace
            found.merge("$clause ${if ('.' in path) path else Paths.join(Paths.namespace(function), path)}", 1, Int::plus)
        }
        found
    }

    companion object {
        val NAME: ID<String, Int> = ID.create("com.jonnyzzz.blood.effects")
        private val CLAUSES = listOf("needs", "fails")
        private const val MAX_NAMES = 40

        /** For each path in the [clause], how often it is there. */
        fun counts(clause: String, project: Project): Map<String, Int> = CachedValuesManager.getManager(project).getCachedValue(project) {
            val index = FileBasedIndex.getInstance()
            val scope = GlobalSearchScope.allScope(project)
            val keys = ArrayList<String>()
            index.processAllKeys(NAME, { keys.add(it); true }, scope, null)
            val all = CLAUSES.associateWith { HashMap<String, Int>() }
            for (key in keys) index.getValues(NAME, key, scope).sum().let { if (it > 0) all.getValue(key.substringBefore(' '))[key.substringAfter(' ')] = it }
            CachedValueProvider.Result.create<Map<String, Map<String, Int>>>(all, com.intellij.openapi.util.ModificationTracker { index.getIndexModificationStamp(NAME, project) })
        }.getValue(clause)
    }
}
