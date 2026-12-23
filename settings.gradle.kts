import org.jetbrains.intellij.platform.gradle.extensions.intellijPlatform

pluginManagement {
    repositories {
        // Google's mirror of Maven Central, which itself refuses GitHub's runners at times. The checksums hold for both.
        maven("https://maven-central.storage-download.googleapis.com/maven2") {
            // The Gradle Plugin Portal has files of its own that lead from a plugin's ID to its library
            content { excludeModuleByRegex(".*", ".*[.]gradle[.]plugin") }
        }
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("org.jetbrains.intellij.platform.settings") version "2.20.1"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // Google's mirror has all that this build needs from Maven Central. Maven Central itself refuses GitHub's runners at times, and
        // then the build fails, even if it only asks there for something of JetBrains that isn't there.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        intellijPlatform {
            defaultRepositories()
            jetbrainsRuntime()
        }
    }
}

rootProject.name = "ij-blood"
