plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    // Android ships org.json in its SDK and Readium's public API exposes
    // JSONObject/JSONArray, so every consumer needs it too.
    api(libs.json)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.datetime)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlin.reflect)
    implementation(libs.jsoup)
    // org.xmlpull.v1, also part of the Android SDK.
    implementation(libs.kxml2)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.assertj)
    testImplementation(libs.kotlinx.coroutines.test)
}
