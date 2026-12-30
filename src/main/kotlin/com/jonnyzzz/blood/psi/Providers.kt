package com.jonnyzzz.blood.psi

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.DefaultFileTypeSpecificInputFilter
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexExtension
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.DataInputOutputUtil
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodTokens
import java.io.DataInput
import java.io.DataOutput

/**
 * What gives code a service: the layers that implement it, the bundles that have those, and each `provide { .. }` with one of them.
 *
 * @property sites the mentions in `provide { .. }`, one for each of these
 * @property isCut whether there are more sites than these
 */
class Providers(val layers: List<NamedElement>, val bundles: List<NamedElement>, val sites: List<ReferenceElement>, val isCut: Boolean) {
    companion object {
        const val MAX_SITES = 200
        private const val MAX_READ = 5_000

        /** `layer Host = { A, B }` is the same as with the word `bundle`. */
        fun isBundle(provider: NamedElement): Boolean = provider.kind == Kind.BUNDLE || provider.kind == Kind.LAYER && ProviderIndex.parts(provider) != null

        /** For a service, a layer or a bundle. The sites are those of the project, and those near [from] come first. */
        fun of(start: NamedElement, from: PsiElement): Providers {
            val all = GlobalSearchScope.allScope(start.project)
            val seen = linkedSetOf(start)
            val waiting = ArrayDeque(listOf(start))
            while (waiting.isNotEmpty()) {
                val next = waiting.removeFirst()
                val users = mentions(if (next.kind == Kind.SERVICE) ProviderIndex.LAYER else ProviderIndex.BUNDLE, listOf(next), all)
                for (mention in users.take(MAX_READ)) PsiTreeUtil.getParentOfType(mention, NamedElement::class.java)?.let { if (seen.add(it)) waiting.add(it) }
            }
            val sites = LinkedHashMap<PsiElement, ReferenceElement>()
            var isCut = false
            val near = from.containingFile.originalFile.virtualFile
            // Other layers may have the same name, so their mentions are read too
            var read = 0
            for (mention in candidates(ProviderIndex.PROVIDE, seen, GlobalSearchScope.projectScope(start.project), near)) {
                if (read++ == MAX_READ) {
                    isCut = true
                    break
                }
                if (targets(mention).none(seen::contains) || start.kind == Kind.SERVICE && pinned(mention)?.let { start !in it } == true) continue
                if (sites.size == MAX_SITES && mention.parent !in sites) {
                    isCut = true
                    break
                }
                // `provide { Service = Layer }` mentions two of them
                sites.putIfAbsent(mention.parent, mention)
            }
            val others = seen.drop(1)
            return Providers(others.filterNot(::isBundle), others.filter(::isBundle), sites.values.toList(), isCut)
        }

        /** The service that `provide { Service = Layer }` takes the layer for, and no other that it has. */
        private fun pinned(layer: ReferenceElement): List<NamedElement>? {
            val sign = back(BloodScope.pathTo(layer)?.first() ?: return null)?.takeIf { it.elementType === BloodTokens.EQ } ?: return null
            return targets(back(sign))
        }

        /** The layers of a [service], also those that take all functions from it. */
        fun layers(service: NamedElement, scope: GlobalSearchScope): List<NamedElement> =
            mentions(ProviderIndex.LAYER, listOf(service), scope).mapNotNull { PsiTreeUtil.getParentOfType(it, NamedElement::class.java) }.distinct().toList()

        /** One file after the other, since a name may be in thousands. */
        private fun mentions(role: String, wanted: Collection<NamedElement>, scope: GlobalSearchScope): Sequence<ReferenceElement> = candidates(role, wanted, scope, null).filter { mention -> targets(mention).any(wanted::contains) }

        private fun candidates(role: String, wanted: Collection<NamedElement>, scope: GlobalSearchScope, near: VirtualFile?): Sequence<ReferenceElement> {
            val places = HashMap<VirtualFile, MutableSet<Int>>()
            for (key in wanted.flatMapTo(HashSet()) { ProviderIndex.keys(it) }) {
                FileBasedIndex.getInstance().processValues(ProviderIndex.NAME, role + key, null, { file, offsets -> places.getOrPut(file) { sortedSetOf() }.addAll(offsets); true }, scope)
            }
            val depths = places.keys.associateWith { commonDepth(it, near) }
            val manager = PsiManager.getInstance(wanted.first().project)
            return places.keys.sortedWith(compareByDescending<VirtualFile> { depths[it] }.thenBy { it.path }).asSequence().flatMap { file ->
                ProgressManager.checkCanceled()
                val source = manager.findFile(file)
                places.getValue(file).asSequence().mapNotNull { PsiTreeUtil.getParentOfType(source?.findElementAt(it), ReferenceElement::class.java) }
            }
        }

        /** How deep the folder is that has both files. */
        private fun commonDepth(file: VirtualFile, near: VirtualFile?): Int {
            if (near == null) return 0
            if (file == near) return Int.MAX_VALUE
            return VfsUtilCore.getCommonAncestor(file, near)?.let { folder -> generateSequence(folder) { it.parent }.count() } ?: 0
        }
    }
}

/** Where each file mentions a service behind a `layer`, or a layer in a `bundle` or a `provide`. */
class ProviderIndex : FileBasedIndexExtension<String, List<Int>>() {
    override fun getName(): ID<String, List<Int>> = NAME
    override fun getVersion(): Int = 1
    override fun dependsOnFileContent(): Boolean = true
    override fun getInputFilter(): FileBasedIndex.InputFilter = DefaultFileTypeSpecificInputFilter(BloodFileType)
    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE

    override fun getValueExternalizer(): DataExternalizer<List<Int>> = object : DataExternalizer<List<Int>> {
        override fun save(out: DataOutput, value: List<Int>) = DataInputOutputUtil.writeSeq(out, value) { DataInputOutputUtil.writeINT(out, it) }
        override fun read(input: DataInput): List<Int> = DataInputOutputUtil.readSeq(input) { DataInputOutputUtil.readINT(input) }
    }

    override fun getIndexer(): DataIndexer<String, List<Int>, FileContent> = DataIndexer { content ->
        val found = HashMap<String, MutableList<Int>>()
        fun add(role: String, mentions: List<PsiElement>) {
            for (mention in mentions) if (mention is ReferenceElement && next(mention).elementType !== BloodTokens.DOT) {
                val owner = back(mention).takeIf { it.elementType === BloodTokens.DOT }?.let(::back) as? ReferenceElement
                val key = key(plainName(mention.text), owner?.let { plainName(it.text) }.orEmpty())
                if (key.length < MAX_KEY) found.getOrPut(role + key) { ArrayList(1) }.add(mention.textRange.startOffset)
            }
        }
        for (block in PsiTreeUtil.findChildrenOfType(content.psiFile, PsiElement::class.java)) when (block.elementType) {
            BloodElements.LAYER -> {
                add(LAYER, Implementations.contracts(block))
                parts(block)?.let { add(BUNDLE, it.children.toList()) }
            }
            BloodElements.BLOCK -> if (block.firstChild.elementType === BloodTokens.LBRACE) {
                if (block.parent.elementType === BloodElements.BUNDLE) add(BUNDLE, block.children.toList())
                else if (isProvide(block)) add(PROVIDE, block.children.toList())
            }
        }
        found
    }

    companion object {
        val NAME: ID<String, List<Int>> = ID.create("com.jonnyzzz.blood.providers")
        const val LAYER = "layer "
        const val BUNDLE = "bundle "
        const val PROVIDE = "provide "
        private const val MAX_KEY = 1_000

        /** Many services have a layer `Live`, so the service in front of it belongs to the key. Code can leave out only the namespace. */
        private fun key(name: String, owner: String): String = if (owner.firstOrNull()?.isUpperCase() == true) "$owner.$name" else name

        /** A namespace may start with a capital letter too, and code in it leaves that out. */
        fun keys(target: NamedElement): Set<String> = target.name.orEmpty().let { setOf(it, key(it, target.container.substringAfterLast('.'))) }

        /** The braces of `layer Host = { A, B }`. */
        fun parts(layer: PsiElement): PsiElement? = layer.children.firstOrNull { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LBRACE && back(it).elementType === BloodTokens.EQ }

        fun isProvide(block: PsiElement): Boolean = back(block).let { it.elementType === BloodTokens.KEYWORD && it!!.text == "provide" }
    }
}
