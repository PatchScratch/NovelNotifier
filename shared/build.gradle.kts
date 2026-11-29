import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// NovelNotifier shared module — code compiled for BOTH Android (the shipping
// app, through AGP 9's built-in Kotlin) and the desktop JVM (Linux/Windows).
//
// Wayne's rule (2026-11-28): the Android app is primary. Nothing in this
// module may change Android behaviour; every change here is gated on the
// app's builds and unit suite. The desktop compile is what proves shared code
// is Android-free (an `android.*` import cannot resolve there), and the
// Android compile proves the reverse for JDK-only APIs.
//
// Source sets:
//   commonMain              platform-free Kotlin
//   jvmShared               JDK-using code shared by the Android and desktop targets
//   androidMain / jvmMain   platform-specific pieces (same names via expect/actual)
//
// Under AGP 9 a KMP library must use com.android.kotlin.multiplatform.library;
// the old com.android.library + androidTarget {} combination was removed.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    // The desktop companion is a Gradle build of its own and takes this
    // module's JVM side from mavenLocal, as it takes readium-jvm:
    // `./gradlew :shared:publishToMavenLocal` is part of the gate.
    `maven-publish`
}

kotlin {
    applyDefaultHierarchyTemplate()

    android {
        // Must not collide with :app's namespace.
        namespace = "com.patchscratch.novelnotifier.shared"
        compileSdk = 37
        minSdk = 26
        compilerOptions {
            // Same as :app's Java 11. Without an explicit target the JVM
            // target follows whatever JDK runs Gradle.
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    sourceSets {
        // JDK-using code compiled for both targets. commonMain stays free of
        // JDK APIs so a non-JVM target remains possible later.
        val commonMain = getByName("commonMain")
        val jvmShared = create("jvmShared") {
            dependsOn(commonMain)
        }
        getByName("androidMain").dependsOn(jvmShared)
        getByName("jvmMain").dependsOn(jvmShared)

        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }
        // Android has org.json and XmlPullParser built in; a plain JVM does not.
        // Same versions :app's unit tests already use.
        jvmMain.dependencies {
            implementation("org.json:json:20240303")
            implementation("net.sf.kxml:kxml2:2.3.0")
            // Readium's shared types for EpubServing: the JVM port on the
            // desktop, where Android takes the official artifact below.
            implementation("org.readium.kotlin-toolkit:readium-shared:3.4.0-jvm1")
        }
        getByName("androidMain").dependencies {
            // The same Readium types, from the artifact :app already resolves.
            implementation("org.readium.kotlin-toolkit:readium-shared:3.4.0")
        }
        // Tests run on the desktop target only (Android host tests stay off —
        // the plugin default): it is the stricter environment, with real
        // org.json and no Android stubs.
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.junit)
        }
        // EpubServing's tests open real EPUBs through the port, as the
        // desktop will.
        getByName("jvmTest").dependencies {
            implementation("org.readium.kotlin-toolkit:readium-streamer:3.4.0-jvm1")
        }
    }
}

// --- to the desktop -----------------------------------------------------------------
// `com.patchscratch.novelnotifier:shared-jvm:0.1.0-SNAPSHOT` in ~/.m2. The
// companion re-reads it on every build (it never caches a changing module),
// so publishing comes before the companion's tests in the gate. Only the JVM
// side is published: the Android side never leaves this build's classpath.
publishing {
    publications.withType<MavenPublication>().configureEach {
        groupId = "com.patchscratch.novelnotifier"
        version = "0.1.0-SNAPSHOT"
    }
}
tasks.matching { it.name.startsWith("publish") && it.name.contains("Android") && it.name.endsWith("ToMavenLocal") }
    .configureEach { enabled = false }
