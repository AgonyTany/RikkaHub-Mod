plugins { id("rikkahub.android.library") }
android { namespace = "me.rerere.mod" }
dependencies {
    api(project(":mod:plugin-core"))
    testImplementation(libs.junit)
}
