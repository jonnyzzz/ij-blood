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
        // Neither has the IDEs. Asking for them anyway may end the build, when Maven Central refuses GitHub's runners.
        fun MavenArtifactRepository.withoutIdes() = content {
            excludeGroupAndSubgroups("com.jetbrains.intellij")
            excludeGroup("com.google.android.studio")
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2") { withoutIdes() }
        mavenCentral { withoutIdes() }
        intellijPlatform {
            defaultRepositories()
            jetbrainsRuntime()
        }
    }
}

rootProject.name = "ij-blood"
