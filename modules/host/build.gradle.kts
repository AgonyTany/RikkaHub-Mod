plugins { id("rikkahub.android.library") }
android { namespace = "me.rerere.mod" }
dependencies {
    api(project(":mod:plugin-runtime"))
    testImplementation(libs.junit)
}
