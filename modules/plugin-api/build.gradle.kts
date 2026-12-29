plugins {
    id("rikkahub.android.library")
    alias(libs.plugins.kotlin.serialization)
}
android { namespace = "me.rerere.mod.plugins.api" }
dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
