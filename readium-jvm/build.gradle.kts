import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.SourceSetContainer

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

subprojects {
    // The same JDK the desktop companion builds with.
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
            jvmToolchain(21)
        }
    }
    tasks.withType<Test>().configureEach {
        useJUnit()
    }

    // `./gradlew publishToMavenLocal` installs both modules in ~/.m2, for a desktop app to
    // depend on. The group and names are Readium's own; the version suffix keeps these apart
    // from the official Android artifacts, which the app keeps using.
    plugins.apply("maven-publish")
    // Deferred until the module's own plugins ran: the `java` component and the source sets
    // are theirs.
    plugins.withId("java") {
        val module = project.name
        val mainSources = extensions.getByType<SourceSetContainer>().named("main")
        val sourcesJar = tasks.register<Jar>("sourcesJar") {
            archiveClassifier.set("sources")
            from(mainSources.map { it.allSource })
        }

        extensions.configure<PublishingExtension> {
            publications.create<MavenPublication>("maven") {
                groupId = "org.readium.kotlin-toolkit"
                artifactId = "readium-$module"
                version = "3.4.0-jvm1"

                from(components["java"])
                artifact(sourcesJar)

                pom {
                    name.set("Readium Kotlin Toolkit $module, JVM port")
                    description.set(
                        "The $module module of Readium Kotlin Toolkit 3.4.0, ported to a plain JVM " +
                            "for the NovelNotifier desktop app. Not the official artifact; see PORT.md in the source."
                    )
                    url.set("https://github.com/readium/kotlin-toolkit")
                    licenses {
                        license {
                            name.set("BSD-3-Clause")
                            url.set("https://github.com/readium/kotlin-toolkit/blob/master/LICENSE")
                        }
                    }
                }
            }
        }
    }
}
