import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// NovelNotifier desktop companion — pre-release (Linux-first; same build
// cross-packages for Windows). A STANDALONE Gradle build on purpose: the
// shipping Android app's build never configures this project and vice
// versa, so neither can destabilize the other.
plugins {
    kotlin("jvm") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.9.3"
    // No explicit `application` plugin: the Compose plugin applies it and
    // owns the run/package tasks.
}

kotlin {
    // Toolchain 21 resolves to the foojay-provisioned Temurin JDK (full —
    // Ubuntu's system java-21 is headless: no jlink/jpackage, and the
    // packaging tasks refuse without them). Run packaging as:
    //   ./gradlew packageAppImage -Dorg.gradle.java.home=~/.gradle/jdks/eclipse_adoptium-21-amd64-linux.2
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    // currentOs carries the window/runtime layer; the UI toolkit pieces are
    // explicit (CMP 1.9 desktop bundle no longer pulls them transitively).
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    // Same JSON library the Android app speaks — one contract, zero drift.
    implementation("org.json:json:20240303")
    // Dispatchers.Main for desktop (the Swing EDT). CMP 1.9's desktop bundle
    // no longer carries it transitively — without this, packaged builds die
    // on first Dispatchers.Main use with "Module with the main dispatcher is
    // missing" (Wayne's live report, 2026-11-02). Version MUST match the
    // resolved kotlinx-coroutines-core — 1.11.0 since the shared module came in (Batch 7).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    testImplementation(kotlin("test"))
    // Batch 7: the app's shared logic (parsers, serving, sync rules) and its
    // port of Readium's parser, both published to ~/.m2 by the app's build.
    implementation("com.patchscratch.novelnotifier:shared-jvm:0.1.0-SNAPSHOT")
    implementation("org.readium.kotlin-toolkit:readium-streamer:3.4.0-jvm1")
}

tasks.test {
    useJUnit()
}

compose.desktop {
    application {
        mainClass = "com.patchscratch.novelnotifier.companion.MainKt"
        nativeDistributions {
            // Linux is the priority target (Wayne's desktop). Msi/Exe are
            // built from a Windows machine later — jpackage cannot produce
            // them on Linux, so they stay out of targetFormats.
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "NovelNotifierCompanion"
            packageVersion = "0.1.9"
            // As a remote control the companion ships no browser engine and
            // stores only the pairing config (host + token) locally; the
            // library of its own keeps its index under ~/.novelnotifier-desktop.
            vendor = "PatchScratch"
            licenseFile = rootProject.file("../LICENSE")
            // java.net.http.HttpClient (the API client) lives in java.net.http —
            // jlink trimming dropped it silently (NoClassDefFoundError at
            // connect time in the 0.1.1 AppImage); pin it explicitly (the MODULE is java.net.http; jdk.httpclient does not exist).
            modules("java.net.http")
            linux {
                // Rendered from art/shiba-app-icon.svg (ImageMagick) — keep
                // the PNG in-tree so packaging never needs the SVG toolchain.
                iconFile = rootProject.file("icon-512.png")
            }
        }
    }
}

// The shared module is re-published to ~/.m2 with every change; never settle
// for yesterday's jar.
configurations.all {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}
