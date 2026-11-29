pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // readium-jvm (a separate Gradle build, never included here) publishes
        // its port of Readium's parser to ~/.m2: `cd readium-jvm &&
        // ./gradlew publishToMavenLocal`. Only the port's own versions come
        // from there — the -jvm1 suffix keeps it apart from the official
        // artifacts Android uses — and everything else from the repositories
        // above.
        mavenLocal {
            content {
                includeVersion("org.readium.kotlin-toolkit", "readium-shared", "3.4.0-jvm1")
                includeVersion("org.readium.kotlin-toolkit", "readium-streamer", "3.4.0-jvm1")
            }
        }
    }
}

rootProject.name = "NovelNotifier"
include(":app")
// Code shared by the Android app and the desktop app (Wayne's cross-platform
// plan, 2026-11-28). Android is primary: this module never changes app behaviour.
include(":shared")
