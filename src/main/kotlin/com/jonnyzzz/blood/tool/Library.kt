package com.jonnyzzz.blood.tool

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonParseException
import com.intellij.execution.ExecutionException
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.AdditionalLibraryRootsListener
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.SyntheticLibrary
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.swing.Icon

/**
 * The sources of the standard library. An installed Blood has none, but its `show` command prints each declaration, so this puts
 * them together again, once for each version, into the IDE's caches.
 */
object LibrarySources {
    private const val FOLDER = "blood-library"
    private const val FORMAT = 1
    private const val CHUNK = 300
    private const val TIMEOUT = 120_000
    private val mutex = Mutex()

    /** Whether the plugin has put [file] together, for this version of Blood or for another one. */
    fun isIn(file: VirtualFile): Boolean = FileUtil.isAncestor(PathManager.getSystemDir().resolve(FOLDER).toString(), file.path, true)

    suspend fun prepare(command: Path): Path? = mutex.withLock {
        val real = command.toRealPath()
        val version = real.parent.fileName.toString().filter { it.isLetterOrDigit() || it in "._-" }
        val stamp = java.lang.Long.toHexString(Files.getLastModifiedTime(real).toMillis())
        val folder = PathManager.getSystemDir().resolve(FOLDER).resolve("$version-$stamp-$FORMAT")
        if (Files.isDirectory(folder)) return@withLock folder
        withContext(Dispatchers.IO) { create(command, folder) }
    }

    private fun create(command: Path, folder: Path): Path? {
        Files.createDirectories(folder.parent)
        val work = Files.createTempDirectory(folder.parent, "new")
        try {
            // `blood` shows the library only from inside of a package
            val probe = Files.createDirectory(work.resolve("probe"))
            Files.writeString(probe.resolve("package.blood"), "Package {\n    name: \"probe\"\n    version: \"0.1.0\"\n    entry: \"probe.main\"\n}\n")
            Files.writeString(probe.resolve("main.blood"), "namespace probe\n\npub fn main() {}\n")
            fun ask(vararg arguments: String): JsonObject? {
                val output = Toolchain.run(command, probe, arguments.toList(), TIMEOUT)
                return if (output.isTimeout || output.exitCode != 0) null else JsonParser.parseString(output.stdout).asJsonObject
            }
            val names = ask("map", "--json", "--sig", "std.*", "--limit", "1000000")?.getAsJsonArray("sigs")?.map { it.asJsonObject["name"].asString to it.asJsonObject["file"].asString } ?: return null
            val items = LinkedHashMap<String, String>()
            for (some in names.map { it.first }.distinct().chunked(CHUNK)) {
                val shown = ask("show", "--json", *some.toTypedArray()) ?: return null
                // For one name, there is no list
                (shown.getAsJsonArray("items")?.map { it.asJsonObject } ?: listOf(shown)).forEach { items[it["name"].asString] = it["text"].asString }
            }
            val library = Files.createDirectory(work.resolve("library"))
            for ((file, all) in names.groupBy({ it.second }, { it.first })) {
                val path = library.resolve(file).normalize()
                if (!path.startsWith(library)) continue
                Files.createDirectories(path.parent)
                Files.writeString(path, join(all.distinct().mapNotNull(items::get)))
            }
            Files.move(library, folder, StandardCopyOption.ATOMIC_MOVE)
            return folder
        } finally {
            NioFiles.deleteRecursively(work)
        }
    }

    /** One file of [declarations], each of which starts with its namespace. */
    internal fun join(declarations: List<String>): String = buildString {
        append("// The plugin put this file together from what `blood show` prints.\n")
        var current = ""
        for (declaration in declarations) {
            val first = declaration.lineSequence().first()
            val isNamespace = first.startsWith("namespace ")
            if (isNamespace && first != current) append('\n').append(first).append('\n')
            if (isNamespace) current = first
            append('\n').append((if (isNamespace) declaration.substringAfter('\n', "") else declaration).trimEnd()).append('\n')
        }
    }
}

@Service(Service.Level.PROJECT)
class LibraryFolder {
    @Volatile var folder: VirtualFile? = null
}

class LibraryRoots : AdditionalLibraryRootsProvider() {
    override fun getAdditionalProjectLibraries(project: Project): Collection<SyntheticLibrary> =
        listOfNotNull(project.service<LibraryFolder>().folder?.takeIf { it.isValid }?.let(::BloodLibrary))

    override fun getRootsToWatch(project: Project): Collection<VirtualFile> = listOfNotNull(project.service<LibraryFolder>().folder)
}

private class BloodLibrary(private val folder: VirtualFile) : SyntheticLibrary("com.jonnyzzz.blood.library", null), ItemPresentation {
    override fun getSourceRoots(): Collection<VirtualFile> = listOf(folder)
    override fun getPresentableText(): String = "Blood ${folder.name.substringBefore('-')}"
    override fun getIcon(unused: Boolean): Icon = BloodIcons.BLOOD
    override fun equals(other: Any?): Boolean = other is BloodLibrary && other.folder == folder
    override fun hashCode(): Int = folder.hashCode()
}

/** Adds the library to a project with Blood code, unless that is Blood itself. */
class AddLibrary : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (ApplicationManager.getApplication().isUnitTestMode || !BloodSettings.instance.state.showsLibrary || !TrustedProjects.isProjectTrusted(project)) return
        val isNeeded = smartReadAction(project) {
            val scope = GlobalSearchScope.projectScope(project)
            FileTypeIndex.containsFileOfType(BloodFileType, scope) && FilenameIndex.getVirtualFilesByName("option.blood", scope).none { it.parent?.name == "std" }
        }
        if (!isNeeded) return
        val sources = try {
            LibrarySources.prepare(withContext(Dispatchers.IO) { Toolchain.find() } ?: return)
        } catch (e: IOException) {
            return logger<AddLibrary>().warn("No standard library", e)
        } catch (e: ExecutionException) {
            return logger<AddLibrary>().warn("No standard library", e)
        } catch (e: JsonParseException) {
            return logger<AddLibrary>().warn("No standard library", e)
        } ?: return
        val folder = withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sources) } ?: return
        edtWriteAction {
            if (project.isDisposed) return@edtWriteAction
            project.service<LibraryFolder>().folder = folder
            AdditionalLibraryRootsListener.fireAdditionalLibraryChanged(project, "Blood", emptyList(), listOf(folder), "Blood's standard library")
        }
    }
}
