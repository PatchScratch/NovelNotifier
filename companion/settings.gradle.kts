pluginManagement {
    repositories {
        // google(): Compose Desktop 1.9+ artifacts may ask for androidx
        // relocated deps that only exist on Google Maven.
        google()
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
        // Compose Desktop 1.9+ pulls androidx-relocated artifacts that are
        // published ONLY to Google Maven (not Maven Central).
        google()
        mavenCentral()
        // The app's shared module and its port of Readium's parser publish to
        // ~/.m2 (the app's build: `./gradlew :shared:publishToMavenLocal`;
        // readium-jvm: `./gradlew publishToMavenLocal`). Only those come from
        // there; the -jvm1 suffix keeps the port apart from the official
        // artifacts, which the companion does not use.
        mavenLocal {
            content {
                includeGroup("com.patchscratch.novelnotifier")
                includeVersion("org.readium.kotlin-toolkit", "readium-shared", "3.4.0-jvm1")
                includeVersion("org.readium.kotlin-toolkit", "readium-streamer", "3.4.0-jvm1")
            }
        }
    }
}

rootProject.name = "NovelNotifierCompanion"
