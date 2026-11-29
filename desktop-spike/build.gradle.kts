import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    // The companion's versions, so that what this spike shows holds there too.
    kotlin("jvm") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.9.3"
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.foundation)
    implementation(compose.material3)
    // Embedded Chromium 152. The natives are fetched from Maven Central on
    // first start and unpacked into the install directory.
    implementation("me.friwi:jcefmaven:152.0.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.json:json:20240303")
}

compose.desktop {
    application {
        mainClass = "com.patchscratch.novelnotifier.spike.MainKt"

        // JCEF reaches into AWT: JAWT for a browser's native window, JOGL for
        // the off-screen component. JDK 16+ needs these opened and exported.
        // (jcefmaven's README lists the first three; the sun.awt open is what
        // windowed mode needs on X11.)
        jvmArgs += listOf(
            "--add-exports", "java.base/java.lang=ALL-UNNAMED",
            "--add-exports", "java.desktop/sun.awt=ALL-UNNAMED",
            "--add-exports", "java.desktop/sun.java2d=ALL-UNNAMED",
            "--add-opens", "java.desktop/sun.awt=ALL-UNNAMED",
        )
        // For trying a JVM option without editing this file:
        // SPIKE_JVM_ARGS="-Dsun.java2d.uiScale.enabled=true -Dsun.java2d.uiScale=1.5" ./gradlew run
        jvmArgs.addAll((System.getenv("SPIKE_JVM_ARGS") ?: "").split(' ').filter { it.isNotBlank() })

        // Written for completeness and NOT exercised: packaging an app with Chromium
        // needs the natives to travel with it, which is an open decision (RESULTS.md).
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "NovelNotifierDesktopSpike"
            packageVersion = "0.0.1"
            vendor = "PatchScratch"
            licenseFile = rootProject.file("../LICENSE")
            // JCEF loads its native library from the file system and opens
            // AWT internals; a trimmed runtime would drop them.
            modules("jdk.httpserver", "java.logging")
            linux {
                iconFile = rootProject.file("../companion/icon-512.png")
            }
        }
    }
}
