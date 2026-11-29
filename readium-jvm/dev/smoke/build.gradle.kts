plugins {
    kotlin("jvm") version "2.4.21"
    application
}
dependencies {
    implementation("org.readium.kotlin-toolkit:readium-streamer:3.4.0-jvm1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
}
kotlin { jvmToolchain(21) }
application { mainClass.set("MainKt") }
