package com.jonnyzzz.blood.tool

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.execution.ExecutionException
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.jonnyzzz.blood.BloodFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodLexer
import com.jonnyzzz.blood.BloodTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
        private val PLACE = Regex("^(?:\\[\\w+] rejected )?(.*?)(?: \\([^()]*\\))? at (\\S.*):(\\d+):(\\d+)(?: \\(expr \\d+\\))?$")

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
                val place = PLACE.matchEntire(if (text.length > MAX_TEXT) text.take(MAX_TEXT / 2) + "..." + text.takeLast(MAX_TEXT / 2) else text) ?: return@mapNotNull null
                val (message, path, line, column) = place.destructured
                Diagnostic(message, path, line.toIntOrNull() ?: return@mapNotNull null, column.toIntOrNull() ?: return@mapNotNull null)
            }
        }
    }
}

/**
 * Runs `blood check` on a file that was opened, saved or loaded again, and keeps what it found.
 *
 * This is no ExternalAnnotator: the IDE asks such a one only when the text changes, and not when it is saved, which is when the compiler
 * can read it.
 */
@Service(Service.Level.PROJECT)
class Checks(private val project: Project, private val scope: CoroutineScope) {
    /** The place moves along with the text. */
    class Problem(val message: String, val place: RangeMarker)

    private class Request(val folder: Path, val path: String, val document: Document, val stamp: Long)

    private val problems = ConcurrentHashMap<VirtualFile, List<Problem>>()
    private val waiting = ConcurrentHashMap.newKeySet<VirtualFile>()

    /** The compiler uses all cores and much memory, so there is only one at a time. */
    private val mutex = Mutex()
    @Volatile private var isTooSlow = false

    fun problems(file: VirtualFile): List<Problem> = problems[file].orEmpty()

    fun forget(file: VirtualFile) {
        problems.remove(file)?.forEach { it.place.dispose() }
    }

    /** Whether a check runs or waits. */
    val isBusy: Boolean get() = scope.coroutineContext[Job]?.children?.any() == true

    private fun isShown(file: VirtualFile) = BloodSettings.instance.state.isCheckedOnSave && FileEditorManager.getInstance(project).isFileOpen(file)

    /** Shows the errors of the files that are open, or takes them away. */
    fun settingsChanged() {
        isTooSlow = false
        val files = FileEditorManager.getInstance(project).openFiles.filter { it.fileType === BloodFileType }
        if (BloodSettings.instance.state.isCheckedOnSave) return files.forEach { request(it) }
        problems.keys.toList().forEach(::forget)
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
                canCheck() && check(file)
            }
            if (isNew) withContext(Dispatchers.EDT) {
                // It may have been closed right now
                if (isShown(file)) refresh(file) else forget(file)
            }
        }
    }

    /** Says whether there is something new to show. */
    private suspend fun check(file: VirtualFile): Boolean {
        val request = readAction { prepare(file) } ?: return false
        val command = Toolchain.find() ?: return false
        val output = try {
            Toolchain.run(command, request.folder, listOf("check", "--json", "--all-errors", request.path), TIMEOUT)
        } catch (e: ExecutionException) {
            logger<Checks>().info("blood check didn't start: ${e.message}")
            return false
        }
        if (output.isTimeout) {
            isTooSlow = true
            logger<Checks>().warn("blood check took over ${TIMEOUT / 1000} s, so it won't run again until the project is reopened")
            return false
        }
        val found = Diagnostic.parse(output.stdout).filter { it.path == request.path.removePrefix("./") }.take(MAX_SHOWN)
        return readAction {
            // For another text, the places would be wrong. It is checked when it is saved
            if (!file.isValid || request.document.modificationStamp != request.stamp || !isShown(file)) return@readAction false
            val before = problems[file].orEmpty()
            val now = found.mapNotNull { diagnostic -> diagnostic.range(request.document)?.let { Problem(diagnostic.message, request.document.createRangeMarker(it)) } }
            problems[file] = now
            before.forEach { it.place.dispose() }
            before.isNotEmpty() || now.isNotEmpty()
        }
    }

    private fun prepare(file: VirtualFile): Request? {
        if (project.isDisposed || !file.isValid || !ProjectFileIndex.getInstance(project).isInContent(file)) return null
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(file) ?: return null
        // The compiler reads the file, so its lines would be those of another text
        if (documents.isFileModified(file)) return null
        val root = Toolchain.root(file) ?: return null
        return Request(root.toNioPath(), Toolchain.argument(file, root) ?: return null, document, document.modificationStamp)
    }

    private companion object {
        const val TIMEOUT = 60_000

        /** Nobody reads more, and the IDE gets slow with thousands of errors in one place. */
        const val MAX_SHOWN = 500
    }
}

/** Shows what the compiler found in the file as it was last saved. */
class CompilerErrors : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is BloodFile || holder.isBatchMode) return
        val file = element.virtualFile ?: return
        for (problem in element.project.service<Checks>().problems(file)) {
            val place = problem.place
            if (!place.isValid || place.startOffset == place.endOffset || place.endOffset > element.textLength) continue
            holder.newAnnotation(HighlightSeverity.ERROR, problem.message).range(place.textRange).create()
        }
    }
}

class CheckOnOpen(private val project: Project) : FileEditorManagerListener {
    override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        project.service<Checks>().request(file)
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
