package com.jonnyzzz.blood.psi

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.openapi.util.ModificationTracker
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.DefaultFileTypeSpecificInputFilter
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexExtension
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.DataInputOutputUtil
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.IOUtil
import com.intellij.util.io.KeyDescriptor
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFileType
import java.io.DataInput
import java.io.DataOutput
import java.util.TreeSet

/**
 * A declaration, with all that choosing between those of the same name takes. A big project declares a name such as
 * `new` in hundreds of files, so none of them may be parsed for that.
 *
 * @property container see [NamedElement.container]
 * @property isPrelude whether all code can use it without its path
 * @property isInImpl whether an `impl` has it, whose type may be from another namespace
 */
data class Declaration(val name: String, val offset: Int, val kind: Kind, val container: String, val isPrelude: Boolean, val isInImpl: Boolean)

class Place(val file: VirtualFile, val declaration: Declaration) {
    fun element(manager: PsiManager): NamedElement? {
        if (!file.isValid) return null
        val source = manager.findFile(file) ?: return null
        return PsiTreeUtil.getParentOfType(source.findElementAt(declaration.offset), NamedElement::class.java)
            ?.takeIf { it.kind == declaration.kind && it.textOffset == declaration.offset }
    }
}

/** Where each file declares each name, by the name, by the whole path, and by the path of what has it. */
class DeclarationIndex : FileBasedIndexExtension<String, List<Declaration>>() {
    override fun getName(): ID<String, List<Declaration>> = NAME
    override fun getVersion(): Int = 7
    override fun dependsOnFileContent(): Boolean = true
    override fun getInputFilter(): FileBasedIndex.InputFilter = DefaultFileTypeSpecificInputFilter(BloodFileType)
    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE

    override fun getValueExternalizer(): DataExternalizer<List<Declaration>> = object : DataExternalizer<List<Declaration>> {
        override fun save(out: DataOutput, value: List<Declaration>) = DataInputOutputUtil.writeSeq(out, value) {
            IOUtil.writeUTF(out, it.name)
            DataInputOutputUtil.writeINT(out, it.offset)
            out.writeByte(it.kind.ordinal)
            out.writeByte((if (it.isPrelude) 1 else 0) + (if (it.isInImpl) 2 else 0))
            IOUtil.writeUTF(out, it.container)
        }

        override fun read(input: DataInput): List<Declaration> = DataInputOutputUtil.readSeq(input) {
            val name = IOUtil.readUTF(input)
            val offset = DataInputOutputUtil.readINT(input)
            val kind = Kind.entries[input.readByte().toInt()]
            val flags = input.readByte().toInt()
            Declaration(name, offset, kind, IOUtil.readUTF(input), flags and 1 != 0, flags and 2 != 0)
        }
    }

    override fun getIndexer(): DataIndexer<String, List<Declaration>, FileContent> = DataIndexer { content ->
        val found = HashMap<String, MutableList<Declaration>>()
        for (element in PsiTreeUtil.findChildrenOfType(content.psiFile, NamedElement::class.java)) {
            if (element.kind.isLocal) continue
            val name = element.name?.takeIf { it.length < MAX_NAME } ?: continue
            val isInImpl = element.parent?.parent.elementType === BloodElements.IMPL
            // Each declaration has it in its value and in its keys
            if (element.container.length > MAX_CONTAINER) continue
            val declaration = Declaration(name, element.textOffset, element.kind, element.container, element.attribute("prelude") != null, isInImpl)
            fun add(key: String) {
                found.getOrPut(key) { ArrayList(1) }.add(declaration)
            }
            // Code can't mention a test
            if (element.kind == Kind.TEST) {
                add(TESTS + Paths.join(declaration.container, name))
                continue
            }
            add(name)
            if (element.kind == Kind.NAMESPACE) add(PATH + name) else {
                add(PATH + Paths.join(declaration.container, name))
                add(MEMBERS + declaration.container)
                if (declaration.isPrelude) add(PRELUDE)
                if (declaration.kind == Kind.SERVICE || declaration.kind == Kind.BUNDLE) add(SERVICES)
                if (isInImpl) add(IMPLEMENTED + declaration.container.substringAfterLast('.'))
            }
        }
        found
    }

    companion object {
        val NAME: ID<String, List<Declaration>> = ID.create("com.jonnyzzz.blood.declarations")

        // No name starts with these
        private const val PATH = "="
        private const val MEMBERS = "@"
        private const val IMPLEMENTED = "+"
        private const val PRELUDE = "*"
        private const val TESTS = "#"
        private const val SERVICES = "%"
        private const val MAX_NAME = 500
        private const val MAX_CONTAINER = 2_000

        private fun places(key: String, scope: GlobalSearchScope, accepts: (Declaration) -> Boolean): List<Place> {
            val places = mutableListOf<Place>()
            FileBasedIndex.getInstance().processValues(NAME, key, null, { file, found ->
                found.filter(accepts).mapTo(places) { Place(file, it) }
                true
            }, scope)
            return places
        }

        fun named(name: String, scope: GlobalSearchScope, accepts: (Declaration) -> Boolean = { true }): List<Place> = places(name, scope, accepts)

        fun at(path: String, project: Project): List<Place> = places(PATH + path, GlobalSearchScope.allScope(project)) { true }

        /** The tests that `blood` calls [path]. */
        fun tests(path: String, project: Project): List<Place> = places(TESTS + path, GlobalSearchScope.allScope(project)) { true }

        /** What the type or the namespace at [path] has. */
        fun members(path: String, project: Project): List<Place> = places(MEMBERS + path, GlobalSearchScope.allScope(project)) { true }

        /** What the `impl`s for a type with this name have, wherever they are. */
        fun implemented(type: String, project: Project): List<Place> = places(IMPLEMENTED + type, GlobalSearchScope.allScope(project)) { true }

        /** What the `impl`s for the type at [path] have, without those that are clearly for another type with its name. */
        fun implementedFor(path: String, project: Project, accepts: (Declaration) -> Boolean = { true }): List<Place> {
            val type = path.substringAfterLast('.')
            val isForOther = HashMap<String, Boolean>()
            return implemented(type, project).filter { place ->
                accepts(place.declaration) && !isForOther.getOrPut(place.declaration.container) {
                    // The nearest one around the `impl` is meant
                    val meant = generateSequence(Paths.parent(place.declaration.container)) { if (it.isEmpty()) null else Paths.parent(it) }
                        .map { Paths.join(it, type) }.firstOrNull { candidate -> at(candidate, project).any { it.declaration.kind.isType } }
                    meant != null && meant != path
                }
            }
        }

        fun prelude(project: Project): List<Place> = CachedValuesManager.getManager(project).getCachedValue(project) {
            CachedValueProvider.Result.create(places(PRELUDE, GlobalSearchScope.allScope(project)) { true }, tracker(project))
        }

        /** All that `needs { .. }` may have, of the project and its libraries. */
        fun services(project: Project): List<Place> = CachedValuesManager.getManager(project).getCachedValue(project) {
            CachedValueProvider.Result.create(places(SERVICES, GlobalSearchScope.allScope(project)) { true }, tracker(project))
        }

        fun find(name: String, project: Project, scope: GlobalSearchScope, accepts: (Declaration) -> Boolean): List<NamedElement> {
            val manager = PsiManager.getInstance(project)
            return places(name, scope, accepts).mapNotNull { it.element(manager) }
        }

        /** The traits of the project, and those that any code can mention or that are right in `std`. */
        fun traits(project: Project): Set<Place> {
            val shared = (prelude(project) + members("std", project)).filter { it.declaration.kind == Kind.TRAIT }
            val scope = GlobalSearchScope.projectScope(project)
            val names = ArrayList<String>()
            FileBasedIndex.getInstance().processAllKeys(NAME, { if (isName(it) && it[0].isUpperCase()) names.add(it); true }, scope, null)
            return names.flatMap { name ->
                ProgressManager.checkCanceled()
                places(name, scope) { it.kind == Kind.TRAIT }
            }.plus(shared).distinctBy { it.file to it.declaration.offset }.toSet()
        }

        fun isName(key: String): Boolean = key.isNotEmpty() && key[0] !in "=@+*#%"

        /** The names in the namespaces and types right below [path], such as `text` for `std`. */
        fun containersIn(path: String, project: Project): Set<String> {
            val all = CachedValuesManager.getManager(project).getCachedValue(project) {
                val found = TreeSet<String>()
                val index = FileBasedIndex.getInstance()
                index.processAllKeys(NAME, { key -> if (key.startsWith(MEMBERS)) found.add(key.drop(1)); true }, GlobalSearchScope.allScope(project), null)
                // The index keeps the keys of deleted files
                found.removeIf { index.getContainingFiles(NAME, MEMBERS + it, GlobalSearchScope.allScope(project)).isEmpty() }
                CachedValueProvider.Result.create(found, tracker(project))
            }
            val prefix = if (path.isEmpty()) "" else "$path."
            return all.tailSet(prefix).asSequence().takeWhile { it.startsWith(prefix) }.map { it.substring(prefix.length).substringBefore('.') }.filter { it.isNotEmpty() }.toSet()
        }

        /** The files with code in the namespace at [path] or in one below it. */
        fun filesIn(path: String, project: Project): Set<VirtualFile> {
            val files = at(path, project).filter { it.declaration.kind == Kind.NAMESPACE }.mapTo(HashSet()) { it.file }
            for (name in containersIn(path, project)) files += filesIn(Paths.join(path, name), project)
            return files
        }

        /** Changes with the declarations of the project, and not with the rest of the code. */
        fun tracker(project: Project) = ModificationTracker { FileBasedIndex.getInstance().getIndexModificationStamp(NAME, project) }

        /** Those in the same file, or else in the nearest folder, since a repository may have a `main` for each of its programs. */
        fun nearest(places: List<Place>, from: PsiElement): List<Place> {
            if (places.size < 2) return places
            val file = from.containingFile?.originalFile?.virtualFile ?: return places
            places.filter { it.file == file }.let { if (it.isNotEmpty()) return it }
            for (folder in generateSequence(file.parent) { it.parent }) places.filter { VfsUtilCore.isAncestor(folder, it.file, true) }.let { if (it.isNotEmpty()) return it }
            return places
        }
    }
}
