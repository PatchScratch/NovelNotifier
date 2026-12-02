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
    // The embedded browser (Batch 7e), the desktop-spike's Chromium 152. The
    // natives are NOT bundled: on the first start jcefmaven fetches them
    // (~100 MB) from Maven Central and unpacks them under the cache dir, so
    // the installer stays small and Chromium can be updated without a new
    // app release (Wayne, 2026-11-29). BrowserEngine shows that as it happens.
    implementation("me.friwi:jcefmaven:152.0.6")
    // Pairing a phone by QR code: the code the window shows (pure Java; the
    // matrix is drawn here, no javase artifact).
    implementation("com.google.zxing:core:3.5.3")
}

tasks.test {
    useJUnit()
}

// JCEF reaches into AWT: JAWT for a browser's native window, JOGL for the
// off-screen component. JDK 16+ needs these opened and exported, and without
// them Chromium cannot start (the list is the desktop-spike's).
val JCEF_JVM_ARGS = listOf(
    "--add-exports", "java.base/java.lang=ALL-UNNAMED",
    "--add-exports", "java.desktop/sun.awt=ALL-UNNAMED",
    "--add-exports", "java.desktop/sun.java2d=ALL-UNNAMED",
    "--add-opens", "java.desktop/sun.awt=ALL-UNNAMED",
)

// A development check of the hidden browser with no window (needs Chromium's
// natives — the app's first start fetches them under its cache directory):
//   ./gradlew browserCheck --args="/home/you/.cache/novelnotifier/companion http://127.0.0.1:8765/"
// It is not a test: it loads one page, prints what came back, and exits.
tasks.register<JavaExec>("browserCheck") {
    group = "verification"
    description = "Loads a page in a hidden off-screen browser and prints what the page gave back."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.BrowserCheckKt")
    jvmArgs(JCEF_JVM_ARGS)
}

// The application's runtime classpath, for launching the app by hand against a
// scratch home without Gradle inheriting that home (a build run with
// -Duser.home elsewhere loses mavenLocal):
//   ./gradlew -q printRuntimeClasspath
tasks.register("printRuntimeClasspath") {
    doLast { println(sourceSets.main.get().runtimeClasspath.asPath) }
}

// The identity question of Batch 7f, with no window: do the shared parsers
// read Novel Updates' desktop pages? Three polite loads in a hidden session
// (the reading list, one series page, one search) through the app's own
// scripts — it prints counts and never a page:
//   ./gradlew nuIdentityCheck --args="/home/you/.cache/novelnotifier/companion"
// What Novel Updates serves the engine's own identity on its public pages, and
// whether the shared scrapers read it (no window; a profile Cloudflare has
// cleared for this identity):
//   ./gradlew nuDesktopProbe --args="/path/to/a/cleared/cache/dir"
tasks.register<JavaExec>("nuDesktopProbe") {
    group = "verification"
    description = "Loads Novel Updates' public desktop pages in a hidden browser with the engine's own identity and reports what the shared scrapers read."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.NuDesktopProbeKt")
    jvmArgs(JCEF_JVM_ARGS)
}

tasks.register<JavaExec>("nuIdentityCheck") {
    group = "verification"
    description = "Scrapes three Novel Updates pages in a hidden browser with the engine's own identity and reports what the shared parsers read."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.NuIdentityCheckKt")
    jvmArgs(JCEF_JVM_ARGS)
}

// The Novel Updates data sync against a paired phone, with no window and no
// browser — and so no request to the site: it runs the sync twice into a
// scratch home and prints what each moved (shred the config afterwards):
//   ./gradlew nuSyncCheck --args="<scratch home> <a 0600 config with the phone's host and token>"
// Pairing by code with a phone, with no window: a listener and its code
// printed, then a wait for the phone (drive the rig's "Type it instead"):
//   ./gradlew pairCheck --args="<scratch home> [address in the code] [the phone's API base]"
tasks.register<JavaExec>("pairCheck") {
    group = "verification"
    description = "Starts the pairing listener without a window, prints the code, waits for a phone and tries the token it gets."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.PairCheckKt")
}

tasks.register<JavaExec>("nuSyncCheck") {
    group = "verification"
    description = "Runs the Novel Updates data sync twice against a paired phone into a scratch home and reports what each moved."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.NuSyncCheckKt")
}

// Lays the connect screen out in an off-screen scene — no window, so no "all
// yours" — and says what would crash at layout (Wayne's 0.3.0 first launch:
// a scrollable inside a scrollable). The pictures are left in the scratch home.
//   ./gradlew uiCheck --args="<scratch home>"
tasks.register<JavaExec>("uiCheck") {
    group = "verification"
    description = "Lays out the connect screen in an off-screen scene at two sizes and two scales; reports a layout that would crash and leaves PNGs in the scratch home."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.patchscratch.novelnotifier.companion.UiCheckKt")
}

compose.desktop {
    application {
        mainClass = "com.patchscratch.novelnotifier.companion.MainKt"
        jvmArgs += JCEF_JVM_ARGS
        nativeDistributions {
            // Linux is the priority target (Wayne's desktop). Msi/Exe are
            // built from a Windows machine later — jpackage cannot produce
            // them on Linux, so they stay out of targetFormats.
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "NovelNotifierCompanion"
            packageVersion = "0.3.0"
            // As a remote control the companion ships no browser engine and
            // stores only the pairing config (host + token) locally; the
            // library of its own keeps its index under ~/.novelnotifier-desktop.
            vendor = "PatchScratch"
            licenseFile = rootProject.file("../LICENSE")
            // java.net.http.HttpClient (the API client) lives in java.net.http —
            // jlink trimming dropped it silently (NoClassDefFoundError at
            // connect time in the 0.1.1 AppImage); pin it explicitly (the MODULE is java.net.http; jdk.httpclient does not exist).
            // java.logging is what JCEF logs through. jdk.httpserver is the
            // pairing listener (com.sun.net.httpserver).
            //
            // The list is ESTABLISHED for the browser and the shared module
            // (2026-12-02, before the 0.3.0 package) with jdeps over the
            // packaged jars. Their bytecode names four modules this runtime
            // lacks, all on paths that never run here: java.compiler (two of
            // errorprone's compile-time annotations), java.instrument and
            // jdk.unsupported (coroutines' debug agent, AgentPremain — it
            // runs only when attached as an agent), java.sql (gson's
            // SQL-date adapters). Nothing the shared module, Coil, OkHttp or
            // ZXing added needs a module beyond these. Re-run it when a
            // dependency changes, and compare with lib/runtime/release:
            //   jdeps --multi-release 21 --ignore-missing-deps --print-module-deps \
            //     -cp "<image>/lib/app/*" <image>/lib/app/*.jar
            modules("java.net.http", "java.logging", "jdk.httpserver")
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
