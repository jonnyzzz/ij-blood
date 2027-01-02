import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformTestingExtension

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform")
}

group = "com.jonnyzzz.blood"
// The release workflow sets it: ./gradlew buildPlugin -PpluginVersion=1.1
version = providers.gradleProperty("pluginVersion").getOrElse("1.0-dev")

// The build of IntelliJ IDEA 2026.2.3, for the libraries that come apart from it. Without a version, Gradle looks for the one that is
// closest, and may find another one later, which the checksums then refuse.
val platformBuild = "262.10968.63"

dependencies {
    intellijPlatform {
        // The platform build of the stable Android Studio (262.10968)
        intellijIdea("2026.2.3") {
            // The ZIP is the same for each OS, and needs no DMG to be mounted
            useInstaller = false
        }
        // The tree of tests. It is part of each IDE, and optional in plugin.xml
        bundledPlugin("intellij.testRunner.plugin")
        // Debugging, which is optional in plugin.xml. A nightly build, until Hexana releases its extension point
        plugin("org.jetbrains.hexana:0.22.242-nightly@nightly")
        // Hexana needs it
        bundledPlugin("com.intellij.mcpServer")
        jetbrainsRuntime()
        testFramework(TestFrameworkType.Platform, platformBuild)
        javaCompiler(platformBuild)
        // Without a version, each build asks Maven Central for the newest one, and fails when that refuses GitHub's runners
        pluginVerifier("1.411")
    }
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(21)
}

// The IDE provides the Kotlin standard library
configurations.runtimeClasspath {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
}

tasks.test {
    // A checkout of Blood, to test on its sources: ./gradlew test -PbloodSources=../blood
    providers.gradleProperty("bloodSources").orNull?.let { systemProperty("blood.sources", file(it).absolutePath) }
    // It has a task of its own, testRealDebugger
    filter { excludeTestsMatching("*RealDebuggerTest") }
}

/** Runs the tests of the run icons and of the hint for Debug with another set of plugins. [state] is what `DebugSetupTest` expects there. */
fun testWith(name: String, state: String, choose: IntelliJPlatformTestingExtension.TestIdeParameters.() -> Unit) {
    intellijPlatformTesting.testIde.register(name) {
        // Without these two, it finds no tests
        testFramework(TestFrameworkType.Platform, platformBuild)
        choose()
        task {
            testClassesDirs = tasks.test.get().testClassesDirs
            classpath += sourceSets.test.get().output
            systemProperty("blood.debug.setup", state)
            filter {
                includeTestsMatching("*DebugSetupTest*")
                includeTestsMatching("*ToolTest*")
            }
        }
    }
    tasks.check { dependsOn(name) }
}

testWith("testWithoutHexana", "HEXANA_DISABLED") { plugins { disablePlugin("org.jetbrains.hexana") } }
testWith("testWithoutMcpServer", "MCP_SERVER_DISABLED") { plugins { disablePlugin("com.intellij.mcpServer") } }
testWith("testWithOldHexana", "TOO_OLD") {
    plugins { plugin("org.jetbrains.hexana", "0.22") }
    // Both versions have the folder `hexana`, and the nightly would win without a word
    prepareSandboxTask {
        eachFile {
            val plugin = generateSequence(file) { it.parentFile }.firstOrNull { it.name == "hexana" }
            if (plugin != null && !plugin.resolve("lib/idea-plugin-0.22.jar").exists()) exclude()
        }
    }
}

// Not a part of `check`: it needs `blood` and lldb-dap, and macOS may ask for a password before it lets one debug
intellijPlatformTesting.testIde.register("testRealDebugger") {
    // Without these two, it finds no tests
    testFramework(TestFrameworkType.Platform, platformBuild)
    task {
        testClassesDirs = tasks.test.get().testClassesDirs
        classpath += sourceSets.test.get().output
        filter { includeTestsMatching("*RealDebuggerTest") }
        // Gradle doesn't notice another `blood` or lldb-dap
        outputs.upToDateWhen { false }
    }
}

// Into the plugin's folder, and so into its ZIP
tasks.prepareSandbox {
    from(listOf("EULA.md", "LICENSE.md", "NOTICE.md")) { into(pluginName) }
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        id = "com.jonnyzzz.blood"
        name = "Blood Language"
        version = project.version.toString()
        // What is new in this version, as the IDE and JetBrains Marketplace show it
        changeNotes = providers.fileContents(layout.projectDirectory.file("RELEASE_NOTES.md")).asText.map(::newestNotes)

        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }

    pluginVerification {
        // All of these, or one: ./gradlew verifyPlugin -PverifyIde=AndroidStudio-2026.2.3.6
        val verifiedIdes = mapOf(
            "IntellijIdea-2026.2.3" to (IntelliJPlatformType.IntellijIdea to "2026.2.3"),
            "IntellijIdea-2026.3.2" to (IntelliJPlatformType.IntellijIdea to "2026.3.2"),
            "AndroidStudio-2026.2.3.6" to (IntelliJPlatformType.AndroidStudio to "2026.2.3.6"),
        )
        val verifyIde = providers.gradleProperty("verifyIde").orNull
        require(verifyIde == null || verifyIde in verifiedIdes) { "verifyIde is none of ${verifiedIdes.keys}" }
        ides {
            for ((name, ide) in verifiedIdes) {
                if (verifyIde == null || verifyIde == name) create(ide.first, ide.second) {
                    // Android Studio has only installers
                    useInstaller = ide.first == IntelliJPlatformType.AndroidStudio
                }
            }
        }
    }
}

/** The first section of `RELEASE_NOTES.md` as HTML. It has only headings, lists, paragraphs, bold text, code and links. */
fun newestNotes(text: String): String {
    val lines = text.lines()
    val version = lines.first().removePrefix("# ")
    fun html(line: String) = line.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace(Regex("`([^`]+)`"), "<code>$1</code>").replace(Regex("""\*\*(.+?)\*\*"""), "<b>$1</b>").replace(Regex("""!\[([^]]*)]\((https:[^)]+)\)"""), "<img src=\"$2\" alt=\"$1\" width=\"700\">").replace(Regex("""\[([^]]+)]\((https:[^)]+)\)"""), "<a href=\"$2\">$1</a>")
    val blocks = mutableListOf<String>()
    for (line in lines.drop(1).takeWhile { !it.startsWith("# ") }) when {
        line.isBlank() -> blocks.add("")
        line.startsWith("## ") || line.startsWith("- ") || blocks.lastOrNull().isNullOrEmpty() -> blocks.add(line)
        // A long line goes on in the next one
        else -> blocks[blocks.lastIndex] += " " + line.trim()
    }
    val result = StringBuilder("<h3>What's new in $version</h3>\n")
    var isList = false
    for (block in blocks.filter { it.isNotEmpty() }) {
        val isItem = block.startsWith("- ")
        if (isItem != isList) result.append(if (isItem) "<ul>\n" else "</ul>\n")
        isList = isItem
        result.append(if (isItem) "<li>${html(block.drop(2))}</li>\n" else if (block.startsWith("## ")) "<p><b>${html(block.drop(3))}</b></p>\n" else "<p>${html(block)}</p>\n")
    }
    if (isList) result.append("</ul>\n")
    return result.append("<p><a href=\"https://github.com/jonnyzzz/ij-blood/blob/main/RELEASE_NOTES.md\">All release notes</a></p>").toString()
}
