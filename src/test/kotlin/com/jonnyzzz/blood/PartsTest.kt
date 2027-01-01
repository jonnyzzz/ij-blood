// In part adapted from Hexana's NativeDebugDescriptorTest.kt, https://github.com/JetBrains/hexana, and changed
// Hexana is by JetBrains, under the Apache License 2.0: see NOTICE.md
package com.jonnyzzz.blood

import com.intellij.openapi.application.PathManager
import com.jonnyzzz.blood.run.Commands
import junit.framework.TestCase
import org.w3c.dom.Element
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

/** The plugin has to load without Hexana, or with one that can't debug. Tests have one class loader for all, and would not notice. */
class PartsTest : TestCase() {
    /** Each compiled class of the plugin by its path, as text. */
    private fun classes(): Map<String, String> {
        val place = Path.of(PathManager.getJarPathForClass(Commands::class.java)!!)
        fun read(root: Path): Map<String, String> = Files.walk(root).use { files ->
            files.filter { it.toString().endsWith(".class") }.toList().associate { root.relativize(it).toString().replace('\\', '/') to String(Files.readAllBytes(it), Charsets.ISO_8859_1) }
        }
        return if (Files.isDirectory(place)) read(place) else FileSystems.newFileSystem(place).use { read(it.getPath("/")) }
    }

    fun testOnlyItsPackageUsesHexana() {
        val classes = classes().filterKeys { it.startsWith("com/jonnyzzz/blood/") }
        fun naming(word: String) = classes.filterValues { word in it || word.replace('/', '.') in it }.keys
        fun isOurs(path: String) = path.startsWith("com/jonnyzzz/blood/hexana/")
        val users = naming("org/jetbrains/hexana/debugger")
        assertTrue("nothing uses it, so this would prove nothing", users.isNotEmpty())
        assertEquals(emptyList<String>(), users.filterNot(::isOurs))
        assertEquals(emptyList<String>(), naming("com/jonnyzzz/blood/hexana").filterNot(::isOurs))

        // What another debugger could use too
        val shared = classes.filterKeys { path -> listOf("Debugging", "Commands").any { path.startsWith("com/jonnyzzz/blood/run/$it.") || path.startsWith("com/jonnyzzz/blood/run/$it$") } }
        assertTrue("${shared.keys}", shared.keys.containsAll(listOf("com/jonnyzzz/blood/run/Debugging.class", "com/jonnyzzz/blood/run/Commands.class")))
        assertEquals(emptyList<String>(), shared.filterValues { it.contains("hexana", ignoreCase = true) }.keys.toList())
        // Also not in a comment
        for (name in listOf("Debugging", "Commands")) assertFalse(name, Files.readString(Path.of("src/main/kotlin/com/jonnyzzz/blood/run/$name.kt")).contains("hexana", ignoreCase = true))
    }

    private fun descriptor(path: String): Element {
        val file = Path.of("src/main/resources", path)
        assertTrue("no $path", Files.exists(file))
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file.toFile()).documentElement
    }

    private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { found -> List(found.length) { found.item(it) as Element } }

    fun testPartsAreOptional() {
        val plugin = descriptor("META-INF/plugin.xml")
        assertEquals(listOf("com.intellij.modules.platform"), plugin.all("depends").filter { it.getAttribute("optional") != "true" }.map { it.textContent.trim() })
        assertEquals(emptyList<Element>(), plugin.all("dependencies"))
        assertEquals(listOf("com.jonnyzzz.blood.hexana"), plugin.all("content").flatMap { it.all("module") }.map { it.getAttribute("name") })
        // `required` would take the plugin from IDEs without Hexana
        assertFalse(plugin.all("module").single().hasAttribute("loading"))
        assertFalse("com.jonnyzzz.blood.hexana." in Files.readString(Path.of("src/main/resources/META-INF/plugin.xml")))

        val hexana = descriptor("com.jonnyzzz.blood.hexana.xml")
        assertEquals("com.jonnyzzz.blood.hexana", hexana.getAttribute("package"))
        assertEquals(emptyList<Element>(), hexana.all("depends"))
        assertEquals(emptyList<Element>(), hexana.all("module"))
        assertEquals(listOf("org.jetbrains.hexana"), hexana.all("dependencies").flatMap { it.all("plugin") }.map { it.getAttribute("id") })
        assertEquals(listOf("com.jonnyzzz.blood.hexana.HexanaDebug"), hexana.all("nativeDebugProvider").map { it.getAttribute("implementation") })
    }
}
