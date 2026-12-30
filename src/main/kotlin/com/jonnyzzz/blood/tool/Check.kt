package com.jonnyzzz.blood.tool

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.highlighting.HighlightErrorFilter
import com.intellij.execution.ExecutionException
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.EditorNotifications
import com.jonnyzzz.blood.BloodElements
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodLexer
import com.jonnyzzz.blood.BloodTokens
import com.jonnyzzz.blood.features.Catalog
import com.jonnyzzz.blood.features.PackageCompletion
import com.jonnyzzz.blood.features.Spot
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Where the compiler's [line] and [column] are, or the end of the line if that is shorter. Both start with 1, and a column is a character, also if that takes two in the [document]. */
fun offsetAt(document: Document, line: Int, column: Int): Int? {
    if (line < 1 || line > document.lineCount) return null
    val start = document.getLineStartOffset(line - 1)
    val text = document.immutableCharSequence.subSequence(start, document.getLineEndOffset(line - 1))
    return start + if (column - 1 <= Character.codePointCount(text, 0, text.length)) Character.offsetByCodePoints(text, 0, maxOf(column - 1, 0)) else text.length
}

/** An error of the compiler. [line] and [column] start with 1, and a column is a character, also if that takes two in the editor's text. */
data class Diagnostic(val message: String, val path: String, val line: Int, val column: Int) {
    /** The word or the string there. */
    fun range(document: Document): TextRange? {
        val offset = offsetAt(document, line, column) ?: return null
        val start = document.getLineStartOffset(line - 1)
        val end = document.getLineEndOffset(line - 1)
        val text = document.immutableCharSequence.subSequence(start, end).toString()
        val at = offset - start
        if (at == text.length) return TextRange(if (start < end) end - 1 else start, end)
        val lexer = BloodLexer()
        lexer.start(text, at, text.length, 0)
        // A string is several tokens, and may have others in it
        var depth = 0
        while (lexer.tokenType != null) {
            if (lexer.tokenType === BloodTokens.STRING_START) depth++
            if (lexer.tokenType === BloodTokens.STRING_END) depth--
            if (depth <= 0) break
            lexer.advance()
        }
        return TextRange(start + at, start + maxOf(at + 1, minOf(lexer.tokenEnd, text.length)))
    }

    companion object {
        private const val MAX_TEXT = 4000
        /** The message may have an `at` too, as in `provide it at the root`, so the path is behind the last one. */
        private val PLACE = Regex("^(?:\\[\\w+] rejected )?(.*?)(?: \\([^()]*\\))? at ((?! )(?:(?! at ).)+):(\\d+):(\\d+)(?: \\(expr \\d+\\))?$")
        /** An error of a whole function, as in `(a.f) at expression 0 (in a.blood:3:1)`. */
        private val WHOLE = Regex("^(?:\\[\\w+] rejected )?(.*?)(?: \\([^()]*\\))?(?: at expression \\d+)? \\(in ((?:(?! \\(in ).)+):(\\d+):(\\d+)\\)$")

        /** Reads the output of `blood check --json`. */
        fun parse(output: String): List<Diagnostic> {
            val found = try {
                JsonParser.parseString(output).takeIf { it.isJsonObject }?.asJsonObject?.get("diagnostics")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
            } catch (_: JsonParseException) {
                return emptyList()
            }
            return found.filter { it.isJsonPrimitive }.mapNotNull { diagnostic ->
                // Then follows a copy of the code
                val text = diagnostic.asString.lineSequence().first()
                // The place is at the end
                val short = if (text.length > MAX_TEXT) text.take(MAX_TEXT / 2) + "..." + text.takeLast(MAX_TEXT / 2) else text
                val place = PLACE.matchEntire(short) ?: WHOLE.matchEntire(short) ?: return@mapNotNull null
                val (message, path, line, column) = place.destructured
                Diagnostic(message, path, line.toIntOrNull() ?: return@mapNotNull null, column.toIntOrNull() ?: return@mapNotNull null)
            }
        }
    }
}

/**
 * Runs `blood check` on a file that was opened, saved or loaded again, and keeps what it found. While someone types, it runs in a [Mirror].
 *
 * This is no ExternalAnnotator: the IDE asks such a one only when the text changes, and not when it is saved, which is when the compiler
 * can read it.
 */
@Service(Service.Level.PROJECT)
class Checks(private val project: Project, private val scope: CoroutineScope) : Disposable {
    /** The place moves along with the text. [stamp] is that of the text that was checked. */
    class Problem(val message: String, val place: RangeMarker, val stamp: Long)

    /** From `blood lint`. */
    class Warning(val finding: Finding, val place: RangeMarker)

    /** [places] are the names that `blood` may have for the file. [texts] aren't saved yet, and are by their paths in the folder [all]. */
    private class Request(val all: Path, val folder: Path, val path: String, val places: Set<String>, val document: Document, val stamp: Long, val texts: Map<Path, String>)

    private val problems = ConcurrentHashMap<VirtualFile, List<Problem>>()
    private val warnings = ConcurrentHashMap<VirtualFile, List<Warning>>()
    private val waiting = ConcurrentHashMap.newKeySet<VirtualFile>()

    /** The compiler uses all cores and much memory, so there is only one at a time. */
    private val mutex = Mutex()
    @Volatile private var isTooSlow = false

    /** Nanoseconds that `blood lint` took last. */
    @Volatile private var lintTime = 0L

    /** The first check in a copy has to make it, and `blood` knows nothing yet. So only two slow ones in a row count. */
    @Volatile private var slowInCopy = 0
    @Volatile private var typing: Job? = null
    private var mirror: Pair<Path, Mirror>? = null
    private val copies: Path = PathManager.getSystemDir().resolve("blood-check").resolve(project.locationHash)

    init {
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                // Completion works in a copy of the file
                if (file.fileType === BloodFileType && file !is LightVirtualFile) edited(file)
                if (file.fileType === BloodFileType && canCheckCopy() && isShown(file)) typed(file)
            }
        }, this)
    }

    override fun dispose() {
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                NioFiles.deleteRecursively(copies)
            } catch (e: IOException) {
                logger<Checks>().info("The copy for blood check stays: ${e.message}")
            }
        }
    }

    private fun canCheckCopy() = slowInCopy < 2 && BloodSettings.instance.state.isCheckedWhileTyping && canCheck()

    /** The file that was changed last, and when. */
    @Volatile private var edit: Pair<VirtualFile, Long>? = null
    @Volatile private var hasHidden = false
    @Volatile private var calm: Job? = null

    private fun edited(file: VirtualFile) {
        edit = file to System.nanoTime()
        calm?.cancel()
        calm = scope.launch(Dispatchers.Default) {
            // Who picks something from the list of completion is still writing, and who reads what an argument has to be, for a while
            var turns = 0
            do {
                delay(CALM - 200)
                val isChoosing = withContext(Dispatchers.EDT) { !project.isDisposed && (LookupManager.getInstance(project).activeLookup != null || turns++ < MAX_TURNS && isAtMissingArgument(file)) }
                if (isChoosing) edit = file to System.nanoTime()
            } while (isChoosing)
            delay(250)
            if (hasHidden) withContext(Dispatchers.EDT) {
                if (project.isDisposed) return@withContext
                hasHidden = false
                refresh(file)
            }
        }
    }

    /** Whether the caret is where the last argument of a call is still missing: `f(|)` or `f(a, |)`. */
    private fun isAtMissingArgument(file: VirtualFile): Boolean {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor?.takeIf { it.virtualFile == file } ?: return false
        val text = editor.document.immutableCharSequence
        val caret = editor.caretModel.offset
        val before = (caret - 1 downTo maxOf(0, caret - MAX_HEAD)).firstOrNull { !text[it].isWhitespace() } ?: return false
        val after = (caret until minOf(text.length, caret + MAX_HEAD)).firstOrNull { !text[it].isWhitespace() } ?: return false
        return text[before] in "(," && text[after] == ')'
    }

    /**
     * Whether someone writes the line with [range] right now. What is unfinished isn't wrong yet, and red would only distract. It shows
     * after a moment without typing. A comment above a declaration goes on until the declaration, which may be what comes next. For a
     * body with nothing in it yet, the compiler tells its first brace.
     */
    fun isBeingWritten(source: PsiFile, range: TextRange): Boolean {
        val file = source.virtualFile ?: return false
        val (edited, time) = edit ?: return false
        if (edited != file || System.nanoTime() - time > CALM * 1_000_000) return false
        val document = source.viewProvider.document ?: return false
        val editor = FileEditorManager.getInstance(project).selectedTextEditor?.takeIf { it.document === document } ?: return false
        val caret = editor.caretModel.offset
        if (caret > document.textLength || range.endOffset > document.textLength) return false
        val line = document.getLineNumber(caret)
        var end = range.endOffset
        val leaf = source.findElementAt(range.startOffset)
        // The value of a body is told at its `{`, and may be what someone writes
        if (leaf.elementType === BloodTokens.LBRACE) end = maxOf(end, leaf!!.parent.textRange.endOffset)
        // `match` has no value while its arms have none
        if (leaf.elementType === BloodTokens.KEYWORD && leaf?.text == "match") generateSequence(leaf) { it.nextSibling }.take(MAX_HEAD).firstOrNull { it.elementType === BloodElements.BLOCK && it.firstChild.elementType === BloodTokens.LBRACE }
            ?.let { end = maxOf(end, it.textRange.endOffset) }
        val comment = leaf?.takeIf { it.elementType === BloodTokens.DOC_COMMENT }
        if (comment != null) end = maxOf(end, generateSequence(comment) { PsiTreeUtil.nextLeaf(it) }.firstOrNull { it !is PsiWhiteSpace && it !is PsiComment && it.textLength > 0 }?.textRange?.startOffset ?: document.textLength)
        return (line in document.getLineNumber(range.startOffset)..document.getLineNumber(end)).also { if (it) hasHidden = true }
    }

    /** Checks the text of the editor once nobody has typed for a moment. */
    private fun typed(file: VirtualFile) {
        typing?.cancel()
        typing = scope.launch(Dispatchers.IO) {
            delay(PAUSE)
            show(file, mutex.withLock { canCheckCopy() && check(file, true) })
        }
    }

    /** Why `blood` checked nothing the last time, by the folders of the packages. */
    private val refusals = ConcurrentHashMap<Path, Refusal>()

    fun refusal(root: VirtualFile): Refusal? = if (root.isInLocalFileSystem) refusals[root.toNioPath()] else null

    private fun refused(folder: Path, now: Refusal?) {
        if ((if (now == null) refusals.remove(folder) else refusals.put(folder, now)) == now) return
        EditorNotifications.getInstance(project).updateAllNotifications()
    }

    /** An error of the syntax is about the text as it was, and stops all others. After a change, the parser says what is wrong until the next check. */
    fun problems(file: VirtualFile): List<Problem> = problems[file].orEmpty().filter { !it.message.startsWith("syntax_error") || it.stamp == it.place.document.modificationStamp || !canCheckCopy() }
    fun warnings(file: VirtualFile): List<Warning> = warnings[file].orEmpty()

    fun forget(file: VirtualFile) {
        problems.remove(file)?.forEach { it.place.dispose() }
        forgetWarnings(file)
    }

    private fun forgetWarnings(file: VirtualFile) {
        warnings.remove(file)?.forEach { it.place.dispose() }
    }

    /** Whether a check runs or waits. */
    val isBusy: Boolean get() = scope.coroutineContext[Job]?.children?.any() == true

    private fun isShown(file: VirtualFile) = BloodSettings.instance.state.isCheckedOnSave && FileEditorManager.getInstance(project).isFileOpen(file)

    /** Shows the errors of the files that are open, or takes them away. */
    fun settingsChanged() {
        isTooSlow = false
        slowInCopy = 0
        lintTime = 0
        if (!canCheck()) {
            refusals.clear()
            EditorNotifications.getInstance(project).updateAllNotifications()
        }
        val files = FileEditorManager.getInstance(project).openFiles.filter { it.fileType === BloodFileType }
        if (!BloodSettings.instance.state.isLinted) warnings.keys.toList().forEach(::forgetWarnings)
        if (BloodSettings.instance.state.isCheckedOnSave) {
            files.forEach(::refresh)
            return files.forEach { request(it) }
        }
        problems.keys.toList().forEach(::forget)
        warnings.keys.toList().forEach(::forget)
        files.forEach(::refresh)
    }

    private fun refresh(file: VirtualFile) {
        val source = if (file.isValid) PsiManager.getInstance(project).findFile(file) else null
        if (source != null) DaemonCodeAnalyzer.getInstance(project).restart(source, "Checked by blood")
    }

    private fun canCheck() = !isTooSlow && BloodSettings.instance.state.isCheckedOnSave && TrustedProjects.isProjectTrusted(project)

    fun request(file: VirtualFile): Job? {
        if (file.fileType !== BloodFileType || !file.isInLocalFileSystem || !canCheck()) return null
        // The check that waits will read the file as it is then
        if (!waiting.add(file)) return null
        return scope.launch(Dispatchers.IO) {
            val isNew = mutex.withLock {
                waiting.remove(file)
                // Checks may have been turned off while another file was being checked.
                canCheck() && check(file, false)
            }
            show(file, isNew)
        }
    }

    private suspend fun show(file: VirtualFile, isNew: Boolean) {
        if (isNew) withContext(Dispatchers.EDT) {
            // It may have been closed right now
            if (isShown(file)) refresh(file) else forget(file)
        }
    }

    /** Says whether there is something new to show. */
    private suspend fun check(file: VirtualFile, isTyped: Boolean): Boolean {
        val request = (if (isTyped) constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { prepare(file, true) } else readAction { prepare(file, false) }) ?: return false
        val command = Toolchain.find()
        if (command == null) {
            refused(request.folder, Refusal.NO_BLOOD)
            return false
        }
        val start = System.nanoTime()
        val folder: Path
        val output = try {
            folder = if (isTyped) (copy(request) ?: return false).target.resolve(request.all.relativize(request.folder)) else request.folder
            Toolchain.runCancellable(command, folder, listOf("check", "--json", "--all-errors", request.path), TIMEOUT)
        } catch (e: ExecutionException) {
            logger<Checks>().info("blood check didn't start: ${e.message}")
            return false
        } catch (e: IOException) {
            logger<Checks>().info("No copy for blood check: ${e.message}")
            return false
        }
        if (isTyped) {
            slowInCopy = if (System.nanoTime() - start > SLOW_IN_COPY) slowInCopy + 1 else 0
            if (slowInCopy == 2) logger<Checks>().info("blood check is too slow to run while typing, so it runs only for saved files")
            if (output.isTimeout) return false
        }
        if (output.isTimeout) {
            isTooSlow = true
            logger<Checks>().warn("blood check took over ${TIMEOUT / 1000} s, so it won't run again until the project is reopened")
            return false
        }
        val refusal = Refusal.of(output)
        refused(request.folder, refusal)
        // The path is that of the copy, if there is one
        val told = refusal?.path?.let { path -> Diagnostic(refusal.message, folder.resolve(path).normalize().let { if (it.startsWith(folder)) folder.relativize(it).joinToString("/") else it.fileName.toString() }, refusal.line, refusal.column) }
        val all = Diagnostic.parse(output.stdout) + listOfNotNull(told)
        val found = all.filter { it.path in request.places }.take(MAX_SHOWN)
        val isNew = readAction {
            // For another text, the places would be wrong. It has a check of its own
            if (!file.isValid || request.document.modificationStamp != request.stamp || !isShown(file)) return@readAction false
            val before = problems[file].orEmpty()
            val now = found.mapNotNull { diagnostic -> diagnostic.range(request.document)?.let { Problem(diagnostic.message, request.document.createRangeMarker(it), request.stamp) } }
            problems[file] = now
            before.forEach { it.place.dispose() }
            before.isNotEmpty() || now.isNotEmpty()
        }
        // With errors, `blood lint` says nothing else, and the old warnings stay
        if (output.exitCode != 0 || all.isNotEmpty() || !canLint(isTyped)) return isNew
        show(file, isNew)
        return lint(file, request, command, folder)
    }

    private fun canLint(isTyped: Boolean) = BloodSettings.instance.state.isLinted && lintTime < if (isTyped) SLOW_LINT_WHILE_TYPING else SLOW_LINT

    /** Runs `blood lint`, which looks at one file but needs the types of all that it uses. */
    private suspend fun lint(file: VirtualFile, request: Request, command: Path, folder: Path): Boolean {
        val start = System.nanoTime()
        val output = try {
            Toolchain.runCancellable(command, folder, listOf("lint", "--json", request.path), LINT_TIMEOUT)
        } catch (e: ExecutionException) {
            logger<Checks>().info("blood lint didn't start: ${e.message}")
            return false
        }
        lintTime = System.nanoTime() - start
        if (output.isTimeout) {
            logger<Checks>().info("blood lint took over ${LINT_TIMEOUT / 1000} s, so it won't run again until the project is reopened")
            return false
        }
        val found = Finding.parse(output.stdout)?.filter { it.path == null || it.path in request.places }?.take(MAX_SHOWN) ?: return false
        return constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) {
            if (!file.isValid || request.document.modificationStamp != request.stamp || !isShown(file) || !BloodSettings.instance.state.isLinted) return@constrainedReadAction false
            val source = PsiManager.getInstance(project).findFile(file) as? BloodFile ?: return@constrainedReadAction false
            val before = warnings[file].orEmpty()
            val now = found.mapNotNull { finding -> finding.range(source, request.document)?.let { Warning(finding, request.document.createRangeMarker(it)) } }
            warnings[file] = now
            before.forEach { it.place.dispose() }
            before.isNotEmpty() || now.isNotEmpty()
        }
    }

    /** `null` if there is too much to copy. */
    private fun copy(request: Request): Mirror? {
        val copy = mirror?.takeIf { it.first == request.all }?.second ?: Mirror(request.all, copies).also { mirror = request.all to it }
        if (copy.update(request.texts)) return copy
        slowInCopy = 2
        logger<Checks>().info("${request.all} is too big to copy, so blood check runs only for saved files")
        return null
    }

    private fun prepare(file: VirtualFile, isTyped: Boolean): Request? {
        if (project.isDisposed || !file.isValid || !ProjectFileIndex.getInstance(project).isInContent(file)) return null
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(file) ?: return null
        // The compiler reads the file, so its lines would be those of another text. A saved file has a check already
        if (documents.isFileModified(file) != isTyped) return null
        // The parser shows what is unfinished, and the compiler would say nothing about the rest
        if (isTyped && PsiManager.getInstance(project).findFile(file)?.let { PsiTreeUtil.hasErrorElements(it) } != false) return null
        val root = Toolchain.root(file) ?: return null
        val workspace = Toolchain.workspace(root)
        val all = (workspace ?: root).toNioPath()
        val texts = if (!isTyped) emptyMap() else documents.unsavedDocuments.mapNotNull { unsaved ->
            val path = documents.getFile(unsaved)?.takeIf { it.isInLocalFileSystem && ProjectFileIndex.getInstance(project).isInContent(it) }?.toNioPath()?.takeIf { it.startsWith(all) } ?: return@mapNotNull null
            all.relativize(path) to unsaved.text
        }.toMap()
        val places = setOfNotNull(VfsUtilCore.getRelativePath(file, root), workspace?.let { VfsUtilCore.getRelativePath(file, it) })
        return Request(all, root.toNioPath(), Toolchain.argument(file, root) ?: return null, places, document, document.modificationStamp, texts)
    }

    private companion object {
        const val TIMEOUT = 60_000
        const val LINT_TIMEOUT = 20_000

        /** Nanoseconds. */
        const val SLOW_LINT = LINT_TIMEOUT * 1_000_000L
        const val SLOW_LINT_WHILE_TYPING = 1_500_000_000L

        /** Milliseconds without typing before a check. */
        const val PAUSE = 500L

        /** Milliseconds without typing before the line with the caret shows its errors. */
        const val CALM = 1_500L

        /** How many times longer the errors wait for a missing argument. */
        const val MAX_TURNS = 3

        /** Elements between `match` and its arms, and spaces around a missing argument. */
        const val MAX_HEAD = 200

        /** Nanoseconds. Errors that come later than this are no help while typing, and such checks take gigabytes of memory. */
        const val SLOW_IN_COPY = 3_000_000_000

        /** Nobody reads more, and the IDE gets slow with thousands of errors in one place. */
        const val MAX_SHOWN = 500
    }
}

/** The parser's errors, but not at once where someone writes. */
class ParserErrors : HighlightErrorFilter() {
    override fun shouldHighlightErrorElement(element: PsiErrorElement): Boolean {
        val file = element.containingFile as? BloodFile ?: return true
        return !element.project.service<Checks>().isBeingWritten(file, element.textRange)
    }
}

/** Shows what the compiler found last. */
class CompilerErrors : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is BloodFile || holder.isBatchMode) return
        val file = element.virtualFile ?: return
        val told = HashSet<String>()
        val checks = element.project.service<Checks>()
        for (problem in checks.problems(file)) {
            val place = problem.place
            if (!place.isValid || place.startOffset == place.endOffset || place.endOffset > element.textLength) continue
            if (problem.message.startsWith("syntax_error") && isTyped(element, place.startOffset)) continue
            val fix = AddEffect.of(problem.message, element) { place.takeIf { it.isValid }?.startOffset }
            for (other in fix?.let { AddEffect.others(it, element) }.orEmpty()) if (!checks.isBeingWritten(element, other.range) && told.add(other.message)) holder.newAnnotation(HighlightSeverity.ERROR, other.message).range(other.range).withFix(other.fix).create()
            val range = fix?.range(element) ?: UnknownNames.range(problem.message, element, place.startOffset) ?: named(element, place) ?: place.textRange
            if (checks.isBeingWritten(element, range)) continue
            val shown = holder.newAnnotation(HighlightSeverity.ERROR, problem.message).range(range)
            fix?.let(shown::withFix)
            for (other in CodeFixes.of(problem.message) { place.takeIf { it.isValid }?.startOffset }) if (other.isAvailable(element.project, null, element)) shown.withFix(other)
            for (name in UnknownNames.suggested(problem.message)) shown.withFix(UseName(problem.message, name) { place.takeIf { it.isValid }?.startOffset })
            shown.create()
        }
    }

    /** Whether someone is right behind the first letters of a word there. That is no error yet, and red would only distract. */
    private fun isTyped(file: BloodFile, offset: Int): Boolean {
        val leaf = file.findElementAt(offset) ?: return false
        val editor = FileEditorManager.getInstance(file.project).selectedTextEditor?.takeIf { it.document === file.viewProvider.document } ?: return false
        return editor.caretModel.offset == leaf.textRange.endOffset && Spot.isUnfinished(leaf)
    }

    /** For an error of a whole function, the compiler tells its start, or that of the comment above it. The name says more. So it does behind a dot. */
    private fun named(file: PsiFile, place: RangeMarker): TextRange? {
        val leaf = file.findElementAt(place.startOffset) ?: return null
        if (leaf.elementType === BloodTokens.DOT) return PsiTreeUtil.nextLeaf(leaf)?.takeIf { it.elementType === BloodTokens.IDENTIFIER }?.let { leaf.textRange.union(it.textRange) }
        val function = leaf.parent as? NamedElement
        if (leaf.elementType === BloodTokens.KEYWORD && function?.kind == Kind.FUNCTION && function.textRange.startOffset == leaf.textRange.startOffset) return function.nameIdentifier?.textRange
        val comment = leaf.takeIf { it.elementType === BloodTokens.DOC_COMMENT } ?: return null
        val declaration = generateSequence<PsiElement>(comment) { it.nextSibling }.firstOrNull { it !is PsiWhiteSpace && it !is PsiComment } ?: return null
        return ((declaration as? NamedElement) ?: comment.parent as? NamedElement)?.nameIdentifier?.textRange
    }
}

class CheckOnOpen(private val project: Project) : FileEditorManagerListener {
    override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        project.service<Checks>().request(file)
        if (PackageCompletion.isPackage(file.name) && TrustedProjects.isProjectTrusted(project)) ApplicationManager.getApplication().executeOnPooledThread { Catalog.instance.load(file) }
    }

    override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        if (!source.isFileOpen(file)) project.service<Checks>().forget(file)
    }
}

class CheckOnSave : FileDocumentManagerListener {
    override fun afterDocumentSaved(document: Document) {
        FileDocumentManager.getInstance().getFile(document)?.let(::check)
    }

    override fun fileContentReloaded(file: VirtualFile, document: Document) = check(file)

    /** A change may also break or mend the other files in sight. */
    private fun check(file: VirtualFile) {
        if (file.fileType !== BloodFileType) return
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            val editors = FileEditorManager.getInstance(project)
            val checks = project.service<Checks>()
            if (editors.isFileOpen(file)) checks.request(file)
            for (other in editors.selectedFiles) if (other != file) checks.request(other)
        }
    }
}
