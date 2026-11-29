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
        google()
        mavenCentral()
    }
}

// Embedded Chromium (JCEF) under Compose Desktop: a spike that answers, by
// running on this machine, what the desktop app can rely on. A STANDALONE
// Gradle build on purpose, like companion/ and readium-jvm/.
rootProject.name = "desktop-spike"
