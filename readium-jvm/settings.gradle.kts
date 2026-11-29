pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Downloads a JDK when a module's toolchain asks for one that is
    // not installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// Readium's parser layers (shared + streamer) on a plain JVM. A STANDALONE
// Gradle build on purpose, like companion/: the Android app's build never
// configures this project and vice versa.
rootProject.name = "readium-jvm"

include(":shared")
include(":streamer")
