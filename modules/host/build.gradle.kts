plugins { id("rikkahub.android.library") }
android { namespace = "me.rerere.mod" }
dependencies {
    api(project(":mod:plugin-runtime"))
    implementation(project(":ai"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
