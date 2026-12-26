package com.jonnyzzz.blood

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.targets
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo

/** Follows the names in some of Blood's packages, with its library next to them. It needs all of Blood, so the build has to be told where that is. */
class SourcesResolveTest : BasePlatformTestCase() {
    private val root: Path? = System.getProperty("blood.sources")?.let { Path.of(it) }?.takeIf { it.resolve("std").exists() }

    override fun shouldRunTest(): Boolean = root != null && super.shouldRunTest()

    fun testPackages() {
        val top = myFixture.tempDirFixture.findOrCreateDir("blood-sources")
        runWriteAction {
            for (file in Sources.files) {
                val path = file.relativeTo(root!!).toString()
                if (file.extension != "blood" || path.substringBefore('/') !in setOf("std", "pkg")) continue
                VfsUtil.createDirectoryIfMissing(top, path.substringBeforeLast('/')).createChildData(this, path.substringAfterLast('/')).setBinaryContent(file.readBytes())
            }
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val counts = sortedMapOf<String, IntArray>()
        val missed = mutableMapOf<String, MutableList<String>>()
        var number = 0
        val start = System.nanoTime()
        fun visit(file: VirtualFile) {
            if (file.isDirectory) return file.children.forEach(::visit)
            // Some of each package: all of them take minutes
            if (number++ % 8 != 0 || file.name == "package.blood") return
            val psi = PsiManager.getInstance(project).findFile(file)!!
            for (name in PsiTreeUtil.findChildrenOfType(psi, ReferenceElement::class.java)) {
                if (name.text in BloodWords.PRIMITIVES || name.text == "buf" || name.text == "simd" || PsiTreeUtil.findFirstParent(name) { it.elementType === BloodElements.ATTRIBUTE } != null) continue
                val before = back(name)
                val sort = when {
                    // The `sys` of `std.sys.Fs`, which only longer paths may declare
                    next(name).elementType === BloodTokens.DOT && name.text[0].isLowerCase() && targets(name).isEmpty() && isNamespace(name) -> "path"
                    before.elementType !== BloodTokens.DOT -> if (next(name).elementType === BloodTokens.COLON) "label" else "name"
                    BloodScope.isLeading(before!!) -> "variant"
                    else -> "member"
                }
                val count = counts.getOrPut(sort) { IntArray(3) }
                count[0]++
                val found = targets(name)
                if (found.isNotEmpty()) count[1]++
                if (found.size == 1) count[2]++
                if (found.isEmpty()) {
                    val text = psi.text
                    val offset = name.textRange.startOffset
                    val line = text.lastIndexOf('\n', offset) + 1
                    missed.getOrPut(sort) { mutableListOf() }.add("${file.name}: '${name.text}' in: ${text.substring(line).lineSequence().first().trim().take(130)}")
                }
            }
        }
        visit(top.findChild("pkg")!!)
        println("Checked $number files in ${(System.nanoTime() - start) / 1_000_000} ms")
        for ((sort, count) in counts) println("Checked ${count[0]} of $sort: %.1f%% lead to a declaration, %.1f%% to only one".format(100.0 * count[1] / count[0], 100.0 * count[2] / count[0]))
        for ((sort, all) in missed) if (sort != "path") all.shuffled(java.util.Random(1)).take(25).forEach { println("MISSED $sort $it") }
        counts.getValue("member").let { assertTrue("Only one: ${it.toList()}", 100.0 * it[2] / it[0] >= 97.0) }
        for ((sort, least) in LEAST) counts.getValue(sort).let { assertTrue("$sort: ${it.toList()}", 100.0 * it[1] / it[0] >= least) }
    }

    private fun isNamespace(name: ReferenceElement) = BloodScope.pathTo(name)?.let { path -> DeclarationIndex.containersIn(path.joinToString(".") { it.text }, project).isNotEmpty() } == true

    private companion object {
        /** The least share of names that has to resolve, in percent. */
        val LEAST = mapOf("name" to 99.5, "label" to 97.0, "variant" to 99.0, "member" to 97.5)
    }
}
