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
//   commonMain              platform-free Kotlin (no Compose)
//   jvmShared               JDK-using code shared by the Android and desktop
//                           targets, and the Compose screens both apps render
//   androidMain / jvmMain   platform-specific pieces (same names via expect/actual)
//
// Compose (Batch 7f, 2026-11-30): the screens compile for both targets, each
// against the artifacts its app already runs — :app's BOM on Android, the
// companion's own JetBrains artifacts on the JVM — so no platform ever
// carries two providers of one androidx.compose package. A source set sees
// its own and its ancestors' declared dependencies plus, per compilation,
// the target's: that is how jvmShared code already used org.json.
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
    // Compose for the screens both apps render (Batch 7f): the compiler
    // plugin at the Kotlin version, as :app has it. The libraries are
    // declared per target below.
    alias(libs.plugins.kotlin.compose)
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
            // Compose on the desktop: the very artifacts the companion
            // already resolves (its org.jetbrains.compose 1.9.3 build), so the
            // JVM never carries two providers of one androidx.compose package.
            api("org.jetbrains.compose.runtime:runtime:1.9.3")
            api("org.jetbrains.compose.ui:ui:1.9.3")
            api("org.jetbrains.compose.ui:ui-graphics:1.9.3")
            api("org.jetbrains.compose.foundation:foundation:1.9.3")
            api("org.jetbrains.compose.material3:material3:1.9.0")
            api("org.jetbrains.compose.material:material-icons-core:1.7.3")
            api("org.jetbrains.compose.material:material-icons-extended:1.7.3")
            // The desktop's image engine behind CoverImage: Coil 3, as the
            // phone's is Coil 2, with a network fetcher of its own.
            api("io.coil-kt.coil3:coil-compose:3.6.3")
            implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
        }
        getByName("androidMain").dependencies {
            // The same Readium types, from the artifact :app already resolves.
            implementation("org.readium.kotlin-toolkit:readium-shared:3.4.0")
            // Compose on Android: :app's own BOM and artifacts, nothing newer.
            // `api` — the screens' types reach the apps that call them. (A
            // source set's dependency handler has no `platform`: the project's.)
            api(project.dependencies.platform(libs.androidx.compose.bom))
            api(libs.androidx.compose.ui)
            api(libs.androidx.compose.ui.graphics)
            api("androidx.compose.foundation:foundation")
            api(libs.androidx.compose.material3)
            api("androidx.compose.material:material-icons-core")
            api("androidx.compose.material:material-icons-extended")
            // The platform's back hook and ViewModel store, behind the shared
            // screens' expect/actual seams; its image engine behind CoverImage.
            api(libs.androidx.activity.compose)
            api(libs.coil.compose)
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
            // A state holder's scope runs on Main: the tests give it one
            // (ListStateHolderShWalkTest drives the list holder itself).
            implementation(libs.kotlinx.coroutines.test)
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
