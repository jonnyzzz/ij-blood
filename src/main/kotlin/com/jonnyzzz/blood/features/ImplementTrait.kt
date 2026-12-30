package com.jonnyzzz.blood.features

import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.codeInsight.template.Template
import com.intellij.codeInsight.template.TemplateBuilderImpl
import com.intellij.codeInsight.template.TemplateEditingAdapter
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.TextExpression
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.ui.SimpleListCellRenderer
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.BloodWords
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.DeclarationIndex
import com.jonnyzzz.blood.psi.ImplElement
import com.jonnyzzz.blood.psi.Implementations
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.Paths
import com.jonnyzzz.blood.psi.Place
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.implementedTraitMention
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import com.jonnyzzz.blood.psi.targets

/** Writes an `impl` of the trait at the caret: asks for the type, and whether it goes to this file or to a new one. */
class ImplementTrait : IntentionAction {
    private var name = ""

    override fun getText(): String = "Implement trait '$name'"
    override fun getFamilyName(): String = "Implement trait"
    override fun startInWriteAction(): Boolean = false
    override fun generatePreview(project: Project, editor: Editor, file: PsiFile): IntentionPreviewInfo = IntentionPreviewInfo.EMPTY

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val trait = trait(file ?: return false, editor ?: return false) ?: return false
        name = trait.name ?: return false
        return true
    }

    private fun trait(file: PsiFile, editor: Editor): NamedElement? =
        (header(file, editor.caretModel.offset) as? NamedElement)?.takeIf { it.kind == Kind.TRAIT && it.name != null && Implementations.isInProject(it) }

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        val pointer = SmartPointerManager.createPointer(trait(file, editor) ?: return)
        val types = ProgressManager.getInstance().runProcessWithProgressSynchronously(
            ThrowableComputable<List<Choice>, RuntimeException> { runReadActionBlocking { pointer.element?.let(::types).orEmpty() } }, "Looking for Types", true, project,
        )
        choose("Implement $name for", types, editor, { it.name }, { it.place?.declaration?.container.orEmpty() }) { type ->
            choose("Implement $name for ${type.name}", listOf(false, true), editor, { if (it) "In a new file" else "In this file" }, { "" }) { isNew ->
                val trait = pointer.element
                if (trait != null) implement(project, trait, type, isNew)
            }
        }
    }

    private fun <T : Any> choose(title: String, all: List<T>, editor: Editor, name: (T) -> String, more: (T) -> String, action: (T) -> Unit) {
        JBPopupFactory.getInstance().createPopupChooserBuilder(all).setTitle(title).setMovable(true).setVisibleRowCount(12)
            .setNamerForFiltering(name).setRenderer(SimpleListCellRenderer.create { label, value, _ -> label.text = name(value) + more(value).let { if (it.isEmpty()) "" else "  ($it)" } })
            .setItemChosenCallback(action).createPopup().showInBestPositionFor(editor)
    }

    /** A type of the project, or without a [place] one that is a part of Blood. */
    internal class Choice(val name: String, val place: Place?)

    companion object {
        /** Those of the same file first, then of the same namespace. */
        internal fun types(trait: NamedElement): List<Choice> {
            val file = trait.containingFile.originalFile.virtualFile
            val namespace = Paths.namespace(trait)
            val found = DeclarationIndex.types(trait.project)
                .sortedWith(compareBy({ it.file != file }, { it.declaration.container != namespace }, { it.declaration.container }, { if (it.file == file) it.declaration.offset else 0 }, { it.declaration.name }))
            return found.map { Choice(it.declaration.name, it) } + BloodWords.PRIMITIVES.sorted().map { Choice(it, null) }
        }

        /** The caret goes to the first function without code. */
        internal fun implement(project: Project, trait: NamedElement, type: Choice, isNew: Boolean) {
            val file = trait.containingFile
            val (text, name) = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                ThrowableComputable<Pair<String, String>, RuntimeException> {
                    runReadActionBlocking { text(trait, type) to fileName(trait, type) }
                }, "Implementing the Trait", true, project,
            )
            WriteCommandAction.runWriteCommandAction(project, "Implement Trait", null, {
                val documents = PsiDocumentManager.getInstance(project)
                val target: PsiFile
                val start: Int
                if (isNew) {
                    val directory = file.originalFile.containingDirectory ?: return@runWriteCommandAction
                    val namespace = Paths.namespace(trait)
                    val head = if (namespace.isEmpty()) "" else "namespace ${namespaceText(trait)}\n\n"
                    var free = name
                    var number = 2
                    while (directory.findFile("$free.blood") != null) free = "$name${number++}"
                    target = directory.add(PsiFileFactory.getInstance(project).createFileFromText("$free.blood", BloodFileType, head + text + "\n")) as PsiFile
                    start = head.length
                } else {
                    target = file
                    val document = documents.getDocument(file) ?: return@runWriteCommandAction
                    val end = lastOf(trait).textRange.endOffset
                    document.insertString(end, "\n\n" + text)
                    documents.commitDocument(document)
                    start = end + 2
                }
                val editor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, target.virtualFile, start), true) ?: return@runWriteCommandAction
                documents.commitDocument(editor.document)
                val impl = PsiTreeUtil.getParentOfType(target.findElementAt(start), ImplElement::class.java, false) ?: return@runWriteCommandAction
                edit(project, editor, target, impl, impl.textRange.startOffset, parameters(trait))
            }, file)
        }

        /** The namespace as it is written, since a name in it may need its `r#`. */
        private fun namespaceText(trait: NamedElement): String =
            generateSequence<PsiElement>(trait) { it.prevSibling }.first { it.elementType === BloodElements.NAMESPACE }.text.removePrefix("namespace").trim().removeSuffix(";")

        /** The [trait], or the last of its `impl`s that follow. */
        private fun lastOf(trait: NamedElement): PsiElement {
            var last: PsiElement = trait
            while (true) last = next(last)?.takeIf { it is ImplElement && implementedTraitMention(it)?.let { mention -> plainName(mention.text) } == trait.name } ?: return last
        }

        private fun fileName(trait: NamedElement, type: Choice): String = snake(trait.name.orEmpty()) + "_for_" + snake(type.name)

        internal fun snake(name: String): String = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"), "_").lowercase()

        private fun parameters(owner: PsiElement): List<NamedElement> = owner.children.filterIsInstance<NamedElement>().filter { it.kind == Kind.TYPE_PARAMETER }

        internal fun text(trait: NamedElement, choice: Choice): String {
            val type = choice.place?.element(trait.manager)
            val own = type?.let(::parameters).orEmpty()
            val bounds = if (own.isEmpty()) "" else {
                val open = generateSequence(type!!.firstChild) { it.nextSibling }.first { it.elementType === BloodTokens.LT }
                // `T: Eq<u8>>` ends with one sign
                var angles = 0
                val end = generateSequence(open) { it.nextSibling }.first {
                    when (it.elementType) {
                        BloodTokens.LT -> angles++
                        BloodTokens.GT -> angles--
                        BloodTokens.GT_GT -> angles -= 2
                    }
                    angles <= 0 || it.nextSibling == null
                }
                Signatures.text(generateSequence(open) { it.nextSibling }.takeWhile { it !== end }.toList(), trait, emptyMap()) + end.text
            }
            val name = if (type == null) choice.name else Signatures.shortest(type, trait)
            fun arguments(parameters: List<NamedElement>) = if (parameters.isEmpty()) "" else parameters.joinToString(", ", "<", ">") { it.name.orEmpty() }
            val functions = Signatures.missing(trait, emptySet()).map { Signatures.text(it, trait, emptyMap()) }
            return "impl$bounds ${trait.nameIdentifier!!.text}${arguments(parameters(trait))} for $name${arguments(own)} {" + bodies(functions, trait.containingFile) + "}"
        }

        internal fun bodies(functions: List<String>, file: PsiFile): String {
            val indent = " ".repeat(CodeStyle.getIndentOptions(file).INDENT_SIZE)
            return functions.joinToString("\n") { "\n$indent$it {\n\n$indent}" } + if (functions.isEmpty()) "\n\n" else "\n"
        }

        /** The innermost trait or `impl` with [offset] in front of its braces. */
        internal fun header(file: PsiFile, offset: Int): PsiElement? {
            if (file !is BloodFile) return null
            for (leaf in listOfNotNull(file.findElementAt(offset), if (offset > 0) file.findElementAt(offset - 1) else null)) {
                val found = generateSequence(leaf) { it.parent }.takeWhile { it !is PsiFile }.firstOrNull { it is ImplElement || it.elementType === BloodElements.TRAIT } ?: continue
                val body = BloodScope.body(found) ?: continue
                if (offset <= body.textRange.startOffset) return found
            }
            return null
        }

        /** Lets one type what the [open] type parameters of the trait are, and goes to the first empty function behind [from]. */
        internal fun edit(project: Project, editor: Editor, file: PsiFile, impl: ImplElement, from: Int, open: List<NamedElement>) {
            val body = BloodScope.body(impl)?.children.orEmpty().firstOrNull { it is NamedElement && it.kind == Kind.FUNCTION && it.textRange.endOffset > from && isEmpty(it) }
            // Without functions, code goes between the braces of the `impl`
            val inside = BloodScope.body(body ?: impl)?.takeIf { '\n' in it.text }?.textRange?.startOffset?.let { editor.document.createRangeMarker(it + 1, it + 2) }
            fun finish() {
                if (editor.isDisposed) return
                if (inside != null && inside.isValid) {
                    val line = editor.document.getLineNumber(inside.startOffset) + 1
                    val at = editor.document.getLineStartOffset(line)
                    val indent = " ".repeat((if (body == null) 1 else 2) * CodeStyle.getIndentOptions(file).INDENT_SIZE)
                    WriteCommandAction.runWriteCommandAction(project, "Implement Trait", null, { editor.document.insertString(at, indent) }, file)
                    editor.caretModel.moveToOffset(at + indent.length)
                    inside.dispose()
                } else editor.caretModel.moveToOffset(impl.takeIf { it.isValid }?.textRange?.endOffset ?: editor.caretModel.offset)
                editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
            }
            val names = open.mapNotNull { it.name }
            if (names.isEmpty()) return finish()
            val builder = TemplateBuilderImpl(file)
            val seen = HashSet<String>()
            for ((index, mention) in PsiTreeUtil.findChildrenOfType(impl, ReferenceElement::class.java).withIndex()) {
                val name = plainName(mention.text)
                if (name !in names || back(mention).elementType === BloodTokens.DOT || targets(mention).any { it.kind == Kind.TYPE_PARAMETER }) continue
                if (seen.add(name)) builder.replaceElement(mention, name, TextExpression(name), true) else builder.replaceElement(mention, "$name$index", name, false)
            }
            val template = builder.buildInlineTemplate()
            editor.caretModel.moveToOffset(file.textRange.startOffset)
            TemplateManager.getInstance(project).startTemplate(editor, template, object : TemplateEditingAdapter() {
                override fun templateFinished(template: Template, brokenOff: Boolean) {
                    if (!brokenOff) ApplicationManager.getApplication().invokeLater({ finish() }, project.disposed)
                }
            })
        }

        private fun isEmpty(function: PsiElement): Boolean = BloodScope.body(function)?.let { it.children.isEmpty() && it.text.drop(1).dropLast(1).isBlank() } == true
    }
}

/** Adds to an `impl` the functions of its trait that it doesn't have. */
class ImplementMissing : IntentionAction {
    override fun getText(): String = "Implement missing functions"
    override fun getFamilyName(): String = text
    override fun startInWriteAction(): Boolean = true

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
        val impl = ImplementTrait.header(file ?: return false, editor?.caretModel?.offset ?: return false) as? ImplElement ?: return false
        return BloodScope.body(impl)?.lastChild.elementType === BloodTokens.RBRACE && missing(impl).isNotEmpty()
    }

    private fun trait(impl: ImplElement): NamedElement? = implementedTraitMention(impl)?.let(::targets)?.singleOrNull { it.kind == Kind.TRAIT }

    private fun missing(impl: ImplElement): List<NamedElement> {
        val has = BloodScope.body(impl)?.children.orEmpty().filterIsInstance<NamedElement>().mapNotNullTo(HashSet()) { it.name }
        return trait(impl)?.let { Signatures.missing(it, has) }.orEmpty()
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        val impl = ImplementTrait.header(file, editor.caretModel.offset) as? ImplElement ?: return
        val trait = trait(impl) ?: return
        val body = BloodScope.body(impl) ?: return
        val given = Signatures.arguments(impl)
        val meant = trait.children.filter { it is NamedElement && it.kind == Kind.TYPE_PARAMETER }.zip(given).toMap()
        val text = ImplementTrait.bodies(missing(impl).map { Signatures.text(it, impl, meant) }, file)
        // Behind the last function, or in place of the blanks in `{ }`
        val last = body.lastChild.prevSibling.let { if (it is PsiWhiteSpace) it.prevSibling else it }
        val start = last.textRange.endOffset
        val document = editor.document
        document.replaceString(start, body.lastChild.textRange.startOffset, if (last === body.firstChild) text else "\n$text")
        PsiDocumentManager.getInstance(project).commitDocument(document)
        if (!impl.isValid || IntentionPreviewUtils.isIntentionPreviewActive()) return
        ImplementTrait.edit(project, editor, file, impl, start, emptyList())
    }
}

/** Signatures of a trait's functions, as an `impl` somewhere else has to have them. */
internal object Signatures {
    /** Blocks that belong to a signature, and aren't the code of a function. */
    private val CLAUSES = setOf("fails", "needs", "from", "where", "requires", "ensures")

    /** What the [trait] has no code for, without those that it [has]. */
    fun missing(trait: NamedElement, has: Set<String>): List<NamedElement> =
        BloodScope.body(trait)?.children.orEmpty().filterIsInstance<NamedElement>().filter { it.kind == Kind.FUNCTION && it.name != null && it.name !in has && !hasCode(it) }

    private fun hasCode(function: NamedElement): Boolean = generateSequence(function.firstChild) { it.nextSibling }.any { isCode(it) || it.elementType === BloodTokens.EQ }

    private fun isCode(part: PsiElement): Boolean = part.elementType === BloodElements.BLOCK && part.firstChild.elementType === BloodTokens.LBRACE && back(part)?.text !in CLAUSES

    /** What is in the `<..>` behind the trait of an `impl`. */
    fun arguments(impl: ImplElement): List<String> {
        val open = next(implementedTraitMention(impl))?.takeIf { it.elementType === BloodTokens.LT } ?: return emptyList()
        val found = arrayListOf(StringBuilder())
        var angles = 0
        for (part in generateSequence(open) { it.nextSibling }) {
            when (part.elementType) {
                BloodTokens.LT -> if (angles++ == 0) continue
                BloodTokens.GT -> if (--angles == 0) break
                BloodTokens.GT_GT -> {
                    angles -= 2
                    if (angles <= 0) { found.last().append('>'); break }
                }
                BloodTokens.COMMA -> if (angles == 1) { found.add(StringBuilder()); continue }
            }
            found.last().append(part.text)
        }
        return found.map { it.trim().toString() }
    }

    /**
     * The signature of [function] for code at [place]. Blood wants no `from` and no default values there. The type parameters of the trait
     * are what [meant] says.
     */
    fun text(function: NamedElement, place: PsiElement, meant: Map<PsiElement, String>): String {
        val parts = ArrayList<PsiElement>()
        val start = generateSequence(function.firstChild) { it.nextSibling }.firstOrNull { it.text == "fn" } ?: return ""
        var part: PsiElement? = start
        while (part != null && !isCode(part) && part.elementType !== BloodTokens.SEMICOLON) {
            if (part.text == "from" && next(part).elementType === BloodElements.BLOCK) part = next(part) else parts.add(part)
            part = part?.nextSibling
        }
        return text(parts, place, meant)
    }

    fun text(parts: List<PsiElement>, place: PsiElement, meant: Map<PsiElement, String>): String {
        val text = StringBuilder()
        fun add(element: PsiElement) {
            when {
                element is PsiComment || element.elementType === BloodTokens.DOC_COMMENT -> Unit
                element is PsiWhiteSpace -> text.append(if ('\n' in element.text) "\n" else " ")
                element is ReferenceElement && back(element).elementType !== BloodTokens.DOT -> text.append(name(element, place, meant))
                element.elementType === BloodElements.PARAMETERS -> withoutDefaults(element).forEach(::add)
                element.firstChild == null || element is ReferenceElement -> text.append(element.text)
                else -> generateSequence(element.firstChild) { it.nextSibling }.forEach(::add)
            }
        }
        parts.forEach(::add)
        // One line, also if the trait has a line for each parameter
        return text.trim().replace(Regex("([(<{\\[]) *\\n\\s*"), "$1").replace(Regex(",?\\s*\\n\\s*(?=[)>\\]])"), "").replace(Regex("\\s+"), " ")
    }

    private fun withoutDefaults(parameters: PsiElement): List<PsiElement> {
        val kept = ArrayList<PsiElement>()
        var part = parameters.firstChild
        while (part != null) {
            if (part.elementType === BloodTokens.EQ) {
                while (kept.lastOrNull() is PsiWhiteSpace) kept.removeLast()
                // Up to the next `, name:`, since a value may have commas too
                while (part != null && part.elementType !== BloodTokens.RPAREN && !(part.elementType === BloodTokens.COMMA && isParameter(next(part)))) part = part.nextSibling
                continue
            }
            kept.add(part)
            part = part.nextSibling
        }
        return kept
    }

    private fun isParameter(start: PsiElement?): Boolean {
        val pattern = generateSequence(start) { next(it) }.firstOrNull { it.elementType !== BloodTokens.KEYWORD } ?: return true
        return pattern.elementType === BloodTokens.RPAREN || pattern.elementType === BloodElements.PATTERN && next(pattern).elementType === BloodTokens.COLON
    }

    private fun name(mention: ReferenceElement, place: PsiElement, meant: Map<PsiElement, String>): String {
        val found = targets(mention)
        found.firstNotNullOfOrNull { meant[it] }?.let { return it }
        val target = found.firstOrNull()?.takeIf { it.kind != Kind.TYPE_PARAMETER && it.kind != Kind.BINDING } ?: return mention.text
        if (target.containingFile == place.containingFile && Paths.namespace(target) == Paths.namespace(place)) return mention.text
        return if (means(listOf(plainName(mention.text)), target, place)) mention.text else shortest(target, place)
    }

    /** The shortest path that means [target] in code at [place]. */
    fun shortest(target: NamedElement, place: PsiElement): String {
        val path = if (target.kind == Kind.NAMESPACE) target.name.orEmpty() else target.path
        val names = path.split('.')
        return names.indices.reversed().map { names.drop(it) }.firstOrNull { means(it, target, place) }?.joinToString(".") ?: path
    }

    private fun means(path: List<String>, target: NamedElement, place: PsiElement): Boolean =
        BloodScope.byPath(path, place).any { it === target || it.kind == target.kind && it.path == target.path } && path.joinToString(".").let { short ->
            // The IDE also looks in the namespaces around, and the compiler doesn't
            short == target.path || Paths.join(Paths.namespace(place), short) == target.path || DeclarationIndex.prelude(place.project).any { it.declaration.name == path.first() }
        }
}
