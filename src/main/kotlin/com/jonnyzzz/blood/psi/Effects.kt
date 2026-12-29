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

    private fun block(function: PsiElement, clause: String): PsiElement? {
        val sign = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.elementType === BloodTokens.KEYWORD && it.text == clause } ?: return null
        return next(sign)?.takeIf { it.elementType === BloodElements.BLOCK }
    }

    /** The last name of each path in the [clause]. */
    fun mentions(function: PsiElement, clause: String): List<ReferenceElement> =
        block(function, clause)?.children.orEmpty().filterIsInstance<ReferenceElement>().filter { next(it).elementType !== BloodTokens.DOT }

    fun declared(function: PsiElement, clause: String): List<NamedElement> = mentions(function, clause).flatMap(::targets).filter { it.kind.isType }

    /**
     * Those that the functions that [function] calls have, with the services it calls itself and the errors it raises.
     *
     * @param isMissing leaves out what the code handles or provides, and calls without a `?`, which may be handled later
     */
    fun inBody(function: PsiElement, clause: String, isMissing: Boolean = false): Set<NamedElement> {
        val found = LinkedHashSet<NamedElement>()
        val body = if (isMissing) BloodScope.body(function as? NamedElement ?: return found) ?: return found else function
        for (name in PsiTreeUtil.findChildrenOfType(body, ReferenceElement::class.java).asSequence().filter(::isCalled).take(MAX_CALLS)) {
            if (isMissing && (clause == "fails" && next(next(name)).elementType !== BloodTokens.QUESTION || isWithin(name, body, clause))) continue
            val target = targets(name).singleOrNull()?.takeIf { it.kind == Kind.FUNCTION && !BloodScope.isGuess(name) } ?: continue
            found += declared(target, clause)
            if (clause == "needs") generateSequence(target.parent) { it.parent }.firstOrNull { it is NamedElement && it.kind == Kind.SERVICE }?.let { found.add(it as NamedElement) }
        }
        if (clause == "fails") for (sign in PsiTreeUtil.collectElements(body) { it.elementType === BloodTokens.KEYWORD && it.text == "fail" }) {
            if (isMissing && isWithin(sign, body, clause)) continue
            val path = generateSequence(next(sign)) { next(it) }.takeWhile { it is ReferenceElement || it.elementType === BloodTokens.DOT }.toList()
            // The type of `fail Worse.A` is in front of the variant
            path.asReversed().filterIsInstance<ReferenceElement>().firstNotNullOfOrNull { name -> targets(name).firstOrNull { it.kind.isType } }?.let(found::add)
        }
        return found
    }

    private fun isCalled(name: PsiElement) = next(name).let { it.elementType === BloodElements.BLOCK && it!!.prevSibling === name && it.firstChild.elementType === BloodTokens.LPAREN }

    /** Whether a `try` handles its errors, a `provide` may have its services, or a closure runs it who knows where. */
    private fun isWithin(place: PsiElement, body: PsiElement, clause: String): Boolean = generateSequence(place) { it.parent }.takeWhile { it !== body }.any { part ->
        part.elementType === BloodElements.BLOCK && (Types.isClosure(part) || generateSequence(back(part)) { back(it) }.take(MAX_BEFORE).any { it.text == if (clause == "needs") "provide" else "try" })
    }

    /** What the code of [function] takes and its signature doesn't say. */
    fun missing(function: NamedElement, clause: String): List<NamedElement> {
        val declared = declared(function, clause).mapTo(HashSet()) { it.path }
        // A bundle or an alias may have any of them
        if (declared(function, clause).any { it.kind == Kind.BUNDLE || it.kind == Kind.TYPE_ALIAS }) return emptyList()
        return inBody(function, clause, true).filter { declared.add(it.path) }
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
