package com.jonnyzzz.blood.features

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.execution.ExecutionException
import com.intellij.icons.AllIcons
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.tool.Toolchain
import java.nio.file.Path

/** Blood's own packages, as the installed `blood` lists them. */
@Service
class Catalog {
    class Listed(val name: String, val summary: String, val caps: List<String>)

    @Volatile var packages: List<Listed> = emptyList()
    @Volatile private var from: Path? = null

    /** Not for the thread of the editor: this runs `blood`. */
    fun load(file: VirtualFile) {
        val command = Toolchain.find() ?: return
        if (from == command) return
        val output = try {
            Toolchain.run(command, file.parent.toNioPath(), listOf("pkg", "search", "--json"), 10_000)
        } catch (_: ExecutionException) {
            return
        }
        packages = parse(output.stdout).ifEmpty { return }
        from = command
    }

    companion object {
        val instance: Catalog get() = service()

        fun parse(output: String): List<Listed> = try {
            JsonParser.parseString(output).takeIf { it.isJsonObject }?.asJsonObject?.getAsJsonArray("packages")?.map { it.asJsonObject }?.map { found ->
                Listed(found["name"].asString, found["summary"]?.asString.orEmpty(), found.getAsJsonArray("caps")?.map { it.asString }.orEmpty())
            }.orEmpty()
        } catch (_: JsonParseException) {
            emptyList()
        } catch (_: RuntimeException) {
            // Another version of Blood may write something else
            emptyList()
        }
    }
}

/** Completes a `package.blood` or a `workspace.blood`, which has a few fixed fields. */
internal object PackageCompletion {
    private const val MAX_STEPS = 5_000
    private val DEPENDENCIES = setOf("deps", "test_deps")
    private val CAPS = listOf("Clock", "Db", "Env", "Fs", "Net", "Process", "Random", "Scheduler", "Stdio", "Tty")
    private val LISTS = setOf("deps", "test_deps", "caps", "test_caps", "grants", "ffi", "batches", "unloaded", "members", "via", "marks", "include", "exclude", "allow_callbacks")
    private val BARE = setOf("source", "trust", "windows", "allow_ffi")

    /** As in Blood's `docs/guide/packages.md`. */
    private val FIELDS = mapOf(
        "Package" to listOf("name", "version", "entry", "src", "toolchain", "deps", "test_deps", "caps", "test_caps", "grants", "ffi", "batches", "unloaded", "windows"),
        "Workspace" to listOf("members", "grants", "toolchain", "default"),
        "Dep" to listOf("name", "source", "caps", "allow_ffi", "allow_callbacks"),
        "Grant" to listOf("via", "caps", "allow_ffi", "allow_callbacks"),
        "Batch" to listOf("name", "marks", "include", "exclude"),
        "Windows" to listOf("icon", "product", "description", "company", "copyright"),
        "Path" to listOf("path"),
        "Git" to listOf("url", "tag", "branch", "rev", "path"),
    )
    private val ITEMS = mapOf("grants" to "Grant { via: [], caps: [] }", "batches" to "Batch { name: \"\" }")

    fun isPackage(name: String): Boolean = name == "package.blood" || name == "workspace.blood"

    /** @property owner such as `Dep`. @property field whose value goes here, or `null` for a field. */
    private class Slot(val owner: String?, val field: String?, val isInList: Boolean, val used: Set<String>)

    fun fill(position: PsiElement, name: String, result: CompletionResultSet) {
        val literal = PsiTreeUtil.findFirstParent(position) { it.elementType === BloodElements.STRING_LITERAL }
        val slot = slot(literal ?: position) ?: return
        val project = position.project
        if (literal != null) {
            if (slot.field == "entry") for (place in DeclarationIndex.named("main", GlobalSearchScope.projectScope(project)) { it.kind == Kind.FUNCTION }) result.addElement(LookupElementBuilder.create("${place.declaration.container}.main").withIcon(Kind.FUNCTION.icon))
            if (slot.owner == "Dep" && slot.field == "name" || slot.field == "via") for (listed in Catalog.instance.packages) result.addElement(LookupElementBuilder.create(listed.name).withTypeText(listed.summary, true).withIcon(AllIcons.Nodes.Library))
            return
        }
        val owner = slot.owner
        if (owner == null) {
            val root = if (name == "package.blood") "Package" else "Workspace"
            if (slot.used.isEmpty()) result.addElement(LookupElementBuilder.create(root).withTailText(" { }", true).withInsertHandler { context, _ ->
                context.document.insertString(context.tailOffset, if (root == "Package") " {\n    name: \"\"\n}" else " {\n    members: [\"\"]\n}")
                context.editor.caretModel.moveToOffset(context.document.charsSequence.indexOf("\"\"", context.startOffset) + 1)
            })
            return
        }
        val field = slot.field
        if (field == null) {
            for (found in FIELDS[owner].orEmpty()) if (found !in slot.used) result.addElement(LookupElementBuilder.create(found).withIcon(Kind.FIELD.icon).withInsertHandler { context, _ ->
                val value = if (found in LISTS) "[]" else if (found in BARE) "" else "\"\""
                context.document.insertString(context.tailOffset, ": $value")
                context.editor.caretModel.moveToOffset(context.tailOffset - if (value.isEmpty()) 0 else 1)
                AutoPopupController.getInstance(project).scheduleAutoPopup(context.editor)
            })
            return
        }
        val isBehindDot = PsiTreeUtil.prevVisibleLeaf(position).elementType === BloodTokens.DOT
        fun variant(name: String, rest: String = "") = result.addElement(LookupElementBuilder.create(if (isBehindDot) name else ".$name").withLookupString(name).withTailText(rest, true).withIcon(Kind.VARIANT.icon).withInsertHandler { context, _ ->
            val end = context.tailOffset
            context.document.insertString(end, rest)
            context.editor.caretModel.moveToOffset(if (rest.isEmpty()) end else end + rest.indexOf('"') + 1)
        })
        when {
            field == "source" -> { variant("Blood"); variant("Path", " { path: \"\" }"); variant("Git", " { url: \"\" }") }
            field == "caps" || field == "test_caps" -> if (slot.isInList) CAPS.filter { it !in slot.used }.forEach { variant(it) }
            field == "allow_ffi" -> listOf("true", "false").forEach { result.addElement(LookupElementBuilder.create(it).bold()) }
            isBehindDot || !slot.isInList -> {}
            field in DEPENDENCIES -> {
                val there = Regex("name:\\s*\"([^\"]*)\"").findAll(position.containingFile.text).mapTo(HashSet()) { it.groupValues[1] }
                for (listed in Catalog.instance.packages) if (listed.name !in there) {
                    val caps = if (listed.caps.isEmpty()) "" else listed.caps.joinToString(", ", ", caps: [", "]") { ".$it" }
                    val text = "Dep { name: \"${listed.name}\", source: .Blood$caps }"
                    result.addElement(LookupElementBuilder.create(listed.name).withLookupString("Dep").withTypeText(listed.summary, true).withIcon(AllIcons.Nodes.Library).withInsertHandler { context, _ -> context.document.replaceString(context.startOffset, context.tailOffset, text) })
                }
                item("Dep { name: \"\" }", result)
            }
            else -> ITEMS[field]?.let { item(it, result) }
        }
    }

    private fun item(text: String, result: CompletionResultSet) = result.addElement(LookupElementBuilder.create(text.substringBefore(' ')).withTailText(" { }", true).withInsertHandler { context, _ ->
        context.document.replaceString(context.startOffset, context.tailOffset, text)
        context.editor.caretModel.moveToOffset(context.startOffset + text.indexOfFirst { it == '[' || it == '"' } + 1)
    })

    /** Goes by the tokens in front, since such a file is no code for the parser. */
    private fun slot(start: PsiElement): Slot? {
        var leaf = PsiTreeUtil.prevVisibleLeaf(start)
        // The dot of `.Blood`
        if (leaf.elementType === BloodTokens.DOT) leaf = PsiTreeUtil.prevVisibleLeaf(leaf!!)
        var depth = 0
        var steps = 0
        var field: String? = null
        var isInList = false
        val used = HashSet<String>()
        val inList = HashSet<String>()
        if (leaf.elementType === BloodTokens.COLON) field = PsiTreeUtil.prevVisibleLeaf(leaf!!)?.text
        while (leaf != null && steps++ < MAX_STEPS) {
            val before = PsiTreeUtil.prevVisibleLeaf(leaf)
            when (leaf.elementType) {
                BloodTokens.RBRACE, BloodTokens.RBRACKET -> depth++
                BloodTokens.LBRACKET -> if (depth > 0) depth-- else if (before.elementType === BloodTokens.COLON) {
                    field = PsiTreeUtil.prevVisibleLeaf(before!!)?.text
                    isInList = true
                } else return null
                BloodTokens.LBRACE -> if (depth-- == 0) {
                    behind(start, used)
                    return before?.takeIf { it.elementType === BloodTokens.IDENTIFIER }?.let { Slot(it.text, field, isInList, if (isInList) inList else used) }
                }
                BloodTokens.COLON -> if (depth == 0) before?.let { used.add(it.text) }
                BloodTokens.IDENTIFIER -> if (depth == 0 && !isInList) inList.add(leaf.text)
            }
            if (depth == 0 && leaf.elementType === BloodTokens.IDENTIFIER && before == null) used.add(leaf.text)
            leaf = before
        }
        return if (steps < MAX_STEPS) Slot(null, null, false, used + inList) else null
    }

    /** The fields behind the caret are there too. */
    private fun behind(start: PsiElement, used: MutableSet<String>) {
        var depth = 0
        for (leaf in generateSequence(PsiTreeUtil.nextVisibleLeaf(start)) { PsiTreeUtil.nextVisibleLeaf(it) }.take(MAX_STEPS)) when (leaf.elementType) {
            BloodTokens.LBRACE, BloodTokens.LBRACKET -> depth++
            BloodTokens.RBRACE, BloodTokens.RBRACKET -> if (depth-- == 0) return
            BloodTokens.COLON -> if (depth == 0) PsiTreeUtil.prevVisibleLeaf(leaf)?.let { used.add(it.text) }
        }
    }
}
